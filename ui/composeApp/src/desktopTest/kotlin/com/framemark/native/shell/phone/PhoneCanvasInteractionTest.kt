package com.framemark.native.shell.phone

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import com.framemark.native.product.CanvasLayer
import com.framemark.native.product.PhotoDesign
import com.framemark.native.product.ProjectWatermarkSpec
import com.framemark.native.product.WatermarkAsset
import com.framemark.native.shell.canvas.CanvasCorner
import com.framemark.native.shell.canvas.CanvasEditor
import com.framemark.native.shell.canvas.CanvasShape
import com.framemark.native.engine.contract.ImageRect
import com.framemark.native.workflow.WatermarkSpec
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A centered phone preview and competing stage/anchor handlers, like StageArea. */
@OptIn(ExperimentalComposeUiApi::class)
class PhoneCanvasInteractionTest {
    private val item = CanvasLayer("image", "image", x = .4f, y = .4f, w = .2f, h = .2f)
    private val area = Rect(0f, 0f, 600f, 400f)
    private var design by mutableStateOf(PhotoDesign("free-canvas", layers = listOf(item)))
    private var writes = 0
    private var pans = 0
    private var anchorPicks = 0
    private val editor = CanvasEditor(IntSize(600, 400), { design }, { design = it; writes++ })

    private fun scene(block: ImageComposeScene.() -> Unit) {
        val layout = ImageComposeScene(600, 700, Density(1f)) {
            Box(
                Modifier.fillMaxSize().phoneStageGestures { _, _, _ -> pans++ },
                contentAlignment = Alignment.Center,
            ) {
                PhoneCanvasEditor(
                    editor, PreviewGeo(600, 400, ImageRect(0f, 0f, 600f, 400f)), IntSize(600, 700),
                    1f, false, emptyList(),
                ) {
                    Box(Modifier.fillMaxSize().clickable { anchorPicks++ })
                }
            }
        }
        try {
            repeat(3) { layout.render().close() }
            layout.block()
        } finally { layout.close() }
    }

    @Test fun layerWinsOverBothCenteredAnchorAndStageAndCommitsOnlyOnce() = scene {
        val p = Offset(300f, 350f)
        sendPointerEvent(PointerEventType.Press, p)
        assertEquals("image", editor.selected)
        repeat(20) {
            sendPointerEvent(PointerEventType.Move, p + Offset(6f, 3f) * (it + 1).toFloat())
            render().close()
        }
        assertEquals(0, writes)
        assertEquals(.60f, editor.current!!.x, .00001f)
        sendPointerEvent(PointerEventType.Release, p + Offset(120f, 60f))
        render().close()
        assertEquals(0, pans)
        assertEquals(0, anchorPicks)
        assertEquals(1, writes)
        assertEquals(.55f, design.layers.single().y, .00001f)
        assertTrue(editor.undo())
        assertEquals(item, design.layers.single())
        assertFalse(editor.canUndo)
        assertTrue(editor.redo())
        assertEquals(.60f, design.layers.single().x, .00001f)
        sendPointerEvent(PointerEventType.Press, Offset(30f, 30f))
        sendPointerEvent(PointerEventType.Release, Offset(30f, 30f))
        render().close()
        assertNull(editor.selected)
        assertEquals(1, anchorPicks)
    }

    @Test fun stageCanStillPanWhenMovingOnEmptySpace() = scene {
        editor.select(item.id)
        sendPointerEvent(PointerEventType.Press, Offset(50f, 120f))
        sendPointerEvent(PointerEventType.Move, Offset(140f, 180f))
        sendPointerEvent(PointerEventType.Release, Offset(140f, 180f))
        assertTrue(pans > 0)
        assertEquals(0, writes)
        assertEquals(item.id, editor.selected)
    }

