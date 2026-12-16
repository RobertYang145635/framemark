package com.framemark.native.shell.desktop

import com.framemark.native.shell.canvas.CanvasCorner
import com.framemark.native.shell.canvas.CanvasEditor
import com.framemark.native.shell.canvas.CanvasHit
import com.framemark.native.shell.canvas.CanvasProperty
import com.framemark.native.shell.canvas.CanvasShape
import com.framemark.native.shell.canvas.SIGNATURE
import com.framemark.native.shell.canvas.canvasHit
import com.framemark.native.shell.canvas.canvasItems
import com.framemark.native.shell.canvas.replacing

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.unit.IntSize
import com.framemark.native.product.CanvasLayer
import com.framemark.native.product.PhotoDesign
import com.framemark.native.product.ProjectWatermarkSpec
import com.framemark.native.product.WatermarkAsset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CanvasTransformTest {
    private val photo = Rect(40f, 60f, 940f, 660f)
    private val layer = CanvasLayer("mark", "image", x = 0.4f, y = 0.42f, w = 0.2f, h = 0.16f, z = 3)
    private val asset = WatermarkAsset.create("mark.png", "image/png", 200, 100, byteArrayOf(1, 2))
    private var doc = PhotoDesign("free-canvas", layers = listOf(layer))
    private var writes = 0
    private val editor = CanvasEditor(IntSize(900, 600), { doc }, { doc = it; writes++ })

    @Test fun shortTextDoesNotStealClicksFromNeighbouringMarks() {
        val text = layer.copy(id = "t", kind = "text", x = .2f, w = .6f, h = .04f, text = "©")
        val shape = CanvasShape(text, photo, 1f)
        val behind = CanvasShape(layer.copy(x = .25f), photo)
        assertEquals(24f, shape.ink.width, .001f)
        assertEquals("mark", canvasHit(listOf(behind, shape), null, Offset(330f, 325f), 1f)?.id)
        assertEquals("t", canvasHit(listOf(behind, shape), null, shape.ink.center, 1f)?.id)
        assertNull(canvasHit(listOf(shape), null, Offset(330f, 325f), 1f))
    }

    @Test fun sizeClampsAndEveryCornerKeepsTheOppositeFixedEvenAfterRotation() {
        for (angle in listOf(0f, 27f, 90f, -48f)) for (corner in CanvasCorner.entries) {
            val shape = CanvasShape(layer.copy(rotation = angle), photo, 2f)
            val opposite = CanvasCorner.entries[(corner.ordinal + 2) % 4]
            val pinned = shape.corner(opposite, 1f)
            val delta = (shape.corner(corner, 1f) - pinned) * .25f
            val resized = shape.resized(corner, delta)
            assertTrue(resized.w > layer.w)
            assertEquals(layer.w / layer.h, resized.w / resized.h, .00001f)
            val after = CanvasShape(resized, photo, 2f).corner(opposite, 1f)
            assertEquals(pinned.x, after.x, .001f)
            assertEquals(pinned.y, after.y, .001f)
            val extreme = shape.resized(corner, delta * -100f)
            assertTrue(extreme.w > 0f && extreme.h > 0f)
        }
    }

    @Test fun handlesAndBodyRemainDistinctOnTinyMarksAtDifferentZoomLevels() {
        val tiny = CanvasShape(layer.copy(w = .005f, h = .005f), photo)
        for (unit in listOf(.25f, 1f, 1.5f, 4f)) {
            assertEquals(CanvasHit("mark"), canvasHit(listOf(tiny), "mark", tiny.ink.center, unit))
            for (corner in CanvasCorner.entries) {
                val hit = canvasHit(listOf(tiny), "mark", tiny.corner(corner, unit), unit)
                assertEquals(CanvasHit("mark", corner), hit)
            }
        }
    }

    @Test fun overlappingMarksCanCycleAndTheSelectedLowerLayerStaysDraggable() {
        val bottom = CanvasShape(layer, photo)
        val top = CanvasShape(layer.copy(id = "front"), photo)
        val shapes = listOf(bottom, top)
        val p = bottom.ink.center
        assertEquals("front", canvasHit(shapes, null, p, 1f)?.id)
        assertEquals("mark", canvasHit(shapes, "front", p, 1f, true)?.id)
        assertEquals("mark", canvasHit(shapes, "mark", p, 1f)?.id)
        assertEquals("front", canvasHit(shapes, "mark", p, 1f, true)?.id)
    }

    @Test fun snapIsPixelBasedAndBypassIsExact() {
        val shape = CanvasShape(layer, photo)
        val snapped = shape.move(Offset(3f, -2f), 4f)
        assertEquals(photo.center.x, snapped.guideX)
        assertEquals(photo.center.y, snapped.guideY)
        val exact = shape.move(Offset(3f, -2f))
        assertNull(exact.guideX)
        assertEquals(layer.x + 3f / photo.width, exact.item.x, .000001f)
        val edge = shape.move(Offset(-2000f, 3000f))
        assertEquals(0f, edge.item.x, .00001f)
        assertEquals(1f - layer.h, edge.item.y, .00001f)
    }

    @Test fun signatureMovesFreelyBetweenAnchorZonesWithoutChangingSizeOrFlattening() {
        for (aspect in listOf(.66667f, 1.5f)) for (angle in listOf(0f, 22f, -90f)) {
            val spec = ProjectWatermarkSpec(asset, width = .18f, photoAspect = aspect, rotation = angle)
            val before = doc.withOverlay(spec)
            val original = before.canvasItems().first()
            val frame = Rect(0f, 0f, aspect, 1f)
            val item = CanvasShape(original, frame).place(0)
            val result = before.replacing(item)
            val after = result.canvasItems().first()
            assertEquals(item.x, after.x, .00001f)
            assertEquals(item.y, after.y, .00001f)
            assertEquals(original.w, after.w, .00001f)
            assertEquals(spec.rotation, after.rotation)
            assertEquals(doc.layers, result.layers)
            assertEquals(asset, result.overlay?.asset)
        }
    }

    @Test fun aLongDragMakesOnlyOneUndoableProjectWrite() {
        editor.select("mark")
        editor.begin()
        repeat(200) { editor.preview(layer.copy(x = it / 400f)) }
        assertEquals(0, writes)
        assertEquals(layer, doc.layers.single())
        editor.finish()
        assertEquals(1, writes)
        assertEquals(199f / 400f, doc.layers.single().x)
        assertTrue(editor.undo())
        assertFalse(editor.canUndo)
        assertEquals(layer, doc.layers.single())
        assertTrue(editor.redo())
        assertEquals(199f / 400f, doc.layers.single().x)
    }

    @Test fun cancelDoesNotMoveOrLeavePlaceholderText() {
        editor.select("mark")
        editor.begin()
        editor.preview(layer.copy(x = .2f))
        assertTrue(editor.escape())
        editor.finish()
        editor.editText(new = true)
        editor.type("未确认")
        editor.cancel()
        assertEquals("mark", editor.selected)
        editor.editText(new = true)
        editor.type("  ")
        editor.finishText()
        assertEquals(0, writes)
        assertEquals(listOf(layer), doc.layers)
    }

    @Test fun textAndSliderCanUndoIndependently() {
        editor.editText(new = true)
        editor.type("我的签名")
        editor.finishText()
        val id = doc.layers.last().id
        assertEquals(id, editor.selected)
        editor.editText()
        editor.type("New signature")
        editor.finishText()
        editor.adjust(CanvasProperty.Opacity, .4f)
        editor.adjust(CanvasProperty.Opacity, .25f)
        editor.finish()
        assertEquals(3, writes)
        assertEquals(.25f, doc.layers.last().opacity)
        editor.undo()
        assertEquals(1f, doc.layers.last().opacity)
        assertEquals("New signature", doc.layers.last().text)
        editor.undo()
        assertEquals("我的签名", doc.layers.last().text)
        editor.remove()
        assertFalse(editor.canRedo)
        editor.undo()
        assertEquals(id, editor.selected)
    }

    @Test fun nudgeUsesPhotoPixelsAndPresetReplacementInvalidatesTheUndoStack() {
        editor.select(layer.id)
        editor.nudge(1, -10)
        assertEquals(layer.x + 1f / 900, doc.layers.single().x, .000001f)
        assertEquals(layer.y - 10f / 600, doc.layers.single().y, .000001f)
        assertTrue(editor.canUndo)
        val preset = PhotoDesign("free-canvas", layers = emptyList())
        doc = preset
        assertFalse(editor.undo())
        assertNull(editor.selected)
        assertEquals(preset, doc)
    }

    @Test fun rotatingAndDraggingToAnyEdgeProducesAnExportableWatermarkRect() {
        for (aspect in listOf(0.66f, 1.5f, 2.4f)) {
            val frame = Rect(0f, 0f, aspect, 1f)
            for (angle in listOf(-90f, 0f, 23f, 90f, 180f)) {
                val mark = ProjectWatermarkSpec(asset, width = .3f, rotation = angle, photoAspect = aspect)
                val start = doc.withOverlay(mark)
                val signature = start.canvasItems().first()
                assertEquals(SIGNATURE, signature.id)
                assertEquals(layer, start.canvasItems().last()) // native draw order
                for (x in listOf(-2f, 2f)) for (y in listOf(-2f, 2f)) {
                    val moved = CanvasShape(signature, frame, asset.aspect).move(Offset(x * aspect, y)).item
                    val next = start.replacing(moved).overlay!!
                    val r = next.rect(aspect)
                    assertTrue(listOf(r.x, r.y, r.w, r.h).all { it in 0f..1f }, "invalid --overlay-rect $r")
                    val b = next.aabb(aspect)
                    assertTrue(b.x >= -.00001f && b.y >= -.00001f && b.x + b.w <= 1.00001f && b.y + b.h <= 1.00001f)
                }
            }
        }
    }

    @Test fun textDraftFitsWithoutShrinkingPermanentlyOrLosingTheOriginalAnchor() {
        val text = layer.copy(kind = "text", x = .75f, w = .2f, h = .04f, text = "Hi")
        doc = doc.withLayers(listOf(text))
        editor.sync()
        editor.select(text.id)
        editor.editText()
        editor.type("A much longer byline", 30f)
        val available = CanvasShape(editor.current!!, photo, 30f).bounds
        assertTrue(available.left >= photo.left - .001f && available.right <= photo.right + .001f)
        editor.type("Hi", 1.1f)
        assertEquals(text, editor.current)
        editor.finishText()
        assertEquals(0, writes)
    }

    @Test fun sliderCanGrowAnEdgeAlignedMarkInward() {
        val mark = layer.copy(x = .8f)
        val shape = CanvasShape(mark, photo)
        val grown = shape.scale(1.5f)
        assertEquals(.3f, grown.w, .0001f)
        assertEquals(.7f, grown.x, .0001f)
        assertEquals(mark.w / mark.h, grown.w / grown.h, .0001f)
    }
}
