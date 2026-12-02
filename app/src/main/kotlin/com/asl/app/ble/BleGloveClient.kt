package com.asl.app.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.Build
import android.os.ParcelUuid
import androidx.annotation.RequiresApi
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

sealed interface BleConnectionState {
    data object Idle : BleConnectionState
    data object Scanning : BleConnectionState
    data object Connecting : BleConnectionState
    data object Discovering : BleConnectionState
    data object Connected : BleConnectionState
    data class Failed(val message: String) : BleConnectionState
}

/**
 * Process-wide owner of the BLE connection. Survives screen changes and rotation, so both the
 * setup screen and the display screen work from the same GATT connection.
 *
 * Wire protocol (glove firmware): one byte per notification. 0x00 = neutral (no gesture),
 * ASCII 'A'..'Z' = recognized letter. The firmware sends every frame at 5 Hz; de-duplication
 * and word spacing are handled here.
 */
@SuppressLint("MissingPermission") // Runtime permissions are handled by the screens.
object BleGloveClient {

    val SERVICE_UUID: UUID = UUID.fromString("ef58b65f-1036-475c-bac9-22f0fd9f4040")
    val TEXT_CHARACTERISTIC_UUID: UUID = UUID.fromString("3acbe7e6-3476-4563-8b69-8751d8c8552f")

    private val CCCD_UUID: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
    private const val SCAN_TIMEOUT_MS = 20_000L
    private const val MAX_CAPTION_CHARS = 400
    private const val WORD_GAP_MS = 1_500L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private var adapter: BluetoothAdapter? = null
    private var appContext: Context? = null
    private var gatt: BluetoothGatt? = null
    private var scanning = false
    private var scanTimeout: Job? = null

    // De-duplication: one letter per gesture. A neutral (0x00) clears this so the same
    // letter can be signed twice in a row.
    private var lastLetter: Char? = null
    private var lastLetterAt = 0L

    private val _state = MutableStateFlow<BleConnectionState>(BleConnectionState.Idle)
    val state: StateFlow<BleConnectionState> = _state.asStateFlow()

    private val _caption = MutableStateFlow("")
    val caption: StateFlow<String> = _caption.asStateFlow()

    fun initialize(context: Context) {
        if (adapter != null) return
        appContext = context.applicationContext
        adapter =
            (context.applicationContext.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager)
                .adapter
    }

    fun isBluetoothEnabled(): Boolean = adapter?.isEnabled == true

    fun clearCaption() {
        _caption.value = ""
    }

    fun scanAndConnect() {
        stopScan()
        lastLetter = null

        val scanner = adapter?.bluetoothLeScanner
        if (scanner == null) {
            _state.value = BleConnectionState.Failed("Bluetooth is unavailable or not enabled.")
            return
        }

        closeGatt()
        _state.value = BleConnectionState.Scanning

        val filter = ScanFilter.Builder().setServiceUuid(ParcelUuid(SERVICE_UUID)).build()
        val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build()

        try {
            scanner.startScan(listOf(filter), settings, scanCallback)
            scanning = true

            scanTimeout?.cancel()
            scanTimeout = scope.launch {
                delay(SCAN_TIMEOUT_MS)
                if (scanning) {
                    fail(
                        "Arduino not found. Make sure it is powered on and advertising, then try again."
                    )
                }
            }
        } catch (_: Exception) {
            fail("Unable to start the Bluetooth scan.")
        }
    }

    fun disconnect() {
        stopScan()
        closeGatt()
        _state.value = BleConnectionState.Idle
    }

    fun showError(message: String) {
        stopScan()
        closeGatt()
        _state.value = BleConnectionState.Failed(message)
    }

    private val scanCallback =
        object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                if (!scanning) return

                stopScan()
                _state.value = BleConnectionState.Connecting

                gatt =
                    try {
                        result.device.connectGatt(
                            appContext,
                            false,
                            gattCallback,
                            BluetoothDevice.TRANSPORT_LE,
                        )
                    } catch (_: Exception) {
                        null
                    }

