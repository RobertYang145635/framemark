package com.framemark.native.engine.contract

/**
 * Text geometry and edit identity reported by a renderer. Coordinates and font
 * metrics are in pixels of the corresponding [NativeImage].
 *
 * [located] is separate from the numeric rectangle for backwards compatibility:
 * render reports that do not carry geometry use zero placeholders but must never
 * be interpreted as a real top-left position.
 */
data class TextSlot(
    val id: String,
    val text: String,
    val x: Double,
    val y: Double,
    val w: Double,
    val h: Double,
    val fontSize: Double?,
    val baseline: Double?,
    val lines: Int,
    /** Declared node with no draw for this photo (never dropped from the model). */
    val present: Boolean = true,
    /** Report draw with no declared node; [id] is the report path or sequence. */
    val unmapped: Boolean = false,
    val optional: Boolean = false,
    /** Engine IR node path (`b…/g…`) where available. */
    val nodePath: String? = null,
    /** Stable flat-parameter identity (`b…/g…` or `hand:<scope>:<id>`). */
    val key: String? = null,
    /** Unmodified source content, before any per-slot text override. */
    val raw: String = "",
    /**
     * 「这是一张正常照片时，这一格会写什么」（引擎按节点 token 算的标准示例）。
     *
     * IR 的一行参数常由多个节点拼成（`23mm` / `f/1.8` / `1/125s` / `ISO250`），缺 EXIF 时
     * 每个节点各是一行空值；编辑器用它逐格画淡灰示例，而不是给每格塞同一整行。
     * 手写模板不上报这一项，那边仍按文字页角色取示例。
     */
    val sample: String = "",
    /** The renderer reports the row hidden while retaining its stable identity. */
    val hidden: Boolean = false,
    /** True only when [key] is a supported, explicit renderer identity. */
    val stable: Boolean = false,
    /** False when no trustworthy positive rectangle was reported. */
    val located: Boolean = false,
    /**
     * True when this row came from an **interactive-tier** preview render.
     *
     * The interactive tier (`product/PreviewTier.kt`) may decode the source photo at a
     * bounded edge, so its report is progress feedback, not the frame the user keeps:
     * the six hand "色卡" templates sample the photo and report slightly different hex
     * labels. `NativeEngine.preview` marks such reports; [TextSlotRegistry] never lets
     * one replace a final snapshot, and the 文字 page omits a provisional read-only
     * value instead of presenting a mid-drag sample as the final palette.
     */
    val provisional: Boolean = false,
)

private val irTextSlotKey = Regex("^b\\d+(/g\\d+)*$")
private val handTextSlotKey = Regex("^hand:.+:.+$")

/** Stable keys are deliberately restricted to the two explicit renderer protocols. */
fun isWritableTextSlotKey(key: String?): Boolean = when {
    key == null -> false
    irTextSlotKey.matches(key) -> true
    handTextSlotKey.matches(key) -> true
    else -> false
}
