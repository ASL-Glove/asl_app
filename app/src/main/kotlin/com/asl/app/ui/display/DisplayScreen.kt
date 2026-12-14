package com.asl.app.ui.display

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Button
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.asl.app.ble.BleConnectionState
import com.asl.app.caption.CaptionEditor
import com.asl.app.gestures.PhoneGestureAction
import com.asl.app.gestures.PhoneGestureDetector
import kotlinx.coroutines.delay

private const val CURSOR = "▌"
private val CaptionStyle =
    TextStyle(
        fontSize = 112.sp,
        lineHeight = 136.sp,
        fontFamily = FontFamily.Monospace,
        fontWeight = FontWeight.Bold,
    )

@Composable
fun DisplayScreen(
    modifier: Modifier = Modifier,
    demoMode: Boolean = false,
    onExitDemo: () -> Unit = {},
    viewModel: DisplayViewModel = viewModel(),
) {
    val liveCaption by viewModel.caption.collectAsStateWithLifecycle()
    val connection by viewModel.connection.collectAsStateWithLifecycle()
    var demoCaption by rememberSaveable { mutableStateOf("") }
    var lastDemoAction by rememberSaveable { mutableStateOf("No gesture detected yet") }
    var sensorStatus by rememberSaveable { mutableStateOf("Checking phone motion sensor...") }
    val caption = if (demoMode) demoCaption else liveCaption
    val detector = remember { PhoneGestureDetector() }
    val focusRequester = remember { FocusRequester() }
    val context = LocalContext.current

    val applyGesture: (PhoneGestureAction) -> Unit = { action ->
        if (demoMode) {
            demoCaption = CaptionEditor.applyGesture(demoCaption, action)
            lastDemoAction =
                when (action) {
                    PhoneGestureAction.INSERT_SPACE -> "Face up: inserted a space"
                    PhoneGestureAction.DELETE_LAST -> "Face down: deleted the last character"
                    PhoneGestureAction.CLEAR -> "Shake: cleared the caption"
                }
        } else {
            viewModel.applyGesture(action)
        }
    }
    val currentApplyGesture by rememberUpdatedState(applyGesture)

    DisposableEffect(context, detector) {
        val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
        val accelerometer = sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        val listener =
            object : SensorEventListener {
                override fun onSensorChanged(event: SensorEvent) {
                    if (event.sensor.type != Sensor.TYPE_ACCELEROMETER || event.values.size < 3) {
                        return
                    }
                    detector
                        .onAcceleration(
                            event.values[0],
                            event.values[1],
                            event.values[2],
                            event.timestamp / 1_000_000L,
                        )
                        ?.let(currentApplyGesture)
                }

                override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
            }

        sensorStatus =
            when {
                accelerometer == null -> "No accelerometer found"
                sensorManager.registerListener(listener, accelerometer, SensorManager.SENSOR_DELAY_GAME) ->
                    "Phone motion sensor active"
                else -> "Could not start phone motion sensor"
            }
        onDispose { sensorManager.unregisterListener(listener) }
    }

    LaunchedEffect(demoMode) {
        if (demoMode) focusRequester.requestFocus()
    }

    fun handleDemoKey(event: KeyEvent): Boolean {
        if (!demoMode || event.type != KeyEventType.KeyDown) return false
        val keyCode = event.nativeKeyEvent.keyCode
        if (keyCode !in android.view.KeyEvent.KEYCODE_A..android.view.KeyEvent.KEYCODE_Z) {
            return false
        }
        val letter =
            ('A'.code + keyCode - android.view.KeyEvent.KEYCODE_A).toChar().toString()
        demoCaption = CaptionEditor.append(demoCaption, letter)
        return true
    }

    // Keep the caption visible and hide the system bars while this screen is showing.
    val view = LocalView.current
    val activity = LocalContext.current.findActivity()
    DisposableEffect(view, activity) {
        view.keepScreenOn = true
        val controller = activity?.let { WindowInsetsControllerCompat(it.window, view) }
        controller?.hide(WindowInsetsCompat.Type.systemBars())
        controller?.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        onDispose {
            view.keepScreenOn = false
            controller?.show(WindowInsetsCompat.Type.systemBars())
        }
    }

    val screenModifier =
        modifier.fillMaxSize().then(
            if (demoMode) {
                Modifier
                    .onPreviewKeyEvent(::handleDemoKey)
                    .focusRequester(focusRequester)
                    .focusable()
            } else {
                Modifier
            }
        )

    Surface(modifier = screenModifier, color = Color.Black) {
        BoxWithConstraints(
            modifier =
                Modifier.fillMaxSize()
                    .windowInsetsPadding(WindowInsets.displayCutout)
                    .padding(horizontal = 24.dp, vertical = 16.dp)
        ) {
            val isLandscape = maxWidth > maxHeight

            when {
                !isLandscape -> RotatePrompt()
                else ->
                    Column(
                        modifier =
                            Modifier.fillMaxSize().pointerInput(Unit) {
                                detectTapGestures(onLongPress = {
                                    if (demoMode) {
                                        demoCaption = CaptionEditor.clear()
                                        lastDemoAction = "Long press: cleared the caption"
                                    } else {
                                        viewModel.clear()
                                    }
                                })
                            }
                    ) {
                        if (caption.isEmpty()) {
                            Box(
                                modifier = Modifier.weight(1f).fillMaxWidth(),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text =
                                        if (demoMode) {
                                            "Add sample text to try the phone gestures"
                                        } else {
                                            "Waiting for signs…"
                                        },
                                    color = Color(0xFF7A7A7A),
                                    fontSize = 24.sp,
                                    textAlign = TextAlign.Center,
                                )
                            }
                        } else {
                            CaptionText(text = caption, modifier = Modifier.weight(1f))
                        }

                        if (demoMode) {
                            DemoGestureControls(
                                sensorStatus = sensorStatus,
                                lastAction = lastDemoAction,
                                onAddSampleText = {
                                    demoCaption =
                                        CaptionEditor.append(
                                            demoCaption,
                                            if (demoCaption.isEmpty()) "HELLO" else " HELLO",
                                        )
                                },
                                onExit = onExitDemo,
                            )
                        } else if (connection != BleConnectionState.Connected) {
                            Text(
                                text = "Not connected",
                                color = Color(0xFF7A7A7A),
                                fontSize = 14.sp,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.padding(top = 8.dp),
                            )
                        }
                    }
            }
        }
    }
}