    @Test fun smallMarkCanMoveAndResizeWithoutConfusingItsCentreAndHandles() {
        val tiny = CanvasShape(item.copy(w = .01f, h = .02f), area)
        val shapes = listOf(tiny)
        for (unit in listOf(1f, 3.5f, .5f)) {
            val target = assertNotNull(phoneCanvasHit(shapes, item.id, tiny.ink.center, unit))
            assertNull(target.corner)
            for (corner in CanvasCorner.entries) {
                val hit = phoneCanvasHit(shapes, item.id, tiny.corner(corner, unit), unit)
                assertEquals(corner, hit?.corner)
            }
        }
    }

    @Test fun pinchUsesStartingGeometryAndTracksBothFingers() {
        val shape = CanvasShape(item, area)
        val changed = pinchCanvasItem(shape, shape.ink.center, 100f, Offset(245f, 185f), Offset(395f, 185f))
        assertEquals(.3f, changed.w, .00001f)
        assertEquals(.3f, changed.h, .00001f)
        assertEquals(320f, CanvasShape(changed, area).ink.center.x, .001f)
        assertEquals(185f, CanvasShape(changed, area).ink.center.y, .001f)
        val same = pinchCanvasItem(shape, shape.ink.center, 100f, Offset(250f, 200f), Offset(350f, 200f))
        assertEquals(item, same)
    }

    @Test fun centeringDoesNotDisableFurtherMotionAndRotationFitsTheEdges() {
        for (angle in listOf(0f, 28f, -37f)) {
            for (anchor in listOf(0, 4, 8)) {
                val spec = WatermarkSpec("stamp.png", 2f, anchor = anchor, photoAspect = 2f / 3f, rotation = angle)
                assertEquals(anchor, canvasAnchor(spec))
                for (horizontal in listOf(true, false)) {
                    val slider = canvasAxis(spec, horizontal)
                    for (pct in listOf(0f, 20f, 50f, 76.8f, 100f)) {
                        val offset = slider.offsetAt(pct)
                        val next = if (horizontal) spec.copy(dx = offset) else spec.copy(dy = offset)
                        assertEquals(pct, canvasAxis(next, horizontal).percent, .002f)
                        val bounds = next.aabb(next.photoAspect)
                        assertTrue(bounds[0] >= -.0001f && bounds[1] >= -.0001f)
                        assertTrue(bounds[0] + bounds[2] <= 1.0001f && bounds[1] + bounds[3] <= 1.0001f)
                    }
                }
                assertEquals(-1, canvasAnchor(spec.copy(dx = if (anchor == 8) -.12f else .12f)))
            }
        }
    }

    @Test fun sliderSamplesStayTransientAndUndoAsOneOperation() {
        val stamp = WatermarkAsset.create("stamp.png", "image/png", 20, 10, byteArrayOf(1,2,3))
        val start = ProjectWatermarkSpec(stamp, anchor = 4, dx = .06f)
        design = design.withOverlay(start)
        editor.sync()
        for (p in 1..24) {
            editor.sampleSignature { editor.changeSignature(start.copy(dx = p * .01f)) }
        }
        assertEquals(0, writes)
        assertEquals(.24f, editor.shown!!.overlay!!.dx, .00001f)
        editor.finish()
        assertEquals(1, writes)
        assertTrue(editor.undo())
        assertEquals(start, design.overlay)
        assertFalse(editor.canUndo)
        editor.sampleSignature { editor.changeSignature(start.copy(width = .4f)) }
        editor.sampleSignature { editor.changeSignature(start) }
        editor.finish()
        assertEquals(start, design.overlay)
        assertFalse(editor.canUndo)
    }

    @Test fun continuedPhotoComesFirstButClearedRecordsStayHidden() {
        val entries = (1..4).map { PhoneRecentEdit("p" + it, null, it.toString()) }
        fun visible(all: List<PhoneRecentEdit>) = PhoneHomePolicy.recentEdits(all, activePhotoId = "p1").map { it.photoId }
        assertEquals(listOf("p1", "p4", "p3"), visible(entries))
        assertEquals(listOf("p4", "p3", "p2"), visible(entries.drop(1)))
        assertTrue(visible(emptyList()).isEmpty())
    }
}
