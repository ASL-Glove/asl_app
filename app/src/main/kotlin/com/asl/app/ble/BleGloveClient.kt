package com.asl.app.ble

import android.Manifest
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
import android.content.pm.PackageManager
import android.os.Build
import android.os.ParcelUuid
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

sealed interface BleConnectionState {
    data object Idle : BleConnectionState
    data object Scanning : BleConnectionState
    data object Connecting : BleConnectionState
    data object Discovering : BleConnectionState
    data object Connected : BleConnectionState
    data object Reconnecting : BleConnectionState
    data class Failed(val message: String) : BleConnectionState
}

/**
 * Process-wide owner of the BLE connection. Remembers the last glove, connects straight to it
 * on launch, and retries automatically when the link drops.
 *
 * Wire protocol: one byte per notification. 0x00 = neutral, ASCII 'A'..'Z' = letter.
 */
@SuppressLint("MissingPermission") // Runtime permissions are handled by the screens.
object BleGloveClient {

    // Must match glove.ino exactly.
    val SERVICE_UUID: UUID = UUID.fromString("ef58b65f-1036-475c-bac9-22f0fd9f4040")
    val TEXT_CHARACTERISTIC_UUID: UUID = UUID.fromString("3acbe7e6-3476-4563-8b69-8751d8c8552f")

    private val CCCD_UUID: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

    private const val PREFS_NAME = "ble_glove"
    private const val KEY_DEVICE_ADDRESS = "device_address"

    private const val SCAN_TIMEOUT_MS = 20_000L
    private const val CONNECT_TIMEOUT_MS = 8_000L
    private const val RECONNECT_ATTEMPTS = 4
    private const val RECONNECT_DELAY_MS = 2_000L
    private const val MAX_CAPTION_CHARS = 400

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private var adapter: BluetoothAdapter? = null
    private var appContext: Context? = null
    private var gatt: BluetoothGatt? = null
    private var scanning = false
    private var scanTimeout: Job? = null
    private var retryJob: Job? = null

    /** Non-null while a single connect attempt is in flight; completed by the GATT callbacks. */
    private var opening: CompletableDeferred<Boolean>? = null

