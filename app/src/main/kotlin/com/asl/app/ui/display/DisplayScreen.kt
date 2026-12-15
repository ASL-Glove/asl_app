package com.asl.app.ui.display

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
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
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.asl.app.ble.BleConnectionState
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
fun DisplayScreen(modifier: Modifier = Modifier, viewModel: DisplayViewModel = viewModel()) {
    val caption by viewModel.caption.collectAsStateWithLifecycle()
    val connection by viewModel.connection.collectAsStateWithLifecycle()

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

    // Phone-side gestures: tilt up → space, tilt down → delete, shake → clear.
    val appContext = LocalContext.current.applicationContext
    val gestureDetector =
        remember(appContext) {
            TiltShakeDetector(
                context = appContext,
                onSpace = viewModel::addSpace,
                onDelete = viewModel::deleteLast,
                onClear = viewModel::clear,
            )
        }
    LifecycleResumeEffect(gestureDetector) {
        gestureDetector.start()
        onPauseOrDispose { gestureDetector.stop() }
    }

    Surface(modifier = modifier.fillMaxSize(), color = Color.Black) {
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
                                detectTapGestures(onLongPress = { viewModel.clear() })
                            }
                    ) {
                        CaptionText(text = caption, modifier = Modifier.weight(1f))

                        if (connection != BleConnectionState.Connected) {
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
        // Wrap against the full width; the cursor only needs a decision on the final line.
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
 * Every line uses the full width and ends flush with the right edge. The cursor sits right after
 * the last character; if the final line is completely full, an empty line is appended so the
 * cursor wraps to the start of the next line instead of pulling the last letter down.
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

    // The cursor occupies one cell. If the final line is completely full, give the cursor
    // its own line instead of pulling the last letter down — a full line stays full, and
    // the cursor wraps to the start of the next line.
    val last = lines.last()
    if (last.isNotEmpty() && widthOf(last + CURSOR) > maxWidthPx) {
        lines += ""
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
