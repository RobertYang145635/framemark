package com.framemark.native.shell.phone

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.framemark.native.inspector.BrandLogoPicker
import com.framemark.native.catalog.logo.LogoBrandCatalog
import com.framemark.native.ui.preview.LibraryPreviewLoader
import com.framemark.native.product.CANVAS_ID
import com.framemark.native.product.Base64Codec
import com.framemark.native.product.PhotoOrientation
import com.framemark.native.shell.PhoneProjectStore
import com.framemark.native.shell.canvas.CanvasEditor
import com.framemark.native.shell.canvas.SIGNATURE
import com.framemark.native.shell.canvas.canvasItems
import com.framemark.native.shell.canvas.canvasText
import com.framemark.native.theme.FmPalette
import com.framemark.native.workflow.trackTextEditing
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Toolbar and gesture state are scoped to one photo, not to a particular native frame. */
class CanvasEditing internal constructor(
    internal val editor: CanvasEditor,
    internal val onPickImage: () -> Unit,
) {
    internal var logoPicker by mutableStateOf(false)
    private val items get() = editor.shown?.canvasItems().orEmpty().asReversed()
    internal val hasItems get() = items.isNotEmpty()

    internal fun selectNext() {
        val all = items
        if (all.isNotEmpty()) editor.select(all[(all.indexOfFirst { it.id == editor.selected } + 1) % all.size].id)
    }

    internal fun layerLabel(): String {
        val all = items
        val item = editor.current ?: return if (all.isEmpty()) "自由画布" else "图层 · " + all.size
        val type = when {
            item.id == SIGNATURE -> "水印"
            item.isText -> "文字"
            else -> "图片"
        }
        return if (all.size > 1) type + " " + (all.indexOfFirst { it.id == item.id } + 1) + "/" + all.size else type
    }

    internal fun hint(): String = when {
        editor.selected != null -> "拖动圆点缩放"
        hasItems -> "点选或拖动"
        else -> "添加文字或图片"
    }
}

@Composable
internal fun phoneCanvasEditing(store: PhoneProjectStore, onPickImage: () -> Unit): CanvasEditing? {
    val photo = store.activePhoto ?: return null
    val design = store.activeDesign?.takeIf { it.cardId == CANVAS_ID } ?: return null
    val id = photo.id
    val display = PhotoOrientation.displaySize(photo.widthPx, photo.heightPx, photo.orientation)
    val size = if (display.width > 0 && display.height > 0) IntSize(display.width, display.height) else IntSize(3, 2)
    val state = remember(store, id, size) {
        CanvasEditing(CanvasEditor(
            size,
            read = { store.designOf(id)?.takeIf { it.cardId == CANVAS_ID } },
            write = { if (store.activePhotoId == id && store.activeDesign?.cardId == CANVAS_ID) store.setDesign(id, it) },
        ), onPickImage)
    }
    LaunchedEffect(state, design) { state.editor.sync() }
    return state
}

internal val PhoneCanvasBarHeight = 54.dp

@Composable
internal fun PhoneCanvasToolbar(state: CanvasEditing, modifier: Modifier = Modifier) {
    val editor = state.editor
    val item = editor.current
    val mode = editor.shown?.params?.get("frameMode") as? String ?: "none"
    val count = if (item == null) 6 else if (item.isText) 7 else 5
    BoxWithConstraints(
        modifier.fillMaxWidth().height(PhoneCanvasBarHeight).padding(horizontal = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        val width = ((maxWidth - 4.dp * (count - 1)) / count).coerceIn(44.dp, 88.dp)
        @Composable fun button(label: String, active: Boolean = false, danger: Boolean = false, onClick: () -> Unit) {
            Box(
                Modifier.width(width).height(44.dp).clip(RoundedCornerShape(10.dp))
                    .background(if (active) FmPalette.primary else Color.White.copy(alpha = .10f))
                    .clickable(role = Role.Button, onClick = onClick),
                contentAlignment = Alignment.Center,
            ) {
                Text(label, fontSize = 13.sp, maxLines = 1, color = when {
                    active -> FmPalette.onPrimary
                    danger -> Color(0xFFFFAEAA)
                    else -> Color.White
                })
            }
        }
        key(item?.id) {
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                if (item == null) {
                    button("无边", mode == "none") { editor.setFrame("none") }
                    button("白边", mode == "white") { editor.setFrame("white") }
                    button("玻璃", mode == "glass") { editor.setFrame("glass") }
                    button("＋文字") { editor.editText(new = true) }
                    button("＋图片", onClick = state.onPickImage)
                    button("＋字标") { state.logoPicker = true }
                } else {
                    button("完成", active = true) { editor.select(null) }
                    if (item.isText) {
                        button("改字") { editor.editText() }
                        val black = item.color == "#000000"
                        button(if (black) "白字" else "黑字") { editor.recolor(if (black) "#FFFFFF" else "#000000") }
                    }
                    button("缩小") { editor.scaleBy(.9f) }
                    button("放大") { editor.scaleBy(1.1f) }
                    button("居中") { editor.place(4) }
                    button("删除", danger = true) { editor.remove() }
                }
            }
        }
    }
}

