package com.framemark.native.shell.desktop

import com.framemark.native.shell.canvas.CanvasEditor
import com.framemark.native.shell.canvas.CanvasProperty
import com.framemark.native.shell.canvas.SIGNATURE
import com.framemark.native.shell.canvas.canvasItems
import com.framemark.native.shell.canvas.canvasText

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.framemark.native.inspector.BrandLogoPicker
import com.framemark.native.inspector.FmSlider
import com.framemark.native.catalog.logo.LogoBrandCatalog
import com.framemark.native.ui.preview.LibraryPreviewLoader
import com.framemark.native.product.CANVAS_ID
import com.framemark.native.product.Base64Codec
import com.framemark.native.product.CanvasLayer
import com.framemark.native.product.WatermarkAsset
import com.framemark.native.product.readFileBytesBounded
import com.framemark.native.shell.displayPixels
import com.framemark.native.theme.FmPalette
import com.framemark.native.theme.FmType
import com.framemark.native.workflow.ProjectHolder
import com.framemark.native.workflow.trackTextEditing
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

@Composable
internal fun desktopCanvasEditing(projects: ProjectHolder): CanvasEditor? {
    val id = projects.activePhotoId ?: return null
    val design = projects.activeDesign?.takeIf { it.cardId == CANVAS_ID } ?: return null
    val photo = projects.activePhoto?.displayPixels() ?: return null
    val editor = remember(projects, id) {
        CanvasEditor(
            IntSize(photo.width.coerceAtLeast(1), photo.height.coerceAtLeast(1)),
            read = { projects.project.designs[id]?.takeIf { it.cardId == CANVAS_ID } },
            write = { projects.setCanvasDesign(id, it) },
        )
    }
    LaunchedEffect(editor, design) { editor.sync() }
    return editor
}

@Composable
private fun RowScope.Action(label: String, active: Boolean = false, action: () -> Unit) {
    Text(label, style = FmType.labelMedium, color = if (active) FmPalette.onPrimary else FmPalette.onSurface,
        textAlign = TextAlign.Center, maxLines = 1, overflow = TextOverflow.Ellipsis,
        modifier = Modifier.weight(1f).clip(RoundedCornerShape(8.dp))
            .background(if (active) FmPalette.primary else FmPalette.surfaceMuted)
            .clickable(role = Role.Button, onClick = action).padding(vertical = 9.dp))
}

@Composable
private fun Link(label: String, delete: Boolean = false, action: () -> Unit) {
    Text(label, style = FmType.labelMedium, color = if (delete) FmPalette.error else FmPalette.primaryStrong,
        maxLines = 1, modifier = Modifier.clip(RoundedCornerShape(6.dp))
            .clickable(role = Role.Button, onClick = action).padding(horizontal = 6.dp, vertical = 6.dp))
}