    private var savedAddress: String? = null
    private var userInitiatedDisconnect = false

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
        savedAddress =
            context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getString(KEY_DEVICE_ADDRESS, null)
    }

    fun isBluetoothEnabled(): Boolean = adapter?.isEnabled == true

    fun clearCaption() {
        _caption.value = ""
    }

    fun appendSpace() {
        appendLetters(" ")
    }

    fun deleteLastChar() {
        val current = _caption.value
        if (current.isNotEmpty()) _caption.value = current.dropLast(1)
    }

    /** Called once at app start: silently reconnect to the glove we used last time. */
    fun autoConnectIfPossible() {
        if (savedAddress == null) return
        if (_state.value != BleConnectionState.Idle) return
        if (!hasConnectPermission() || !isBluetoothEnabled()) return

        userInitiatedDisconnect = false
        scope.launch {
            if (!attemptConnectToSaved() && _state.value == BleConnectionState.Connecting) {
                _state.value = BleConnectionState.Idle   // quiet fallback: user can scan
            }
        }
    }

    fun scanAndConnect() {
        scanTimeout?.cancel()
        retryJob?.cancel()
        retryJob = null
        opening?.complete(false)
        opening = null
        stopScan()
        closeGatt()
        userInitiatedDisconnect = false
        clearCaption()

        // Fast path: go straight to the remembered glove, no scanning.
        if (savedAddress != null && hasConnectPermission() && isBluetoothEnabled()) {
            scope.launch {
                if (attemptConnectToSaved()) return@launch
                if (userInitiatedDisconnect) return@launch
                startScan()   // glove not reachable directly — fall back to scanning
            }
            return
        }

        startScan()
    }

    private fun startScan() {
        val scanner = adapter?.bluetoothLeScanner
        if (scanner == null) {
            fail("Bluetooth is unavailable or not enabled.")
            return
        }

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
                        "Glove not found. Make sure it is powered on and advertising, then try again."
                    )
                }
            }
        } catch (_: Exception) {
            fail("Unable to start the Bluetooth scan.")
        }
    }

    fun disconnect() {
        userInitiatedDisconnect = true
        retryJob?.cancel()
        retryJob = null
        opening?.complete(false)
        opening = null
        scanTimeout?.cancel()
        stopScan()
        closeGatt()
        _state.value = BleConnectionState.Idle
    }

    fun showError(message: String) {
        userInitiatedDisconnect = true
        retryJob?.cancel()
        retryJob = null
        opening?.complete(false)
        opening = null
        stopScan()
        closeGatt()
        _state.value = BleConnectionState.Failed(message)
    }

    private val scanCallback =
        object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                if (!scanning) return
                stopScan()
                scope.launch {
                    if (!attemptConnect(result.device) && !userInitiatedDisconnect) {
                        fail("Could not connect to the glove. Make sure the sketch is running.")
                    }
                }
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
                    if (!gatt.discoverServices()) abandonAttempt()
                } else if (
                    newState == BluetoothProfile.STATE_DISCONNECTED || status != BluetoothGatt.GATT_SUCCESS
                ) {
                    onLinkLost()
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

                if (characteristic == null || !enableNotifications(gatt, characteristic)) {
                    abandonAttempt()
                    return
                }

                rememberDevice(gatt.device.address)
                _state.value = BleConnectionState.Connected
                opening?.complete(true)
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

    /** One connect attempt with a timeout. True once services are discovered and notify is on. */
    private suspend fun attemptConnect(device: BluetoothDevice): Boolean {
        if (!hasConnectPermission()) return false

        closeGatt()
        _state.value = BleConnectionState.Connecting

        val result = CompletableDeferred<Boolean>()
        opening = result

        val newGatt =
            try {
                device.connectGatt(
                    appContext,
                    false,
                    gattCallback,
                    BluetoothDevice.TRANSPORT_LE,
                    BluetoothDevice.PHY_LE_1M_MASK,
                )
            } catch (_: Exception) {
                null
            }

        if (newGatt == null) {
            opening = null
            return false
        }
        gatt = newGatt

        val connected = withTimeoutOrNull(CONNECT_TIMEOUT_MS) { result.await() } ?: false
        opening = null
        if (!connected) closeGatt()
        return connected
    }

    private suspend fun attemptConnectToSaved(): Boolean {
        val address = savedAddress ?: return false
        val device =
            try {
                adapter?.getRemoteDevice(address)
            } catch (_: IllegalArgumentException) {
                null
            } ?: return false
        return attemptConnect(device)
    }

    private fun rememberDevice(address: String) {
        if (savedAddress == address) return
        savedAddress = address
        appContext?.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            ?.edit()?.putString(KEY_DEVICE_ADDRESS, address)?.apply()
    }

    private fun hasConnectPermission(): Boolean {
        val context = appContext ?: return false
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) ==
                    PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    private fun enableNotifications(
        gatt: BluetoothGatt,
        characteristic: BluetoothGattCharacteristic,
    ): Boolean {
        gatt.setCharacteristicNotification(characteristic, true)

        val descriptor = characteristic.getDescriptor(CCCD_UUID) ?: return false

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

    /** 0x00 = neutral (ignored), 'A'..'Z' = letter. Every letter received is displayed. */
    private fun onPayload(value: ByteArray) {
        if (value.isEmpty()) return
        val ch = (value[0].toInt() and 0xFF).toChar()
        if (ch !in 'A'..'Z') return
        appendLetters(ch.toString())
    }

    private fun appendLetters(raw: String) {
        if (raw.isEmpty()) return

        val builder = StringBuilder(_caption.value)
        for (ch in raw) {
            when {
                ch == '\b' -> if (builder.isNotEmpty()) builder.deleteCharAt(builder.length - 1)
                ch == '\n' -> builder.append(ch)
                ch.isISOControl() -> Unit
                else -> builder.append(ch)
            }
        }

        val next = builder.toString().takeLast(MAX_CAPTION_CHARS)
        if (next != _caption.value) _caption.value = next
    }

    /** A connect attempt died, or a live connection dropped. */
    private fun onLinkLost() {
        val wasAttempt = opening != null
        closeGatt()
        opening?.complete(false)
        if (wasAttempt) return                          // the attempt's caller decides what's next

        if (userInitiatedDisconnect) {
            _state.value = BleConnectionState.Idle
            return
        }
        if (savedAddress != null) scheduleReconnect()
        else fail("Connection lost. Tap \"Connect\" to reconnect.")
    }

    private fun scheduleReconnect() {
        if (retryJob?.isActive == true) return

        retryJob = scope.launch {
            repeat(RECONNECT_ATTEMPTS) {
                if (userInitiatedDisconnect) return@launch
                _state.value = BleConnectionState.Reconnecting
                delay(RECONNECT_DELAY_MS)
                if (userInitiatedDisconnect) return@launch
                if (attemptConnectToSaved()) return@launch
            }
            if (!userInitiatedDisconnect) {
                fail("Connection lost. Tap \"Connect\" to reconnect.")
            }
        }
    }

    private fun abandonAttempt() {
        closeGatt()
        opening?.complete(false)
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