                if (gatt == null) fail("Unable to start the Arduino connection.")
            }

            override fun onScanFailed(errorCode: Int) {
                fail("Bluetooth scan failed with code $errorCode.")
            }
        }

    private val gattCallback =
        object : BluetoothGattCallback() {

            override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
                // Ignore callbacks from a connection we have already abandoned.
                if (gatt !== this@BleGloveClient.gatt) return

                if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
                    _state.value = BleConnectionState.Discovering
                    if (!gatt.discoverServices()) {
                        fail("Connected, but service discovery could not start.")
                    }
                } else if (
                    newState == BluetoothProfile.STATE_DISCONNECTED || status != BluetoothGatt.GATT_SUCCESS
                ) {
                    fail("Connection failed or was lost. Please pair again.")
                }
            }

            override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
                if (gatt !== this@BleGloveClient.gatt) return

                val characteristic =
                    if (status == BluetoothGatt.GATT_SUCCESS) {
                        gatt.getService(SERVICE_UUID)?.getCharacteristic(TEXT_CHARACTERISTIC_UUID)
                    } else {
                        null
                    }

                if (characteristic == null) {
                    fail(
                        "The board connected, but the ASL text characteristic was not found. " +
                                "Check the Arduino sketch and characteristic UUID."
                    )
                    return
                }

                if (!enableNotifications(gatt, characteristic)) return
                _state.value = BleConnectionState.Connected
            }

            @RequiresApi(Build.VERSION_CODES.TIRAMISU)
            override fun onCharacteristicChanged(
                gatt: BluetoothGatt,
                characteristic: BluetoothGattCharacteristic,
                value: ByteArray,
            ) {
                if (characteristic.uuid != TEXT_CHARACTERISTIC_UUID) return
                onPayload(value)
            }

            // Android 12L and older only call this overload.
            @Deprecated("Deprecated in API 33")
            override fun onCharacteristicChanged(
                gatt: BluetoothGatt,
                characteristic: BluetoothGattCharacteristic,
            ) {
                if (characteristic.uuid != TEXT_CHARACTERISTIC_UUID) return
                @Suppress("DEPRECATION") val value = characteristic.value ?: return
                onPayload(value)
            }
        }

    private fun enableNotifications(
        gatt: BluetoothGatt,
        characteristic: BluetoothGattCharacteristic,
    ): Boolean {
        gatt.setCharacteristicNotification(characteristic, true)

        val descriptor = characteristic.getDescriptor(CCCD_UUID)
        if (descriptor == null) {
            fail("The Arduino is missing its notification descriptor.")
            return false
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            gatt.writeDescriptor(descriptor, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
        } else {
            @Suppress("DEPRECATION")
            descriptor.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
            @Suppress("DEPRECATION")
            gatt.writeDescriptor(descriptor)
        }
        return true
    }

    /**
     * Decodes one notification: 0x00 = neutral (gesture released), 'A'..'Z' = letter.
     * A letter is appended only when it differs from the last appended one, so holding a
     * gesture produces a single letter. Neutral clears that memory, so "L, release, L"
     * produces "LL". A >1.5 s pause inserts a space for readability.
     */
    private fun onPayload(value: ByteArray) {
        if (value.isEmpty()) return
        val code = value[0].toInt() and 0xFF
        if (code == 0) return                       // neutral — not a letter, ignore
        val ch = code.toChar()
        if (ch !in 'A'..'Z') return                 // add ' ' here if the firmware ever sends spaces
        appendLetters(ch.toString())
    }

    /**
     * Appends a chunk of text. `\b` (backspace) deletes the last letter; other control
     * characters (e.g. `\r`) are dropped. The oldest characters are discarded once the cap is
     * reached, because the display only ever shows the tail of the stream anyway.
     */
    private fun appendLetters(raw: String) {
        if (raw.isEmpty()) return

        val builder = StringBuilder(_caption.value)
        for (ch in raw) {
            when {
                ch == '\b' -> if (builder.isNotEmpty()) builder.deleteCharAt(builder.length - 1)
                ch == '\n' -> builder.append(ch)
                ch.isISOControl() -> Unit // ignore \r and friends
                else -> builder.append(ch)
            }
        }

        val next = builder.toString().takeLast(MAX_CAPTION_CHARS)
        if (next != _caption.value) _caption.value = next
    }

    private fun stopScan() {
        if (!scanning) return
        scanning = false
        scanTimeout?.cancel()
        scanTimeout = null

        try {
            adapter?.bluetoothLeScanner?.stopScan(scanCallback)
        } catch (_: Exception) {
            // Bluetooth may have been disabled or permission revoked.
        }
    }

    private fun closeGatt() {
        val oldGatt = gatt
        gatt = null

        try {
            oldGatt?.disconnect()
        } catch (_: Exception) {
        }

        try {
            oldGatt?.close()
        } catch (_: Exception) {
        }
    }

    private fun fail(message: String) {
        stopScan()
        closeGatt()
        _state.value = BleConnectionState.Failed(message)
    }
}
