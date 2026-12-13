package com.chethan616.clearpdf.ui

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas as BitmapCanvas
import android.graphics.ImageDecoder
import android.graphics.Paint
import android.graphics.Path
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import com.canhub.cropper.CropImageContract
import com.canhub.cropper.CropImageContractOptions
import com.canhub.cropper.CropImageOptions
import com.chethan616.clearpdf.ui.viewer.*
import java.io.File
import kotlin.math.sqrt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class ImageDocument(val uri: Uri, val name: String, val sign: Boolean) {
    var signature by mutableStateOf<File?>(null)
}

@Composable
internal fun ImageScreen(vm: AppViewModel, image: ImageDocument) {
    val uri = image.uri
    val name = image.name
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var bitmap by remember { mutableStateOf<Bitmap?>(null) }
    val edits = remember { mutableStateListOf<(BitmapCanvas) -> Unit>() }
    var brush by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(image.sign) }
    var dirty by remember { mutableStateOf(false) }
    var askToLeave by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    val signature = image.signature

    fun load(source: Uri) {
        busy = true
        scope.launch {
            try {
                bitmap = withContext(Dispatchers.IO) {
                    ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, source)) { decoder, info, _ ->
                        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                        val w = info.size.width
                        val h = info.size.height
                        val scale = minOf(1.0, 8192.0 / maxOf(w, h), sqrt(12_000_000.0 / w / h))
                        if (scale < 1) decoder.setTargetSize((w * scale).toInt().coerceAtLeast(1), (h * scale).toInt().coerceAtLeast(1))
                    }
                }
                edits.clear()
                dirty = source != uri
                if (!dirty) vm.rememberImage(uri, name)
            } catch (e: Exception) {
                if (bitmap == null) vm.imageDocument = null
                vm.tell("无法读取图片，请检查文件和访问权限")
            } finally { busy = false }
        }
    }
    LaunchedEffect(uri) { load(uri) }

    // Export in image coordinates, independent of screen size, zoom and the editing controls.
    fun export(target: Uri, exported: () -> Unit) {
        val base = bitmap ?: return
        val layers = edits.toList()
        busy = true
        scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    val output = if (layers.isEmpty()) base else base.copy(Bitmap.Config.ARGB_8888, true)
                    try {
                        if (layers.isNotEmpty()) {
                            val canvas = BitmapCanvas(output)
                            layers.forEach { it(canvas) }
                        }
                        requireNotNull(context.contentResolver.openOutputStream(target, "wt")).use {
                            check(output.compress(Bitmap.CompressFormat.PNG, 100, it))
                        }
                    } finally { if (output !== base) output.recycle() }
                }
                exported()
            } catch (e: Exception) { vm.tell(e.message ?: "保存图片失败") }
            finally { busy = false }
        }
    }

    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("image/png")) { target ->
        if (target != null) export(target) {
            dirty = false
            vm.tell("副本已保存", "分享") {
                val send = Intent(Intent.ACTION_SEND).setType("image/png").putExtra(Intent.EXTRA_STREAM, target)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                vm.intents.trySend(Intent.createChooser(send, "分享图片"))
            }
        }
    }
    val crop = rememberLauncherForActivityResult(CropImageContract()) { result ->
        if (result.isSuccessful) result.uriContent?.let(::load)
        else if (result.error != null) vm.tell("无法裁剪图片")
    }
    fun close() { if (dirty) askToLeave = true else vm.imageDocument = null }
    BackHandler { if (!busy) close() }
    val copyName = name.substringBeforeLast('.') + "-副本.png"
    if (askToLeave) AlertDialog(onDismissRequest = { askToLeave = false }, title = { Text("保存修改") },
        text = { Text("是否将图片修改另存为副本？") },
        confirmButton = { TextButton(onClick = { askToLeave = false; save.launch(copyName) }) { Text("另存副本") } },
        dismissButton = { TextButton(onClick = { vm.imageDocument = null }) { Text("放弃修改") } })
    if (menu && bitmap != null && !busy) PhotoSignatureMenu(vm, null) { menu = false }

    Surface(Modifier.fillMaxSize()) {
        Column(Modifier.statusBarsPadding().navigationBarsPadding()) {
            if (signature == null) Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                TextButton(enabled = !busy, onClick = ::close) { Text("返回") }
                Text(name, Modifier.weight(1f), maxLines = 1)
                TextButton(enabled = !busy && bitmap != null, onClick = { save.launch(copyName) }) { Text("另存副本") }
            }
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            val base = bitmap ?: return@Column
            val toolbarHeight = with(LocalDensity.current) { 76.dp.toPx() }
            val viewer = remember(base, toolbarHeight) {
                ViewerState(listOf(PageSize(base.width.toFloat(), base.height.toFloat()))).apply {
                    mode = PageMode.SinglePage
                    setPadding(0f, toolbarHeight)
                }
            }
            Box(Modifier.fillMaxSize().clipToBounds().onSizeChanged {
                viewer.setViewport(it.width.toFloat(), it.height.toFloat())
            }) {
                var path by remember { mutableStateOf<Path?>(null) }
                val pen = remember(base, viewer.viewW, viewer.viewH) {
                    Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        color = android.graphics.Color.RED
                        style = Paint.Style.STROKE
                        strokeJoin = Paint.Join.ROUND
                        strokeCap = Paint.Cap.ROUND
                        strokeWidth = 6f / viewer.pixelsPerPoint(0)
                    }
                }
                Canvas(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surfaceVariant)
                    .pointerInput(brush, pen, busy) {
                        if (!brush || busy) return@pointerInput
                        fun point(p: Offset) = (p - viewer.pageToScreen(0, 0f, 0f)) / viewer.pixelsPerPoint(0)
                        detectDragGestures(
                            onDragStart = { val p = point(it); path = Path().apply { moveTo(p.x, p.y) } },
                            onDrag = { change, _ ->
                                val p = point(change.position)
                                path = Path(path).apply { lineTo(p.x, p.y) }
                            },
                            onDragCancel = { path = null },
                            onDragEnd = {
                                path?.let { stroke -> edits.add { it.drawPath(stroke, pen) }; dirty = true }
                                path = null
                            },
                        )
                    }) {
                    val origin = viewer.pageToScreen(0, 0f, 0f)
                    val scale = viewer.pixelsPerPoint(0)
                    drawContext.canvas.nativeCanvas.apply {
                        save()
                        translate(origin.x, origin.y)
                        scale(scale, scale)
                        clipRect(0, 0, base.width, base.height)
                        drawColor(android.graphics.Color.WHITE)
                        drawBitmap(base, null, android.graphics.Rect(0, 0, base.width, base.height), null)
                        edits.forEach { it(this) }
                        path?.let { drawPath(it, pen) }
                        restore()
                    }
                }
                if (signature != null) {
                    fun endPlacement() { image.signature = null; viewer.zoomTo(1f, Offset.Zero) }
                    SignatureOverlay(viewer, 0, signature, onCancel = ::endPlacement, onError = { vm.tell("无法读取签名") }) { ink, transform, style ->
                        val paint = style.paint()
                        edits.add { SignatureRaster.draw(it, ink, transform, paint) }
                        dirty = true
                        endPlacement()
                    }
                } else Row(Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(MaterialTheme.colorScheme.surface),
                    horizontalArrangement = Arrangement.SpaceEvenly) {
                    TextButton(enabled = !busy, onClick = { brush = !brush }) { Text(if (brush) "收笔" else "画笔") }
                    TextButton(enabled = !busy && edits.isNotEmpty(), onClick = { edits.removeAt(edits.lastIndex); dirty = true }) { Text("撤销") }
                    TextButton(enabled = !busy, onClick = { brush = false; menu = true }) { Text("签名") }
                    TextButton(enabled = !busy, onClick = {
                        val file = File(context.cacheDir, "share/crop.png")
                        file.parentFile?.mkdirs()
                        val temp = FileProvider.getUriForFile(context, "${context.packageName}.files", file)
                        export(temp) { crop.launch(CropImageContractOptions(temp, CropImageOptions(activityTitle = "裁剪与旋转", outputCompressFormat = Bitmap.CompressFormat.PNG))) }
                    }) { Text("裁剪 / 旋转") }
                }
            }
        }
    }
}