/** Lives in the stage toolbar's reserved space, outside zoom and pan. */
@Composable
internal fun CanvasTextStrip(editor: CanvasEditor, modifier: Modifier) {
    val id = editor.textId ?: return
    val requester = remember(id) { FocusRequester() }
    val measurer = androidx.compose.ui.text.rememberTextMeasurer()
    val em = with(androidx.compose.ui.platform.LocalDensity.current) { 96f.toSp() }
    var field by remember(id) {
        mutableStateOf(TextFieldValue(editor.textValue, TextRange(0, editor.textValue.length)))
    }
    var focused by remember(id) { mutableStateOf(false) }
    fun done(confirm: Boolean) {
        if (confirm) editor.finishText() else editor.cancel()
        editor.focusCanvas()
    }
    Row(modifier.onFocusChanged {
        // The field and its buttons form one editor. Focus moving to Cancel
        // must not commit the draft before the button receives its click.
        if (it.hasFocus) focused = true
        else if (focused && editor.textId == id) editor.finishText()
    }.focusGroup().padding(horizontal = 10.dp, vertical = 12.dp).widthIn(max = 460.dp).fillMaxWidth()
        .background(FmPalette.surface, RoundedCornerShape(12.dp))
        .border(1.dp, FmPalette.outline, RoundedCornerShape(12.dp)).padding(8.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
        BasicTextField(
            value = field,
            onValueChange = {
                field = it
                val item = editor.current
                val measured = measurer.canvasText(it.text, em, item?.weight, item?.font)
                editor.type(it.text, measured.size.width / 96f)
            },
            singleLine = true,
            cursorBrush = SolidColor(FmPalette.primary),
            textStyle = FmType.bodyMedium.copy(color = FmPalette.onSurface),
            modifier = Modifier.weight(1f).focusRequester(requester).trackTextEditing()
                .semantics { contentDescription = "水印文字" }
                .onPreviewKeyEvent {
                    when {
                        it.type != KeyEventType.KeyDown || field.composition != null -> false
                        it.key == Key.Enter || it.key == Key.NumPadEnter -> { done(true); true }
                        it.key == Key.Escape -> { done(false); true }
                        else -> false
                    }
                }
                .background(FmPalette.surfaceMuted, RoundedCornerShape(8.dp)).padding(9.dp),
            decorationBox = { input ->
                Box {
                    if (field.text.isEmpty()) Text("输入水印文字", color = FmPalette.onSurfaceMuted, style = FmType.bodyMedium)
                    input()
                }
            },
        )
        Link("取消") { done(false) }
        Link("完成") { done(true) }
    }
    LaunchedEffect(id) { requester.requestFocus() }
}

@Composable
private fun CanvasSlider(
    editor: CanvasEditor, label: String, property: CanvasProperty, value: Float, range: ClosedFloatingPointRange<Float>,
) {
    val angle = property == CanvasProperty.Angle
    val unit = if (angle) "°" else "%"
    fun format(v: Float): String = if (angle) "${v.roundToInt()}$unit" else {
        val tenths = (v * 1000f).roundToInt()
        if (tenths % 10 == 0) "${tenths / 10}$unit" else "${tenths / 10}.${tenths % 10}$unit"
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(label, style = FmType.labelMedium, color = FmPalette.onSurfaceSecondary, modifier = Modifier.widthIn(min = 48.dp))
        FmSlider(
            value = value, onValueChange = { editor.adjust(property, it) }, valueRange = range,
            modifier = Modifier.weight(1f), modified = true, step = if (angle) 1f else 0.001f,
            label = label, valueText = ::format, onValueChangeFinished = editor::finish,
        )
        Text(format(value), maxLines = 1, style = FmType.labelMedium, color = FmPalette.onSurface,
            textAlign = TextAlign.End, modifier = Modifier.widthIn(min = 46.dp))
    }
}

@Composable
private fun Placement(editor: CanvasEditor) {
    val names = listOf("左上", "上中", "右上", "左中", "居中", "右中", "左下", "下中", "右下")
    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
        repeat(3) { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                repeat(3) { col ->
                    val index = row * 3 + col
                    Box(Modifier.size(width = 34.dp, height = 23.dp).clip(RoundedCornerShape(4.dp))
                        .background(FmPalette.surfaceMuted).semantics { contentDescription = names[index] }
                        .clickable(role = Role.Button) { editor.place(index) }.padding(5.dp),
                        contentAlignment = androidx.compose.ui.BiasAlignment(col - 1f, row - 1f)) {
                        Box(Modifier.size(5.dp).background(FmPalette.onSurfaceSecondary, CircleShape))
                    }
                }
            }
        }
    }
}

@Composable
private fun SelectedTools(editor: CanvasEditor, item: CanvasLayer, replace: () -> Unit, apply: () -> Unit) {
    val isMark = item.id == SIGNATURE
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(when {
            isMark -> "图片水印"
            item.isText -> "文字水印"
            else -> "图片图层"
        }, style = FmType.labelMedium, color = FmPalette.onSurface, modifier = Modifier.weight(1f))
        if (item.isText) Link("改字") { editor.editText() }
        if (isMark) Link("更换", action = replace)
        Link("删除", delete = true) { editor.remove() }
    }
    Column {
        val range = when {
            isMark -> 0.05f..0.6f
            item.isText -> 0.008f..0.25f
            else -> 0.008f..1f
        }
        val value = if (item.isText) item.h else item.w
        CanvasSlider(editor, if (item.isText) "字高" else "宽度", CanvasProperty.Size, value, range)
        CanvasSlider(editor, "不透明度", CanvasProperty.Opacity, item.opacity, 0f..1f)
        if (!item.isText) CanvasSlider(editor, "旋转", CanvasProperty.Angle, item.rotation, -180f..180f)
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically) {
        Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Text("快速定位", style = FmType.labelSmall, color = FmPalette.onSurfaceMuted)
            Placement(editor)
        }
        Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (item.isText) {
                Text("文字颜色", style = FmType.labelSmall, color = FmPalette.onSurfaceMuted)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("#000000" to "黑色", "#FFFFFF" to "白色").forEach { (color, label) ->
                        val chosen = (item.color ?: "#FFFFFF") == color
                        Box(Modifier.size(28.dp).clip(CircleShape)
                            .border(if (chosen) 2.dp else 1.dp, if (chosen) FmPalette.primary else FmPalette.outline, CircleShape)
                            .semantics { contentDescription = label }.clickable(role = Role.Button) { editor.recolor(color) }
                            .padding(4.dp).background(if (color == "#000000") androidx.compose.ui.graphics.Color.Black
                                else androidx.compose.ui.graphics.Color.White, CircleShape))
                    }
                }
            } else if (isMark) {
                Link("恢复默认") { editor.resetSignature() }
                Link("应用到全部", action = apply)
            } else Link("居中") { editor.place(4) }
        }
    }
}

