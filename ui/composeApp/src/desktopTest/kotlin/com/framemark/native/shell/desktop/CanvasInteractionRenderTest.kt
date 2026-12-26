package com.framemark.native.shell.desktop

import com.framemark.native.shell.canvas.CanvasEditor
import com.framemark.native.shell.canvas.SIGNATURE

import androidx.compose.foundation.background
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import com.framemark.native.product.Base64Codec
import com.framemark.native.product.CanvasLayer
import com.framemark.native.product.PhotoDesign
import com.framemark.native.product.ProjectWatermarkSpec
import com.framemark.native.product.WatermarkAsset
import com.framemark.native.shell.phone.PreviewGeo
import com.framemark.native.engine.contract.ImageRect
import com.framemark.native.theme.FrameMarkTheme
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Real Compose pointer events and pixels, entirely offscreen. */
@OptIn(ExperimentalComposeUiApi::class)
class CanvasInteractionRenderTest {
    private val png = ByteArrayOutputStream().also { out ->
        val image = BufferedImage(16, 8, BufferedImage.TYPE_INT_ARGB)
        for (x in 0..15) for (y in 0..7) image.setRGB(x, y, 0xffff7700.toInt())
        ImageIO.write(image, "PNG", out)
    }.toByteArray()
    private val layer = CanvasLayer("A", "image", x = .1f, y = .2f, w = .2f, h = .15f,
        dataUrl = "data:image/png;base64," + Base64Codec.encode(png))
    private var design by mutableStateOf(PhotoDesign("free-canvas", layers = listOf(layer)))
    private var writes = 0
    private val editor = CanvasEditor(IntSize(600, 400), { design }, { design = it; writes++ })

    private fun scene(block: ImageComposeScene.() -> Unit) {
        val content = ImageComposeScene(600, 400, Density(1f)) {
            Box(Modifier.fillMaxSize().background(Color(0xFF143344))) {
                DesktopCanvas(editor, PreviewGeo(600, 400, ImageRect(0f, 0f, 600f, 400f)), 1f, false, emptyList())
            }
        }
        try {
            repeat(4) { content.render().close() }
            content.block()
        } finally {
            content.close()
        }
    }

    private fun ImageComposeScene.pixel(x: Int, y: Int): Int = render().use {
        it.encodeToData()!!.use { bytes -> ImageIO.read(bytes.bytes.inputStream()).getRGB(x, y) and 0xFFFFFF }
    }

    private fun ImageComposeScene.tap(p: Offset) {
        sendPointerEvent(PointerEventType.Press, p)
        sendPointerEvent(PointerEventType.Release, p)
        render().close()
    }

    @Test fun pixelsFollowMouseBeforeReleaseAndTheOldLocationIsClean() = scene {
        val start = Offset(120f, 110f)
        repeat(25) { if (pixel(120, 110) != 0xff7700) Thread.sleep(8) }
        assertEquals(0xff7700, pixel(120, 110))
        sendPointerEvent(PointerEventType.Press, start)
        assertEquals("A", editor.selected)
        repeat(20) {
            sendPointerEvent(PointerEventType.Move, start + Offset(10f * (it + 1), 3f * (it + 1)))
            render().close()
        }
        assertEquals(0, writes)
        assertEquals(0xff7700, pixel(320, 170))
        assertEquals(0x143344, pixel(120, 110))
        sendPointerEvent(PointerEventType.Release, Offset(320f, 170f))
        assertEquals(1, writes)
        assertEquals(260f / 600f, design.layers.single().x, .00001f)
        assertEquals(140f / 400f, design.layers.single().y, .00001f)
        assertFalse(editor.previewing)
        tap(Offset(20f, 30f))
        assertNull(editor.selected)
    }

    @Test fun draggingAVisibleCornerResizesInsteadOfMoving() = scene {
        tap(Offset(120f, 110f))
        val handle = Offset(183f, 143f)
        sendPointerEvent(PointerEventType.Press, handle)
        sendPointerEvent(PointerEventType.Move, handle + Offset(60f, 30f))
        render().close()
        sendPointerEvent(PointerEventType.Release, handle + Offset(60f, 30f))
        val after = design.layers.single()
        assertEquals(.1f, after.x, .00001f)
        assertEquals(.2f, after.y, .00001f)
        assertEquals(.3f, after.w, .00001f)
        assertEquals(.225f, after.h, .00001f)
        assertEquals(1, writes)
    }

    @Test fun textSelectionIsImmediateAndDoubleClickEditsTheHitObject() {
        design = design.withLayers(listOf(layer.copy(id = "T", kind = "text", text = "Photo",
            x = .2f, w = .6f, h = .07f, dataUrl = null)))
        scene {
            val center = Offset(300f, 94f)
            tap(center)
            assertEquals("T", editor.selected)
            assertNull(editor.textId)
            tap(center)
            assertEquals("T", editor.textId)
            editor.type("Updated")
            assertEquals("Updated", editor.shown?.layers?.single()?.text)
            assertEquals("Photo", design.layers.single().text)
            editor.finishText()
            assertEquals("Updated", design.layers.single().text)
            assertEquals(1, writes)
        }
    }

    @Test fun theSignatureAndOrdinaryLayersAreBothReachableWithoutSwitchingTools() {
        design = design.withOverlay(ProjectWatermarkSpec(WatermarkAsset.create("sign.png", "image/png", 16, 8, png),
            width = .2f, photoAspect = 1.5f))
        scene {
            tap(Offset(120f, 110f))
            assertEquals("A", editor.selected)
            val mark = Offset(510f, 350f)
            sendPointerEvent(PointerEventType.Press, mark)
            assertEquals(SIGNATURE, editor.selected)
            sendPointerEvent(PointerEventType.Move, Offset(200f, 160f))
            render().close()
            sendPointerEvent(PointerEventType.Release, Offset(200f, 160f))
            val result = design.overlay!!.rect(1.5f)
            assertEquals(140f / 600f, result.x, .0001f)
            assertEquals(130f / 400f, result.y, .0001f)
            assertTrue(editor.undo())
            assertEquals(.75f, design.overlay!!.rect(1.5f).x, .0001f)
            tap(Offset(120f, 110f))
            assertEquals("A", editor.selected)
        }
    }

    @Test fun clickingCancelDoesNotCommitOnFocusLossAndDoneCommitsOnce() {
        val initial = design
        editor.editText(new = true)
        editor.type("Draft")
        val content = ImageComposeScene(600, 110, Density(1f)) {
            FrameMarkTheme {
                Box(Modifier.fillMaxSize()) {
                    CanvasTextStrip(editor, Modifier.align(Alignment.BottomCenter))
                }
            }
        }
        try {
            repeat(6) { content.render().close() }
            // The 460 dp strip is centred. The buttons are 160 and 204 dp to
            // the right of the stage centre. Pressing one transfers focus.
            content.tap(Offset(460f, 72f))
            assertNull(editor.textId)
            assertEquals(initial, design)
            assertEquals(0, writes)
            editor.editText(new = true)
            editor.type("Confirmed")
            repeat(6) { content.render().close() }
            content.tap(Offset(504f, 72f))
            assertNull(editor.textId)
            assertEquals("Confirmed", design.layers.last().text)
            assertEquals(1, writes)
        } finally {
            content.close()
        }
    }
}