@Composable
private fun DemoGestureControls(
    sensorStatus: String,
    lastAction: String,
    onAddSampleText: () -> Unit,
    onExit: () -> Unit,
) {
    Column {
        Text(
            text = "$sensorStatus | $lastAction",
            color = Color(0xFFB0B0B0),
            fontSize = 14.sp,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = onAddSampleText, modifier = Modifier.weight(1f)) {
                Text("Add sample text")
            }
            Button(onClick = onExit, modifier = Modifier.weight(0.7f)) {
                Text("Exit")
            }
        }
    }
}

@Composable
private fun CaptionText(text: String, modifier: Modifier = Modifier) {
    val measurer = rememberTextMeasurer()
    val cursorVisible by
    produceState(initialValue = true) {
        while (true) {
            delay(530)
            value = !value
        }
    }

    BoxWithConstraints(modifier = modifier) {
        // Wrap against the full width — the cursor only occupies space on the last line,
        // so only that line gives up a cell (handled inside wrapCaption).
        val lines = remember(text, constraints.maxWidth) {
            wrapCaption(text, CaptionStyle, measurer, constraints.maxWidth)
        }

        val listState = rememberLazyListState()
        LaunchedEffect(lines.size) {
            if (lines.isNotEmpty()) listState.scrollToItem(lines.lastIndex)
        }

        LazyColumn(state = listState, verticalArrangement = Arrangement.Bottom) {
            itemsIndexed(lines) { index, line ->
                Row {
                    Text(
                        text = line,
                        style = CaptionStyle,
                        color = Color.White,
                        softWrap = false,
                        maxLines = 1,
                    )
                    if (index == lines.lastIndex) {
                        Text(
                            text = CURSOR,
                            style = CaptionStyle,
                            color = if (cursorVisible) Color.White else Color.Transparent,
                            softWrap = false,
                            maxLines = 1,
                        )
                    }
                }
            }
        }
    }
}

/**
 * Greedy character wrap measured against the real font, so each returned string fits on one line.
 * Compose's own wrapping is then disabled (`softWrap = false`), which guarantees whole-line
 * scrolling instead of a clipped line at the top.
 *
 * The cursor is drawn only after the final line, so only the final line reserves a cell for it;
 * every other line uses the full width and ends flush with the right edge.
 */
private fun wrapCaption(
    text: String,
    style: TextStyle,
    measurer: TextMeasurer,
    maxWidthPx: Int,
): List<String> {
    fun widthOf(s: String) =
        measurer.measure(s, style, maxLines = 1, softWrap = false).size.width

    val lines = mutableListOf<String>()
    val current = StringBuilder()

    for (ch in text) {
        when {
            ch == '\n' -> {
                lines += current.toString()
                current.clear()
            }

            current.isEmpty() -> if (ch != ' ') current.append(ch)
            else -> {
                if (widthOf(current.toString() + ch) <= maxWidthPx) {
                    current.append(ch)
                } else {
                    lines += current.toString()
                    current.clear()
                    if (ch != ' ') current.append(ch)
                }
            }
        }
    }
    lines += current.toString()

    // Make room for the cursor on the final line only. The cursor is exactly one
    // monospace cell wide, so freeing one cell is sufficient.
    var last = lines.last()
    if (last.isNotEmpty() && widthOf(last + CURSOR) > maxWidthPx) {
        val carried = StringBuilder()
        while (last.isNotEmpty() && widthOf(last + CURSOR) > maxWidthPx) {
            carried.insert(0, last.last())
            last = last.dropLast(1)
        }
        if (last.isEmpty()) {
            lines.removeAt(lines.lastIndex)
        } else {
            lines[lines.lastIndex] = last
        }
        lines += carried.toString()
    }

    return lines
}

@Composable
private fun RotatePrompt() {
    Column(
        modifier = Modifier.fillMaxSize(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(
            text = "Rotate your device",
            color = Color.White,
            fontSize = 32.sp,
            fontWeight = FontWeight.Bold,
            textAlign = TextAlign.Center,
        )
        Text(
            text = "The caption screen only works in landscape.",
            color = Color(0xFFB0B0B0),
            fontSize = 20.sp,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = 12.dp),
        )
    }
}

private fun Context.findActivity(): Activity? {
    var context = this
    while (context is ContextWrapper) {
        if (context is Activity) return context
        context = context.baseContext
    }
    return null
}