@Composable
internal fun PhoneCanvasDialogs(state: CanvasEditing) {
    val editor = state.editor
    val scope = rememberCoroutineScope()
    if (state.logoPicker) BrandLogoPicker(
        onDismiss = { state.logoPicker = false },
        onChoose = { asset ->
            state.logoPicker = false
            scope.launch {
                val art = withContext(Dispatchers.Default) {
                    runCatching {
                        val bytes = LogoBrandCatalog.readCutBytes(asset)
                        val bitmap = requireNotNull(LibraryPreviewLoader.decode(bytes))
                        ("data:image/webp;base64," + Base64Codec.encode(bytes)) to
                            (bitmap.width.toFloat() / bitmap.height)
                    }
                }
                art.onSuccess { (url, aspect) -> editor.addImage(url, aspect) }
                    .onFailure { editor.message = "字标载入失败，请重新选择" }
            }
        },
    )
    editor.textId?.let { id ->
        key(editor, id) { PhoneCanvasTextDialog(editor) }
    }
}

@Composable
private fun PhoneCanvasTextDialog(editor: CanvasEditor) {
    val item = editor.current ?: return
    val initial = remember { editor.textValue }
    var value by remember { mutableStateOf(TextFieldValue(initial, TextRange(0, initial.length))) }
    val requester = remember { FocusRequester() }
    val measurer = rememberTextMeasurer()
    val em = with(LocalDensity.current) { 96f.toSp() }
    Dialog(onDismissRequest = editor::cancel) {
        Column(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp))
                .background(FmPalette.surface).padding(18.dp),
        ) {
            Text(if (initial.isEmpty()) "添加文字水印" else "编辑文字水印",
                color = FmPalette.onSurface, fontSize = 16.sp)
            BasicTextField(
                value = value,
                onValueChange = {
                    value = it
                    val measured = measurer.canvasText(it.text, em, item.weight, item.font)
                    editor.type(it.text, measured.size.width / 96f)
                },
                singleLine = true,
                textStyle = TextStyle(color = FmPalette.onSurface, fontSize = 17.sp),
                cursorBrush = SolidColor(FmPalette.primaryStrong),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { if (value.text.isNotBlank()) editor.finishText() }),
                modifier = Modifier.fillMaxWidth().padding(top = 14.dp)
                    .clip(RoundedCornerShape(10.dp)).background(FmPalette.surfaceMuted)
                    .padding(14.dp).trackTextEditing().focusRequester(requester),
                decorationBox = { field ->
                    Box {
                        if (value.text.isEmpty()) Text("输入水印文字", color = FmPalette.onSurfaceMuted, fontSize = 16.sp)
                        field()
                    }
                },
            )
            Row(Modifier.fillMaxWidth().padding(top = 10.dp), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = editor::cancel) { Text("取消", color = FmPalette.onSurfaceMuted) }
                TextButton(enabled = value.text.isNotBlank(), onClick = editor::finishText) {
                    Text("确定", color = if (value.text.isBlank()) FmPalette.onSurfaceMuted else FmPalette.primaryStrong)
                }
            }
        }
        LaunchedEffect(Unit) { requester.requestFocus() }
    }
}
