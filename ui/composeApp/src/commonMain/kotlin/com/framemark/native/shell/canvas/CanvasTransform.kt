package com.framemark.native.shell.canvas

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import com.framemark.native.product.CanvasLayer
import com.framemark.native.product.PhotoDesign
import com.framemark.native.product.ProjectWatermarkSpec
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

// Layer IDs in a project are nonblank. The signature stays in design.overlay,
// where existing presets, batch and the native renderer expect to find it.
internal const val SIGNATURE = ""

internal fun PhotoDesign.canvasItems(): List<CanvasLayer> {
    val ordered = layers.sortedBy { it.z }
    val mark = overlay ?: return ordered
    val rect = mark.rect(mark.photoAspect)
    // draw_photo places the signature first, then Rust paints the free layers.
    return listOf(CanvasLayer(
        SIGNATURE, "image", x = rect.x, y = rect.y, w = rect.w, h = rect.h,
        opacity = mark.opacity, rotation = mark.rotation,
    )) + ordered
}

/** Convert a freely moved signature back to an anchor and an offset, once per gesture.
 * The nine anchors are shortcuts on this canvas, not barriers around the pointer. */
internal fun PhotoDesign.replacing(item: CanvasLayer, anchor: Int? = null): PhotoDesign {
    if (item.id != SIGNATURE) return withLayers(layers.map { if (it.id == item.id) item else it })
    val old = overlay ?: return this
    val previous = old.rect(old.photoAspect)
    if (anchor == null && old.rotation == item.rotation && previous.x == item.x && previous.y == item.y &&
        previous.w == item.w && previous.h == item.h) return withOverlay(old.copy(opacity = item.opacity))
    val ratio = old.photoAspect.takeIf { it > 0f } ?: 1.5f
    val w = item.w.coerceIn(ProjectWatermarkSpec.MIN_WIDTH, ProjectWatermarkSpec.MAX_WIDTH)
    val h = (w * ratio / old.asset.aspect.coerceAtLeast(0.01f)).coerceIn(0.02f, 1f)
    val next = old.copy(width = w, rotation = item.rotation, opacity = item.opacity,
        anchor = anchor ?: old.anchor, dx = 0f, dy = 0f)
    val size = next.aabb(ratio)
    fun offset(center: Float, extent: Float, span: Float, edge: Int): Float {
        val base = when (edge) {
            0 -> ProjectWatermarkSpec.MARGIN + extent / 2
            2 -> 1f - ProjectWatermarkSpec.MARGIN - extent / 2
            else -> 0.5f
        }
        // Both the unrotated origin and rotated ink must be valid for render-v1.
        val half = (maxOf(span, extent) / 2 + 0.0000002f).coerceIn(0f, 0.5f)
        return center.coerceIn(half, 1f - half) - base
    }
    return withOverlay(next.copy(
        dx = offset(item.x + item.w / 2, w, size.w, next.anchor % 3),
        dy = offset(item.y + item.h / 2, h, size.h, next.anchor / 3),
    ))
}

internal enum class CanvasCorner(val sx: Int, val sy: Int) {
    NW(-1, -1), NE(1, -1), SE(1, 1), SW(-1, 1);
}

internal data class CanvasHit(val id: String, val corner: CanvasCorner? = null)
internal data class CanvasMove(val item: CanvasLayer, val guideX: Float? = null, val guideY: Float? = null)

/** The bounds enclose visible ink, including contain-fit artwork and measured text.
 * The stored rect can be much wider (old text boxes reserve 60% of the photo). */