@Composable
internal fun CanvasPanel(editor: CanvasEditor, projects: ProjectHolder, showStage: () -> Unit) {
    val design = editor.shown ?: return
    val scope = rememberCoroutineScope()
    var logos by remember { mutableStateOf(false) }
    val photo = projects.activePhotoId
    fun importImage(path: String? = null, logo: String? = null, signature: Boolean = false) {
        scope.launch {
            val result = withContext(Dispatchers.Default) {
                runCatching {
                    val bytes = if (logo != null) LogoBrandCatalog.readCutBytes(logo)
                        else readFileBytesBounded(requireNotNull(path), if (signature) WatermarkAsset.MAX_BYTES else 4 * 1024 * 1024)
                            ?: error("无法读取图片")
                    if (logo == null) {
                        require(bytes.size > 24 && bytes.take(8) == listOf<Byte>(-119, 80, 78, 71, 13, 10, 26, 10)) { "请选择 PNG 图片" }
                        fun dimension(offset: Int) = (offset until offset + 4).fold(0) { n, i ->
                            (n shl 8) or (bytes[i].toInt() and 255)
                        }
                        val w = dimension(16)
                        val h = dimension(20)
                        require(w > 0 && h > 0 && w.toLong() * h <= 16_000_000L) { "请使用 1600 万像素以内的 PNG" }
                    }
                    val bitmap = LibraryPreviewLoader.decode(bytes)
                    if (signature) {
                        val asset = WatermarkAsset.create(requireNotNull(path).substringAfterLast('/').substringAfterLast('\\'),
                            "image/png", bitmap.width, bitmap.height, bytes)
                        val add: () -> Unit = { editor.importSignature(asset) }
                        add
                    } else {
                        val mime = if (logo != null) "webp" else "png"
                        val url = "data:image/$mime;base64," + Base64Codec.encode(bytes)
                        val add: () -> Unit = { editor.addImage(url, bitmap.width.toFloat() / bitmap.height) }
                        add
                    }
                }
            }
            if (projects.activePhotoId != photo || projects.activeDesign?.cardId != CANVAS_ID) return@launch
            result.onSuccess { it(); editor.focusCanvas(); showStage() }.onFailure { editor.message = it.message ?: "图片导入失败" }
        }
    }
    fun pick(signature: Boolean) {
        projects.pickWatermark()?.let { importImage(path = it, signature = signature) }
    }
    if (logos) BrandLogoPicker(onChoose = { importImage(logo = it) }, onDismiss = { logos = false })

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("添加水印", style = FmType.labelMedium, color = FmPalette.onSurface)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Action("＋文字") { editor.editText(new = true); showStage() }
            Action("＋图片") { pick(design.overlay == null) }
            Action("＋字标") { logos = true }
        }
        val current = editor.current
        if (current != null && editor.textId == null) {
            key(current.id) {
                SelectedTools(editor, current, { pick(true) }, { projects.applyWatermarkToAll() })
            }
        } else {
            Text(if (editor.textId != null) "在照片下方输入文字，按 Enter 确认，Esc 取消。"
                else "拖动水印移动，拉动角点缩放，双击文字修改。", style = FmType.labelSmall, color = FmPalette.onSurfaceMuted)
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(FmPalette.outline))
        Text("画布边框", style = FmType.labelMedium, color = FmPalette.onSurface)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf("none" to "无边", "white" to "白边", "glass" to "玻璃").forEach { (mode, label) ->
                Action(label, (design.params["frameMode"] ?: "none") == mode) { editor.setFrame(mode) }
            }
        }
        val items = design.canvasItems().asReversed()
        if (items.isNotEmpty()) {
            Text("图层 · ${items.size}", style = FmType.labelMedium, color = FmPalette.onSurface)
            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                items.forEach { layer ->
                    val chosen = editor.selected == layer.id
                    val label = when {
                        layer.id == SIGNATURE -> design.overlay?.asset?.name ?: "图片水印"
                        layer.isText -> layer.text.orEmpty().ifBlank { "输入文字…" }
                        layer.dataUrl?.startsWith("data:image/webp;") == true -> "品牌字标 ${layer.z}"
                        else -> "图片 ${layer.z}"
                    }
                    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(6.dp))
                        .background(if (chosen) FmPalette.primarySoft else FmPalette.surfaceMuted)
                        .clickable { editor.select(layer.id); editor.focusCanvas(); showStage() }.padding(9.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(if (layer.isText) "T" else if (layer.id == SIGNATURE) "PNG" else "图",
                            style = FmType.labelSmall, color = FmPalette.onSurfaceMuted)
                        Text(label, style = FmType.labelMedium, color = if (chosen) FmPalette.primaryStrong else FmPalette.onSurface,
                            modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text("${(layer.opacity * 100).roundToInt()}%", style = FmType.labelSmall, color = FmPalette.onSurfaceMuted)
                    }
                }
            }
            Text("方向键微调，Shift 加速。重叠时按住 Ctrl 点击切换图层。", style = FmType.labelSmall, color = FmPalette.onSurfaceMuted)
        }
    }
}
