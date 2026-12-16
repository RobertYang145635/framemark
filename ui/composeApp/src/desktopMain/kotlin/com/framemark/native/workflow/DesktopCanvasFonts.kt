package com.framemark.native.workflow

import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.platform.Typeface
import com.framemark.native.engine.RuntimePaths
import org.jetbrains.skia.FontMgr
import org.jetbrains.skia.FontStyle
import java.io.File

/** Match the hand renderer's Inter faces and whole-line CJK fallback. */
internal object DesktopCanvasFonts {
    private class Face(val typeface: org.jetbrains.skia.Typeface, name: String) {
        val family = FontFamily(Typeface(typeface, name))
    }

    private val faces = mutableMapOf<Int, Face?>()
    private val regular by lazy { fallback(false) }
    private val bold by lazy { fallback(true) }

    private fun fallback(bold: Boolean): Face? {
        val style = if (bold) FontStyle.BOLD else FontStyle.NORMAL
        return FontMgr.default.matchFamilyStyle("Microsoft YaHei", style)?.let { Face(it, "CanvasYaHei-$bold") }
    }

    private fun inter(weight: Int): Face? = runCatching {
        val dir = RuntimePaths.layout().handExtraFontsDir ?: return null
        val path = File(dir, "Inter-$weight.ttf")
        FontMgr.default.makeFromFile(path.path)?.let { Face(it, "CanvasInter-$weight") }
    }.getOrNull()

    @Synchronized
    fun forText(text: String, weight: Int): FontFamily? {
        val w = when {
            weight < 500 -> 400
            weight < 600 -> 500
            weight < 700 -> 600
            else -> 700
        }
        if (w !in faces) faces[w] = inter(w)
        val base = faces[w] ?: return null
        val missing = base.typeface.getStringGlyphs(text).any { it.toInt() == 0 }
        return if (missing) (if (w >= 600) bold else regular)?.family else base.family
    }
}