internal data class CanvasShape(
    val item: CanvasLayer,
    val frame: Rect,
    val inkAspect: Float? = null,
) {
    val target = Rect(
        frame.left + item.x * frame.width, frame.top + item.y * frame.height,
        frame.left + (item.x + item.w) * frame.width, frame.top + (item.y + item.h) * frame.height,
    )
    val ink: Rect = run {
        val ratio = inkAspect?.takeIf { it > 0f && it.isFinite() } ?: return@run target
        val w = if (item.isText) target.height * ratio else minOf(target.width, target.height * ratio)
        val h = if (item.isText) target.height else w / ratio
        val cx = when {
            !item.isText -> target.center.x
            item.align == "left" -> target.left + w / 2
            item.align == "right" -> target.right - w / 2
            else -> target.center.x
        }
        Rect(cx - w / 2, target.center.y - h / 2, cx + w / 2, target.center.y + h / 2)
    }
    private val rad = (if (item.isText) 0f else item.rotation) * (kotlin.math.PI.toFloat() / 180f)
    private val c = cos(rad)
    private val s = sin(rad)
    private fun rotate(v: Offset) = Offset(v.x * c - v.y * s, v.x * s + v.y * c)
    val bounds: Rect = run {
        val w = (ink.width * abs(c) + ink.height * abs(s)) / 2
        val h = (ink.width * abs(s) + ink.height * abs(c)) / 2
        Rect(ink.center - Offset(w, h), ink.center + Offset(w, h))
    }
    fun contains(point: Offset, pad: Float = 0f): Boolean {
        val d = point - ink.center
        return abs(d.x * c + d.y * s) <= ink.width / 2 + pad &&
            abs(d.y * c - d.x * s) <= ink.height / 2 + pad
    }

    // Leave the centre of very small marks available for a move.
    fun corner(which: CanvasCorner, unit: Float): Offset = ink.center + rotate(Offset(
        which.sx * (maxOf(ink.width / 2, 10f * unit) + 3f * unit),
        which.sy * (maxOf(ink.height / 2, 10f * unit) + 3f * unit),
    ))

    private fun shifted(delta: Offset): CanvasLayer = item.copy(
        x = item.x + delta.x / frame.width, y = item.y + delta.y / frame.height,
    )

    fun move(delta: Offset, snapPx: Float = 0f): CanvasMove {
        fun axis(pos: Float, extent: Float, start: Float, span: Float, distance: Float): Pair<Float, Float?> {
            val end = start + span
            val raw = pos + distance
            val inset = span * 0.05f
            val stops = listOf(
                (start + (span - extent) / 2) to (start + span / 2),
                (start + inset) to (start + inset), (end - inset - extent) to (end - inset),
                start to start, (end - extent) to end,
            )
            val stop = if (snapPx > 0f && distance != 0f) stops.minBy { abs(it.first - raw) }
                .takeIf { abs(it.first - raw) <= snapPx } else null
            // A large pre-existing crop can still pan between the two edges.
            val low = minOf(start, end - extent, pos)
            val high = maxOf(start, end - extent, pos)
            val result = (stop?.first ?: raw).coerceIn(low, high)
            return (result - pos) to stop?.takeIf { it.first == result }?.second
        }
        val (x, gx) = axis(bounds.left, bounds.width, frame.left, frame.width, delta.x)
        val (y, gy) = axis(bounds.top, bounds.height, frame.top, frame.height, delta.y)
        return CanvasMove(shifted(Offset(x, y)), gx, gy)
    }

    fun place(anchor: Int): CanvasLayer {
        fun axis(edge: Int, span: Float, extent: Float): Float = when (edge) {
            0 -> minOf(span * 0.05f, (span - extent) / 2)
            2 -> maxOf(span * 0.95f - extent, (span - extent) / 2)
            else -> (span - extent) / 2
        }
        return shifted(Offset(
            frame.left + axis(anchor % 3, frame.width, bounds.width) - bounds.left,
            frame.top + axis(anchor / 3, frame.height, bounds.height) - bounds.top,
        ))
    }

    /** Project the pointer displacement onto the original screen diagonal.
     * Never accumulate rounded deltas, and keep the opposite corner stationary. */
    fun resized(corner: CanvasCorner, delta: Offset): CanvasLayer {
        val diagonal = rotate(Offset(corner.sx * ink.width, corner.sy * ink.height))
        val projection = (delta.x * diagonal.x + delta.y * diagonal.y) / diagonal.getDistanceSquared().coerceAtLeast(0.01f)
        return scale(1f + projection, ink.center - diagonal / 2f)
    }

    fun scale(desired: Float, fixed: Offset? = null): CanvasLayer {
        // A slider can grow an edge-aligned mark inwards. A corner drag, in
        // contrast, pins the opposite corner at its exact starting position.
        val pivot = fixed ?: ink.center
        val minScale = if (item.id == SIGNATURE) ProjectWatermarkSpec.MIN_WIDTH / item.w else
            minOf(1f, 0.008f / maxOf(item.w, item.h))
        val maxScale = if (item.id == SIGNATURE) ProjectWatermarkSpec.MAX_WIDTH / item.w else
            maxOf(1f, if (item.isText) 0.6f / item.h else 1.5f / maxOf(item.w, item.h))
        var limit = maxScale
        fun constrain(distance: Float, available: Float) {
            if (distance > 0.001f) limit = minOf(limit, maxOf(1f, available / distance))
        }
        if (fixed != null) {
            constrain(fixed.x - bounds.left, fixed.x - frame.left)
            constrain(bounds.right - fixed.x, frame.right - fixed.x)
            constrain(fixed.y - bounds.top, fixed.y - frame.top)
            constrain(bounds.bottom - fixed.y, frame.bottom - fixed.y)
        } else {
            constrain(bounds.width, frame.width)
            constrain(bounds.height, frame.height)
        }
        val factor = desired.coerceIn(minOf(minScale, limit), limit)
        if (factor == 1f) return item
        val grown = shifted((target.topLeft - pivot) * (factor - 1f)).copy(w = item.w * factor, h = item.h * factor)
        return if (fixed != null) grown else CanvasShape(grown, frame, inkAspect).fit()
    }

    fun fit(): CanvasLayer {
        fun correction(from: Float, to: Float, low: Float, high: Float): Float = when {
            to - from > high - low -> (low + high - from - to) / 2f
            from < low -> low - from
            to > high -> high - to
            else -> 0f
        }
        return shifted(Offset(
            correction(bounds.left, bounds.right, frame.left, frame.right),
            correction(bounds.top, bounds.bottom, frame.top, frame.bottom),
        ))
    }
}

internal fun canvasHit(
    shapes: List<CanvasShape>, selected: String?, point: Offset, unit: Float, cycle: Boolean = false,
): CanvasHit? {
    val active = shapes.firstOrNull { it.item.id == selected }
    if (active != null && !cycle) {
        val corner = CanvasCorner.entries.minBy { (active.corner(it, unit) - point).getDistanceSquared() }
        if ((active.corner(corner, unit) - point).getDistance() <= 8f * unit) return CanvasHit(active.item.id, corner)
    }
    val hits = shapes.asReversed().filter { it.contains(point) }
    if (hits.isNotEmpty()) {
        val current = hits.indexOfFirst { it.item.id == selected }
        val index = if (cycle) (current + 1) % hits.size else maxOf(0, current)
        return CanvasHit(hits[index].item.id)
    }
    val nearby = shapes.asReversed().filter { it.contains(point, 5f * unit) }
    return nearby.minByOrNull { (it.ink.center - point).getDistanceSquared() }?.let { CanvasHit(it.item.id) }
}
