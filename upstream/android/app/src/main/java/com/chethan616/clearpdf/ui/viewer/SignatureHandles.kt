package com.chethan616.clearpdf.ui.viewer

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

@Composable
fun SignatureHandles(viewer: ViewerState, page: Int, source: SignatureTransform, shown: SignatureTransform,
    onPreview: (SignatureTransform?) -> Unit, onCommit: (SignatureTransform) -> Unit) {
    var controls by remember { mutableStateOf(true) }
    val density = LocalDensity.current
    val stem = with(density) { 32.dp.toPx() }
    val hitRadius = with(density) { 20.dp.toPx() }
    val blue = Color(0xFF448AFF)
    Canvas(Modifier.fillMaxSize()
        .semantics { contentDescription = "单指拖动签名，双指移动或缩放文件，轻点显示或隐藏操作框" }
        .pointerInput(viewer, page, source) {
            awaitEachGesture {
                val down = awaitFirstDown()
                down.consume()
                val scale = viewer.pixelsPerPoint(page)
                val start = (down.position - viewer.pageToScreen(page, 0f, 0f)) / scale
                val bounds = viewer.pages[page]
                var multi = false
                var next: SignatureTransform? = null
                try {
                    while (true) {
                        val event = awaitPointerEvent()
                        val pressed = event.changes.filter { it.pressed }
                        if (event.changes.any { it.isConsumed }) break
                        event.changes.forEach { it.consume() }
                        if (pressed.isEmpty()) {
                            if (!multi) {
                                val result = next
                                if (result != null) onCommit(result)
                                else if (event.changes.first().uptimeMillis - down.uptimeMillis < viewConfiguration.longPressTimeoutMillis) controls = !controls
                            }
                            break
                        }
                        if (pressed.size >= 2) {
                            // Drop any first-finger drift and ignore the trailing finger until all lift.
                            multi = true
                            onPreview(null)
                            if (pressed.count { it.previousPressed } >= 2) {
                                val pan = event.calculatePan()
                                viewer.zoomBy(event.calculateZoom(), event.calculateCentroid(useCurrent = false))
                                viewer.scrollBy(pan.x, pan.y)
                            }
                        } else if (!multi) {
                            val delta = pressed.first().position - down.position
                            if (next != null || delta.getDistance() > viewConfiguration.touchSlop) {
                                next = source.drag(start, delta / scale, hitRadius / scale, stem / scale, controls)
                                    .constrained(bounds.width, bounds.height)
                                onPreview(next)
                            }
                        }
                    }
                } finally { onPreview(null) }
            }
        }) {
        if (!controls) return@Canvas
        val ppp = viewer.pixelsPerPoint(page)
        fun screen(p: Offset) = viewer.pageToScreen(page, p.x, p.y)
        val c = screen(shown.center)
        val w = shown.rect.width * ppp; val h = shown.rect.height * ppp
        val rect = Rect(c.x - w / 2, c.y - h / 2, c.x + w / 2, c.y + h / 2)
        rotate(shown.rotation, c) {
            drawRect(blue, rect.topLeft, rect.size, style = Stroke(1.5.dp.toPx()))
            SignatureHandle.entries.forEach { handle ->
                val p = Offset(c.x + handle.x * w / 2, c.y + handle.y * h / 2)
                drawCircle(Color.White, 5.dp.toPx(), p)
                drawCircle(blue, 5.dp.toPx(), p, style = Stroke(1.5.dp.toPx()))
            }
            val top = Offset(c.x, rect.top)
            val knob = top - Offset(0f, stem)
            drawLine(blue, top, knob, 1.5.dp.toPx())
            drawCircle(Color.White, 12.dp.toPx(), knob)
            drawCircle(blue, 12.dp.toPx(), knob, style = Stroke(1.5.dp.toPx()))
            drawArc(blue, -70f, 270f, false, knob - Offset(6.dp.toPx(), 6.dp.toPx()), Size(12.dp.toPx(), 12.dp.toPx()), style = Stroke(1.8.dp.toPx()))
            drawLine(blue, knob + Offset(-6.dp.toPx(), 2.dp.toPx()), knob + Offset(-7.dp.toPx(), -2.dp.toPx()), 1.8.dp.toPx())
        }
    }
}
