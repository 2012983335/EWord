package com.chethan616.clearpdf.ui.viewer

import android.graphics.BitmapFactory
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.lifecycle.viewModelScope
import com.chethan616.clearpdf.engine.Engine
import com.chethan616.clearpdf.ui.AppViewModel
import com.chethan616.clearpdf.ui.OpenDocument
import java.io.File
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

data class SignaturePlacement(val doc: OpenDocument, val file: File, val page: Int, val rect: Rect, val rotation: Float = 0f, val style: SignatureStyle = SignatureStyle())

fun AppViewModel.requestSignatureCamera(pad: SignaturePad) {
    signatureMenu = null
    importedSignature = null
    signaturePad = pad
    val file = File(getApplication<android.app.Application>().cacheDir, "share/signature-${System.nanoTime()}.jpg")
    file.parentFile?.mkdirs()
    signatureCameraShots.trySend(file)
}

fun AppViewModel.showSignaturePlacement(doc: OpenDocument, file: File, at: PagePoint? = null) {
    if (document !== doc) {
        tell("签名已保存，请先打开需要签名的文档")
        return
    }
    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(file.absolutePath, options)
    if (options.outWidth <= 0 || options.outHeight <= 0) {
        tell("无法读取保存的签名")
        return
    }
    val center = at ?: doc.viewer.screenToPage(Offset(doc.viewer.viewW / 2f, (doc.viewer.padTop + doc.viewer.viewH - doc.viewer.padBottom) / 2f), nearest = true)
    val page = center?.page ?: doc.viewer.currentPage
    val info = doc.info.pages[page]
    val width = minOf(180f, info.width / 2f)
    val height = width * options.outHeight / options.outWidth
    val x = center?.x ?: info.width / 2f
    val y = center?.y ?: info.height / 2f
    signaturePlacement = SignaturePlacement(doc, file, page, SignatureTransform(Rect(x - width / 2f, y - height / 2f, x + width / 2f, y + height / 2f)).constrained(info.width, info.height).rect)
}

fun AppViewModel.confirmSignaturePlacement() {
    val placement = signaturePlacement ?: return
    val eng = engine ?: return
    signaturePlacement = null
    if (document !== placement.doc) return
    busy = "正在插入签名"
    viewModelScope.launch {
        val doc = placement.doc
        val transform = SignatureTransform(placement.rect, placement.rotation)
        val rect = transform.bounds
        val rendered = File(getApplication<android.app.Application>().cacheDir, "signature-render-${System.nanoTime()}.png")
        try {
            if (wordEditing === doc) check(commitWordPara(doc)) { "正文修改尚未提交，请重试" }
            withContext(Dispatchers.IO) { SignatureRaster.write(placement.file, transform, rendered, placement.style) }
            if (doc.isOffice) {
                eng.command {
                    wordCommand(doc.id, "caret.docEnd", "{}")
                    var applied = 0
                    try {
                        wordCommand(doc.id, "insert.picture", Engine.toJson(mapOf("path" to rendered.absolutePath, "width" to rect.width, "alt" to "EWord handwritten signature")).toString())
                        applied++
                        wordCommand(doc.id, "arrange.wrap", "{\"wrap\":\"inFrontOfText\"}")
                        applied++
                        wordCommand(doc.id, "arrange.bounds", Engine.toJson(mapOf("page" to placement.page, "x" to rect.left, "y" to rect.top, "width" to rect.width, "height" to rect.height)).toString())
                    } catch (failure: Exception) {
                        repeat(applied) { wordCommand(doc.id, "edit.undo", "{}") }
                        throw failure
                    }
                }
            } else {
                eng.tool("page_add_image", mapOf("doc" to doc.id, "page" to placement.page + 1, "path" to rendered.absolutePath, "rect" to listOf(rect.left, rect.top, rect.right, rect.bottom)))
            }
            refresh(doc)
            tell("签名已插入，另存副本即可保留")
        } catch (failure: Exception) {
            refresh(doc)
            signaturePlacement = placement
            tell(failure.message ?: "签名插入失败")
        } finally {
            rendered.delete()
            busy = null
        }
    }
}

