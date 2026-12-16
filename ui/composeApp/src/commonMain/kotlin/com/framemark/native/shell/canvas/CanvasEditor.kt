package com.framemark.native.shell.canvas

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.unit.IntSize
import com.framemark.native.product.CanvasLayer
import com.framemark.native.product.PhotoDesign
import com.framemark.native.product.ProjectWatermarkSpec
import com.framemark.native.product.WatermarkAsset
import kotlin.random.Random

/**
 * One active photo. Pointer and slider samples only update a transient copy.
 * Committing one gesture writes exactly one project change and one history entry.
 */
internal class CanvasEditor(
    val pixels: IntSize,
    private val read: () -> PhotoDesign?,
    private val write: (PhotoDesign) -> Unit,
) {
    private data class Entry(val design: PhotoDesign, val selected: String?)
    private val past = mutableStateListOf<Entry>()
    private val future = mutableStateListOf<Entry>()
    private var last = read()
    private var before: Entry? = null
    private var initialText: CanvasLayer? = null
    private var draft by mutableStateOf<PhotoDesign?>(null)
    var focusStage by mutableStateOf(false)
        private set
    fun focusCanvas() { focusStage = true }
    fun focusHandled() { focusStage = false }

    var selected by mutableStateOf<String?>(null)
        private set
    var textId by mutableStateOf<String?>(null)
        private set
    var textValue by mutableStateOf("")
        private set
    var message by mutableStateOf<String?>(null)
    var guides by mutableStateOf<CanvasMove?>(null)
        private set

    val canUndo get() = past.isNotEmpty()
    val canRedo get() = future.isNotEmpty()
    val previewing get() = draft != null
    val shown get() = draft ?: read()
    val current get() = shown?.canvasItems()?.find { it.id == selected }
    private val aspects = mutableMapOf<String, Float>()
    val photoAspect = pixels.width.toFloat() / pixels.height

    // Replaced by a preset or reset outside this editor. Old undo entries must
    // never be replayed into a different design.
    fun sync() {
        val now = read()
        if (last == now) return
        past.clear()
        future.clear()
        cancel()
        selected = null
        aspects.clear()
        last = now
    }

    fun rememberAspect(id: String, aspect: Float) {
        if (aspect > 0f && aspect.isFinite()) aspects[id] = aspect
    }

    private fun normalized(item: CanvasLayer): CanvasShape {
        val aspect = when {
            item.id == SIGNATURE -> shown?.overlay?.asset?.aspect
            item.isText -> aspects[item.id] ?: (item.text.orEmpty().length * 0.8f).coerceAtLeast(0.6f)
            else -> aspects[item.id]
        }
        return CanvasShape(item, Rect(0f, 0f, photoAspect, 1f), aspect)
    }

    fun select(id: String?) {
        if (textId != null) finishText()
        if (previewing) finish()
        selected = id
    }

    fun begin() {
        if (before == null) {
            sync()
            before = Entry(read() ?: return, selected)
        }
    }

    fun preview(item: CanvasLayer, move: CanvasMove? = null) {
        val origin = before ?: return
        guides = move
        draft = origin.design.replacing(item)
    }

    private fun change(next: PhotoDesign, nextId: String? = selected) {
        val initial = before ?: Entry(read() ?: return, selected)
        cancel()
        if (initial.design != read()) { sync(); return }
        selected = nextId
        if (next == initial.design) return
        write(next)
        last = read()
        if (last != next) {
            selected = initial.selected
            message = "未能保存修改，请检查工程状态"
            return
        }
        // Copies share the encoded image strings and the signature bytes.
        past.add(initial)
        if (past.size > 32) past.removeAt(0)
        future.clear()
    }

    fun finish() {
        val next = draft
        if (next != null) change(next) else cancel()
    }

    fun cancel() {
        if (textId != null) selected = before?.selected
        textId = null
        initialText = null
        textValue = ""
        draft = null
        before = null
        guides = null
    }

    fun escape(): Boolean {
        when {
            before != null -> cancel()
            selected != null -> selected = null
            else -> return false
        }
        return true
    }

    private fun restore(from: MutableList<Entry>, to: MutableList<Entry>): Boolean {
        sync()
        if (before != null) { cancel(); return true }
        val now = read() ?: return false
        val entry = from.lastOrNull() ?: return false
        write(entry.design)
        last = read()
        if (last != entry.design) return false
        to.add(Entry(now, selected))
        from.removeAt(from.lastIndex)
        selected = entry.selected
        return true
    }
    fun undo() = restore(past, future)
    fun redo() = restore(future, past)

    fun remove() {
        val id = selected ?: return
        val design = read() ?: return
        if (id == SIGNATURE) change(design.withOverlay(null), null)
        else change(design.withLayers(design.layers.filterNot { it.id == id }), null)
    }

    fun setFrame(mode: String) {
        if (textId != null) finishText()
        val design = read() ?: return
        if ((design.params["frameMode"] ?: "none") != mode) change(design.withParam("frameMode", mode))
    }

    private fun newLayer(text: Boolean, url: String? = null, aspect: Float = 1f): CanvasLayer {
        val w = if (text) 0.24f else minOf(0.22f, 0.4f * aspect / photoAspect)
        val h = if (text) 0.056f else w * photoAspect / aspect
        return CanvasLayer(
            id = "layer-${Random.nextLong()}", kind = if (text) "text" else "image",
            x = (1f - w) / 2f, y = (1f - h) / 2f, w = w, h = h,
            z = (read()?.layers?.maxOfOrNull { it.z } ?: 0) + 1,
            text = if (text) "" else null, dataUrl = url,
        )
    }

    fun addImage(url: String, aspect: Float) {
        val design = read() ?: return
        val item = newLayer(false, url, aspect)
        change(design.withLayers(design.layers + item), item.id)
    }

    fun importSignature(asset: WatermarkAsset) {
        val design = read() ?: return
        val previous = design.overlay
        val spec = if (previous != null) previous.copy(asset = asset, photoAspect = photoAspect)
            else ProjectWatermarkSpec(asset, photoAspect = photoAspect, width = minOf(0.25f, 0.45f * asset.aspect / photoAspect)
                .coerceAtLeast(ProjectWatermarkSpec.MIN_WIDTH))
        change(design.withOverlay(spec), SIGNATURE)
    }

    fun editText(new: Boolean = false) {
        if (textId != null) finishText()
        val design = read() ?: return
        val layer = if (new) newLayer(true) else current?.takeIf { it.isText } ?: return
        begin()
        selected = layer.id
        focusStage = false
        textId = layer.id
        initialText = layer
        textValue = layer.text.orEmpty()
        draft = if (new) design.withLayers(design.layers + layer) else design
    }

    fun type(value: String, measuredAspect: Float? = null) {
        val layer = initialText ?: return
        textValue = value
        var updated = layer.copy(text = value)
        if (value != layer.text && measuredAspect != null && measuredAspect > 0 && value.isNotBlank()) {
            rememberAspect(layer.id, measuredAspect)
            val shape = normalized(updated)
            val ratio = shape.ink.width / shape.frame.width
            updated = if (ratio > .96f) shape.scale(.96f / ratio) else shape.fit()
        }
        draft = draft?.replacing(updated)
    }

    fun finishText() {
        if (textId == null) return
        if (textValue.isBlank()) cancel() else finish()
    }

    fun recolor(color: String) {
        val item = current ?: return
        change((read() ?: return).replacing(item.copy(color = color)))
    }

    fun place(anchor: Int) {
        val item = current ?: return
        change((read() ?: return).replacing(normalized(item).place(anchor), anchor))
    }

    fun scaleBy(factor: Float) {
        val item = current ?: return
        val design = read() ?: return
        change(design.replacing(normalized(item).scale(factor)))
    }

    // Sliders produce absolute values. All samples use the original design so
    // crossing a boundary and coming back does not move or shrink the mark.
    private var samplingSignature = false

    fun sampleSignature(update: () -> Unit) {
        begin()
        samplingSignature = true
        try { update() } finally { samplingSignature = false }
    }

    fun changeSignature(spec: ProjectWatermarkSpec?) {
        val design = read() ?: return
        val old = design.overlay
        fun apply(next: PhotoDesign) {
            if (samplingSignature) draft = next
            else change(next, if (spec == null && selected == SIGNATURE) null else selected)
        }
        if (spec == old) { apply(design); return }
        // The position sliders and the pointer share the full photo. Resizing
        // in the appearance panel must not jump back towards the old anchor.
        if (spec != null && old != null && spec.asset == old.asset && old.anchor == spec.anchor &&
            spec.dx == old.dx && spec.dy == old.dy && (spec.width != old.width || spec.rotation != old.rotation)) {
            val item = design.canvasItems().first { it.id == SIGNATURE }
            val shape = normalized(item.copy(rotation = spec.rotation))
            val sized = if (spec.width != old.width) shape.scale(spec.width / item.w) else shape.fit()
            apply(design.replacing(sized.copy(opacity = spec.opacity)))
            return
        }
        apply(design.withOverlay(spec))
    }

    fun resetSignature() {
        val design = read() ?: return
        val asset = design.overlay?.asset ?: return
        change(design.withOverlay(ProjectWatermarkSpec(asset, photoAspect = photoAspect)), SIGNATURE)
    }

    fun adjust(property: CanvasProperty, value: Float) {
        begin()
        val item = before?.design?.canvasItems()?.find { it.id == selected } ?: return
        preview(when (property) {
            CanvasProperty.Size -> normalized(item).scale(value / if (item.isText) item.h else item.w)
            CanvasProperty.Opacity -> item.copy(opacity = value.coerceIn(0f, 1f))
            CanvasProperty.Angle -> normalized(item.copy(rotation = value)).fit()
        })
    }

    fun nudge(x: Int, y: Int) {
        val item = current ?: return
        val design = read() ?: return
        val inset = if (item.reference == "canvas" && design.params["frameMode"] in listOf("white", "glass"))
            ((design.params["frameInsetPct"] as? Number)?.toFloat() ?: 4f).coerceIn(0f, 12f) / 100 else 0f
        val distance = (1f - 2 * inset) / pixels.height
        val moved = normalized(item).move(Offset(x * distance, y * distance)).item
        change(design.replacing(moved))
    }

    fun handleKey(event: KeyEvent): Boolean {
        if (event.isCtrlPressed || event.isAltPressed || current == null || before != null) return false
        val step = if (event.isShiftPressed) 10 else 1
        when (event.key) {
            Key.DirectionLeft -> nudge(-step, 0)
            Key.DirectionRight -> nudge(step, 0)
            Key.DirectionUp -> nudge(0, -step)
            Key.DirectionDown -> nudge(0, step)
            Key.Delete, Key.Backspace -> remove()
            Key.Enter -> if (current?.isText == true) editText() else return false
            else -> return false
        }
        return true
    }
}

internal enum class CanvasProperty { Size, Opacity, Angle }