@Composable
fun PhotoSignatureMenu(vm: AppViewModel, doc: OpenDocument?, dismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text("签名") },
        text = {
            Column {
                TextButton(onClick = { dismiss(); vm.signatureLibrary = SignatureLibraryRequest(doc) }) { Text("使用已保存签名") }
                TextButton(onClick = { dismiss(); vm.signaturePad = SignaturePad(false, doc, null) }) { Text("手写 / 导入签名图片") }
                TextButton(onClick = { dismiss(); vm.requestSignatureCamera(SignaturePad(false, doc, null)) }) { Text("拍照签名") }
            }
        },
        confirmButton = { TextButton(onClick = dismiss) { Text("取消") } },
    )
}

@Composable
fun PhotoSignatureOverlay(vm: AppViewModel, placement: SignaturePlacement) {
    val doc = placement.doc
    SignatureOverlay(doc.viewer, placement.page, placement.file,
        SignatureTransform(placement.rect, placement.rotation), placement.style,
        onCancel = { vm.signaturePlacement = null }, onError = { vm.tell("无法读取签名，请重新选择") },
    ) { _, transform, style ->
        vm.signaturePlacement = placement.copy(rect = transform.rect, rotation = transform.rotation, style = style)
        vm.confirmSignaturePlacement()
    }
}

@Composable
fun SignatureOverlay(
    viewer: ViewerState, page: Int, file: File, initial: SignatureTransform? = null,
    initialStyle: SignatureStyle = SignatureStyle(), onCancel: () -> Unit, onError: () -> Unit,
    onConfirm: (android.graphics.Bitmap, SignatureTransform, SignatureStyle) -> Unit,
) {
    val bitmap = remember(file) { decodeSignature(file, 2048) }
    if (bitmap == null) {
        androidx.compose.runtime.LaunchedEffect(file) { onCancel(); onError() }
        return
    }
    var source by remember(file, page) { mutableStateOf(initial ?: run {
        val size = viewer.pages[page]
        val w = size.width / 3f
        val h = w * bitmap.height / bitmap.width
        SignatureTransform(Rect(0f, 0f, w, h).translate(Offset((size.width - w) / 2, (size.height - h) / 2)))
            .constrained(size.width, size.height)
    }) }
    var preview by remember(file, page) { mutableStateOf<SignatureTransform?>(null) }
    var style by remember(file) { mutableStateOf(initialStyle) }
    val paint = remember(style) { style.paint() }
    val shown = preview ?: source
    var adjust by remember { mutableStateOf(false) }
    BackHandler(onBack = onCancel)
    Box(Modifier.fillMaxSize().zIndex(20f)) {
        Canvas(Modifier.fillMaxSize()) {
            val origin = viewer.pageToScreen(page, 0f, 0f)
            val scale = viewer.pixelsPerPoint(page)
            drawContext.canvas.nativeCanvas.apply {
                save()
                translate(origin.x, origin.y)
                scale(scale, scale)
                SignatureRaster.draw(this, bitmap, shown, paint)
                restore()
            }
        }
        SignatureHandles(viewer, page, source, shown, onPreview = { preview = it }, onCommit = { source = it })
        Surface(Modifier.align(Alignment.BottomCenter).fillMaxWidth(), tonalElevation = 3.dp) {
            Column(Modifier.navigationBarsPadding().verticalScroll(rememberScrollState()).padding(horizontal = 12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                if (adjust) {
                    SignatureSlider("对比度", style.contrast, 0f..2f) { style = style.copy(contrast = it) }
                    SignatureSlider("颜色深浅", style.depth, -1f..1f) { style = style.copy(depth = it) }
                    SignatureSlider("不透明度", style.opacity, 0f..1f) { style = style.copy(opacity = it) }
                } else Text("单指移动签名 · 双指移动或缩放文件 · 轻点切换边框", style = MaterialTheme.typography.labelSmall)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = onCancel) { Text("取消") }
                    TextButton(onClick = { adjust = !adjust }) { Text(if (adjust) "收起" else "调节") }
                    if (adjust) TextButton(onClick = { style = SignatureStyle() }) { Text("重置") }
                    Button(onClick = { onConfirm(bitmap, source, style) }, enabled = preview == null && style.opacity > 0f) { Text("确认签名") }
                }
            }
        }
    }
}

@Composable
private fun SignatureSlider(label: String, value: Float, range: ClosedFloatingPointRange<Float>, change: (Float) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.width(76.dp))
        Slider(value, change, Modifier.weight(1f), valueRange = range)
        Text("${(value * 100).roundToInt()}%", Modifier.width(56.dp))
    }
}
