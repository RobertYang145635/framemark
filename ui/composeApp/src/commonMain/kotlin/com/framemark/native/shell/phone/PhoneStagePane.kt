package com.framemark.native.shell.phone

import com.framemark.native.product.CANVAS_ID
import com.framemark.native.theme.AppearanceEnv
import com.framemark.native.theme.LocalFmColors
import com.framemark.native.theme.StageTone
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.framemark.native.catalog.model.InspectorCardModel
import com.framemark.native.catalog.model.LibraryCard
import com.framemark.native.ui.preview.LibraryPreview
import com.framemark.native.ui.preview.LibraryPreviewLoader
import com.framemark.native.shell.ExifSlotHintLayer
import com.framemark.native.shell.canvas.CanvasPreview
import com.framemark.native.shell.phone.PhoneHoldCompareChip
import com.framemark.native.shell.phone.PhoneStageBands
import com.framemark.native.shell.phone.PhoneStageChip
import com.framemark.native.shell.phone.PhoneStageFallback
import com.framemark.native.shell.phone.PhoneStageFallbackOverlay
import com.framemark.native.shell.phone.phoneStageGestures
import com.framemark.native.theme.FmDuration
import com.framemark.native.theme.FmEasing
import com.framemark.native.theme.FmPalette
import com.framemark.native.theme.FmSpacing
import com.framemark.native.theme.FmType
import com.framemark.native.theme.fmTweenSpec
import com.framemark.native.workflow.DesignSession
import com.framemark.native.engine.contract.DesignSnapshot
import com.framemark.native.engine.contract.ImageRect
import com.framemark.native.workflow.NativeEngine
import com.framemark.native.shell.preview.NativeStagePreview
import com.framemark.native.ui.preview.PhotoThumbnail
import com.framemark.native.workflow.PhotoTray
import com.framemark.native.workflow.PrimaryButton
import com.framemark.native.engine.contract.TextSlot
import com.framemark.native.workflow.TrayPhoto
import com.framemark.native.workflow.WatermarkSpec
import com.framemark.native.workflow.WorkflowEnv
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Last native frame's pixel size plus the engine photo box (overlay anchor). */
internal data class PreviewGeo(val w: Int, val h: Int, val photoRect: ImageRect?)

// ---------------------------------------------------------------------------
// Stage (photo fills the remaining height, report §7.2)
// ---------------------------------------------------------------------------

// The stage's photo band and pill band live in `PhoneStageBands` (phone package):
// the failed-preview placeholder draws inside the same photo band, so both places
// must read one definition.

/**
 * 舞台底色 = 设置里的「画布背景」档（深灰 / 中灰 / 浅灰），四套配色共用。
 *
 * 舞台上、编辑器顶栏（含状态栏条带）、以及底板圆角缺口背后的那一层都读**这一个**
 * 函数。三处必须同色：底板上圆角切掉的那两个小缺口只有落在舞台色上才看不见，
 * 落在别的颜色上就成了一块方形小耳朵（2026-11 的真机缺陷）。
 */
@Composable
internal fun phoneStageColor(): Color =
    LocalFmColors.current.stageColor(AppearanceEnv.controller?.settings?.stageTone ?: StageTone.Dark)

/**
 * The dark photo stage. The photo takes every dp the chrome leaves (report §7.2);
 * the two V2 hints — the current border name (bottom-left) and 按住看原图
 * (bottom-right) — sit in the band under it (demo `.pchip` / `.pcmp`).
 *
 * Gestures: pinch / drag while zoomed / double-tap reset, and the live watermark
 * overlay. Borders are changed from the sheet/list only.
 */
@Composable
internal fun StageArea(
    modifier: Modifier,
    card: LibraryCard?,
    model: InspectorCardModel?,
    activeDesign: DesignSnapshot?,
    session: DesignSession,
    tray: PhotoTray,
    compare: Boolean,
    zoom: Float,
    pan: Offset,
    previewGeo: PreviewGeo?,
    stageSize: IntSize,
    watermark: WatermarkSpec?,
    focusedTextSlotKey: String?,
    /** §3.3: the same row's display name (`左上 · 品牌`), computed by the 文字 page. */
    focusedTextSlotLabel: String?,
    renderFailure: String?,
    borderName: String?,
    undoNotice: Boolean,
    /** 「已换边框 · 撤销」：换边框现在是一条可撤销的历史（P0-2）。 */
    borderNotice: Boolean = false,
    /** 「已移除 · 撤销」的题目（刚删掉那张的文件名）；null = 这一条不出现。 */
    removeNoticeLabel: String? = null,
    focusMode: Boolean,
    density: Density,
    onStageSize: (IntSize) -> Unit,
    onTransform: (Offset, Offset, Float) -> Unit,
    onDoubleTap: () -> Unit,
    onCompareChange: (Boolean) -> Unit,
    onRedo: () -> Unit,
    onUndo: () -> Unit,
    /** 「已移除 · 撤销」那一下。 */
    onUndoRemove: () -> Unit = {},
    onFocusToggle: () -> Unit,
    onOpenBorder: () -> Unit,
    // 2026-11（UX 审查 P1-3）：这里曾经还声明 onOpenBatch / onApplyAll /
    // onOpenPhotoBatch / onOpenSettings 四个回调，舞台上一个控件都没用到 —— 签名在
    // 撒谎。舞台只画照片、边框名与裁切入口；「用到全部 N 张」真正接上的位置是边框
    // 面板的当前边框那一行（`PhoneBorderPanel` → `PhoneSheetHost`）。
    onRendered: (Int, Int, ImageRect?) -> Unit,
    onRenderStarted: () -> Unit,
    onFailed: (String) -> Unit,
    onTextSlots: ((Int, Int, List<TextSlot>) -> Unit)?,
    onWatermarkChange: (WatermarkSpec?) -> Unit,
    /** 这套边框这一张照片上有没有「缺参数」的占位要画（进过文字页后为 false）。 */
    showExifSlotHints: Boolean = false,
    /** 渲染报告里的文字行，用来定位缺口；与 `showExifSlotHints` 一起决定画不画。 */
    textSlots: List<com.framemark.native.engine.contract.TextSlot> = emptyList(),
    /** 缺值行对应的示例文案（淡灰占位），键是 slot key。 */
    exifSamples: Map<String, String> = emptyMap(),
    /**
     * 水印九宫格画不画在照片上（只有 水印 工具 + 真的有一层水印时为 true，
     * 见 `showsWatermarkAnchorLayer`）。它铺在照片矩形的九个格子上，点一格写回
     * `anchor`（0..8），与旧面板九宫格同一个写入路径。
     */
    showWatermarkAnchorLayer: Boolean = false,
    onWatermarkAnchorPick: (Int) -> Unit = {},
    /** 自由画布的图层编辑（非该卡为 null，舞台完全不画这一层）。 */
    canvasEditing: CanvasEditing? = null,
    /**
     * The user's crop choice for this photo, when the photo box really crops it.
     * Null on a box that shows the whole photo — there is nothing to choose then,
     * and the stage keeps its historical gestures and pills untouched.
     */
    crop: PhoneCropUi? = null,
) {
    val canvas = canvasEditing?.takeIf { card?.id == CANVAS_ID && activeDesign?.cardId == card.id }
    val activeCrop = crop?.takeIf { it.active }
    val cropActive = activeCrop != null
    // Motion batch 2 (2026-11-14): entering the crop editor is a 200 ms crossfade of
    // the stage **chrome** — the normal pills fade out, the crop pills and the crop
    // grid fade in. The photo and the crop rectangle are never animated: the photo
    // swaps instantly and the grid's frame is drawn from the live crop value every
    // frame (motion spec §3.1 #7). Leaving crop mode is a cut on purpose — the user
    // committed (完成/重置) and the result is the feedback (§4).
    val cropEnter = remember { Animatable(0f) }
    val cropEnterSpec = fmTweenSpec<Float>(FmDuration.standard, FmEasing.standard)
    // Visibility is separate from alpha: an alpha-0 overlay must not stay composed
    // (it would still be tap-targetable and would keep reporting semantics).
    var chromeVisible by remember { mutableStateOf(!cropActive) }
    var cropChromeVisible by remember { mutableStateOf(cropActive) }
    LaunchedEffect(cropActive) {
        if (cropActive) {
            cropChromeVisible = true
            cropEnter.animateTo(1f, cropEnterSpec)
            chromeVisible = false
        } else {
            chromeVisible = true
            cropEnter.snapTo(0f)
            cropChromeVisible = false
        }
    }
    Box(
        modifier = modifier.background(phoneStageColor()),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                // Keep the toolbar outside the photo and its pan/zoom transform.
                .then(if (canvas != null) Modifier
                    .padding(bottom = PhoneStageBands.photoBottom(focusMode) + PhoneCanvasBarHeight)
                    .clipToBounds() else Modifier)
                .padding(
                    start = PhoneStageBands.PhotoSide,
                    end = PhoneStageBands.PhotoSide,
                    top = PhoneStageBands.PhotoTop,
                    bottom = if (canvas != null) 14.dp else PhoneStageBands.photoBottom(focusMode),
                ),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .onSizeChanged { onStageSize(it) }
                    // While the crop editor owns the stage every drag belongs to the
                    // keep-region frame: the stage detectors would otherwise pan the
                    // preview underneath the crop (they never check consumption).
                    .then(
                        if (cropActive) {
                            Modifier
                        } else {
                            Modifier
                                // Pinch zoom + one-finger pan. (The old swipe-to-change-
                                // border gesture was removed; borders are changed from the
                                // sheet/list only.)
                                .phoneStageGestures(onTransform = onTransform)
                                .pointerInput(Unit) {
                                    detectTapGestures(onDoubleTap = { onDoubleTap() })
                                }
                        },
                    )
                    .graphicsLayer {
                        scaleX = zoom
                        scaleY = zoom
                        translationX = pan.x
                        translationY = pan.y
                    },
                contentAlignment = Alignment.Center,
            ) {
                val comparePath = tray.selected?.path ?: WorkflowEnv.platform?.samplePhotoPath()
                if (activeCrop != null) {
                    // The crop editor replaces the frame: it has to show the whole
                    // photo, which the engine frame has already cut down. Only the
                    // scrim/frame/thirds grid fades in (`appearProgress`); the photo
                    // itself is composed at full opacity from the first frame.
                    PhoneCropLayer(
                        ui = activeCrop,
                        appearProgress = { cropEnter.value },
                        modifier = Modifier.fillMaxSize(),
                    )
                } else if (compare && comparePath != null) {
                    // Hold-to-compare: the raw photo, no design frame, no fake overlay.
                    Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center,
                    ) {
                        PhotoThumbnail(
                            path = comparePath,
                            maxEdge = 2048,
                            cornerRadius = 0.dp,
                            contentScale = ContentScale.Fit,
                            modifier = Modifier.fillMaxSize(),
                            // 深色舞台上原图按 Fit 显示时，信箱区必须是舞台底色；
                            // 缩略图默认的占位渐变是浅色，会在两侧/上下露白边。
                            showBackdrop = false,
                        )
                    }
                } else when {
                    card == null -> StagePlaceholder(tray = tray, onOpenBorder = onOpenBorder)
                    canvas != null && activeDesign != null && NativeEngine.supports(card.id) -> {
                        CanvasPreview(
                            card = card, design = activeDesign, editor = canvas.editor,
                            overlay = watermark?.toOverlay(watermark.photoAspect),
                            path = tray.selected?.path, onRendered = onRendered, onFailed = onFailed,
                        ) { geo, ready, slots ->
                            PhoneCanvasEditor(canvas.editor, geo, stageSize, zoom, ready, slots) {
                                if (showWatermarkAnchorLayer && watermark != null && canvas.editor.selected == null) {
                                    PhoneWatermarkAnchorLayer(
                                        geo, stageSize, density, canvasAnchor(watermark), onWatermarkAnchorPick,
                                    )
                                }
                            }
                        }
                    }
                    NativeEngine.supports(card.id) -> NativeStagePreview(
                        // The phone stage deliberately omits `overlay`: WatermarkOverlay
                        // is the single live watermark layer. Rendering it here as well
                        // would make the throttled native frame show a second watermark.
                        card = card,
                        // The project design is the source of truth once this photo
                        // has one: it carries the flat slot overrides the text panel
                        // writes, so a restart renders the stored rows instead of a
                        // stale cached frame.
                        design = activeDesign?.takeIf { it.cardId == card.id }
                            ?: NativeEngine.designOf(card, model, session),
                        modifier = Modifier.fillMaxSize(),
                        onRendered = onRendered,
                        onRenderStarted = onRenderStarted,
                        onFailed = onFailed,
                        onTextSlots = onTextSlots,
                        highlightedTextSlotKey = focusedTextSlotKey,
                        highlightedTextSlotLabel = focusedTextSlotLabel,
                    )
                    else -> Box(modifier = Modifier.fillMaxSize()) {
                        LibraryPreview(card = card, modifier = Modifier.fillMaxSize())
                    }
                }
                // 缺拍摄参数的行：给一圈极淡虚线（只在编辑器里，进过「文字」页就不再画）。
                if (!compare && !cropActive && showExifSlotHints) {
                    previewGeo?.let { geo ->
                        ExifSlotHintLayer(
                            slots = textSlots,
                            samples = exifSamples,
                            bitmapWidth = geo.w,
                            bitmapHeight = geo.h,
                            boxSize = stageSize,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                }
                if (!compare && !cropActive) {
                    if (canvas == null) watermark?.let { spec ->
                        previewGeo?.let { geo ->
                            WatermarkOverlay(
                                spec = spec,
                                geo = geo,
                                stage = stageSize,
                                density = density,
                                onChange = onWatermarkChange,
                            )
                        }
                    }
                    // 九宫格画在水印层之上：位置选择在画布上，面板只留参数行。
                    if (showWatermarkAnchorLayer && canvas == null) {
                        val spec = watermark
                        val geo = previewGeo
                        if (spec != null && geo != null) {
                            PhoneWatermarkAnchorLayer(
                                geo = geo,
                                stage = stageSize,
                                density = density,
                                anchor = spec.anchor,
                                onPick = onWatermarkAnchorPick,
                            )
                        }
                    }
                }
            }
        }
        if (canvas != null && !compare && !cropActive) {
            PhoneCanvasToolbar(
                canvas,
                Modifier.align(Alignment.BottomCenter)
                    .padding(bottom = PhoneStageBands.photoBottom(focusMode)),
            )
        }
        // 缺陷 2（"像别人家的照片"）：预览彻底失败时舞台显示的是内置静态样张，它自带
        // 白边和山景，看起来就是一张别人的照片。这里给样张压一层 12 % 的舞台底色，再
        // 正中间放一枚「示例图 · 当前照片预览暂不可用」胶囊 —— 只画，不改变回退触发条件，
        // 也不进渲染管线。覆盖层只铺照片带（PhoneStageBands），下沿在胶囊带之上 2 dp。
        // The crop editor draws the photo itself, so the fallback wash would only
        // dim the user's own picture there.
        if (
            !cropActive &&
            PhoneStageFallback.showsPlaceholder(
                renderFailure = renderFailure,
                compare = compare,
            )
        ) {
            PhoneStageFallbackOverlay(
                focusMode = focusMode,
                modifier = Modifier.fillMaxSize(),
            )
        }
        PhoneStageOverlays(
            undoNotice = undoNotice,
            borderNotice = borderNotice,
            removeNoticeLabel = removeNoticeLabel,
            onRedo = onRedo,
            onUndo = onUndo,
            onUndoRemove = onUndoRemove,
        )
        if (!focusMode) {
            // Two chrome sets overlap for exactly the length of the enter transition:
            // the normal pills fade out and the crop pills fade in, both driven by the
            // one `cropEnter` progress. `.pchip` says which border is applied (or 原图
            // while comparing) and, like the showcase, appends the one hint that
            // explains what the stage can do right now. A non-native card and a failed
            // render say so here instead of stacking another floating badge.
            if (chromeVisible) {
                val hint = when {
                    compare -> null
                    renderFailure != null -> "预览失败 · 显示静态图"
                    card == null -> null
                    !NativeEngine.supports(card.id) -> "静态预览"
                    else -> null
                }
                PhoneStageChip(
                    text = when {
                        compare -> "原图"
                        canvas != null -> canvas.layerLabel()
                        borderName == null -> "未选边框"
                        // 配色方案 §4.1：已应用边框的名称只在底板「当前项」一处；
                        // 画布 chip 只承担定位/手势提示。专注模式收起底板时例外，
                        // 那时名称只能靠这块 chip 传达。
                        focusMode -> borderName
                        else -> "边框"
                    },
                    onClick = if (canvas != null && !compare && canvas.hasItems) ({ canvas.selectNext() }) else null,
                    description = if (canvas != null) canvas.layerLabel() else borderName?.let { "当前边框：$it" } ?: "当前边框",
                    hint = hint ?: canvas?.hint()?.takeUnless { compare },
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(start = PhoneStageBands.PillInset, bottom = PhoneStageBands.PillInset)
                        .graphicsLayer { alpha = 1f - cropEnter.value },
                )
                if (card != null) {
                    Row(
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(end = PhoneStageBands.PillInset, bottom = PhoneStageBands.PillInset)
                            .graphicsLayer { alpha = 1f - cropEnter.value },
                        horizontalArrangement = Arrangement.spacedBy(FmSpacing.sm),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        // A small, always-visible entry — not a long-press and not a menu.
                        // While the group is fading out (crop already active) the taps are
                        // dropped instead of entering crop mode twice.
                        if (crop != null) {
                            PhoneCropEntryChip(
                                onClick = { if (!cropActive) crop.onEnter() },
                                marked = !crop.crop.isDefault,
                            )
                        }
                        PhoneHoldCompareChip(
                            comparing = compare,
                            onCompareChange = { if (!cropActive) onCompareChange(it) },
                        )
                    }
                }
            }
            if (cropChromeVisible) {
                PhoneStageChip(
                    text = "裁切保留区域",
                    description = "裁切保留区域",
                    hint = "单指拖动 · 双指缩放",
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(start = PhoneStageBands.PillInset, bottom = PhoneStageBands.PillInset)
                        .graphicsLayer { alpha = cropEnter.value },
                )
                if (activeCrop != null) {
                    // 重置 restores the frame to the engine's own region; 完成 is the one
                    // exit that writes the crop into the design (and thus the export).
                    PhoneCropActionRow(
                        onReset = activeCrop.onReset,
                        onDone = activeCrop.onDone,
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(end = PhoneStageBands.PillInset, bottom = PhoneStageBands.PillInset)
                            .graphicsLayer { alpha = cropEnter.value },
                    )
                }
            }
        }
    }
}

/**
 * 导入照片、还没选边框时的画布：照片 + **唯一那枚主按钮**。
 *
 * 2026-11（UX 审查）：产品是「导入 → 选边框 → 微调 →（要水印再加）→ 导出」，所以
 * 这一屏的全部内容就是「选边框」这一个动作。按钮放在照片正中（离刚导入的图最近），
 * 用的是全局主按钮 [PrimaryButton]，和别处的主行动同一套视觉。这里**不加**副标题、
 * 不加步骤说明、不加提示条 —— 删掉那些字用户照样知道该点它，那它们就是多余的。
 */
@Composable
private fun StagePlaceholder(tray: PhotoTray, onOpenBorder: () -> Unit) {
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        PhotoThumbnail(
            path = tray.selected?.path,
            maxEdge = 1080,
            cornerRadius = 0.dp,
            modifier = Modifier.fillMaxSize(),
        )
        PrimaryButton(
            text = PhoneBorderPageState.CHOOSE_LABEL,
            onClick = onOpenBorder,
        )
    }
}

/**
 * Live watermark on the transformed stage: Compose draws it while the user drags /
 * slides, so the feedback tracks pinch/pan instantly; the engine gets the same
 * rect as an `OverlaySpec` for export.
 */
@Composable
private fun BoxScope.WatermarkOverlay(
    spec: WatermarkSpec,
    geo: PreviewGeo,
    stage: IntSize,
    density: Density,
    onChange: (WatermarkSpec?) -> Unit,
) {
    if (geo.w <= 0 || geo.h <= 0 || stage.width <= 0 || stage.height <= 0) return
    // The overlay lives inside the stage's photo box, which has no extra padding:
    // the draw box is exactly the box the preview fills with ContentScale.Fit.
    val availW = stage.width.toFloat()
    val availH = stage.height.toFloat()
    if (availW <= 1f || availH <= 1f) return
    val scale = minOf(availW / geo.w, availH / geo.h)
    val left = (availW - geo.w * scale) / 2f
    val top = (availH - geo.h * scale) / 2f
    val pr = geo.photoRect ?: run {
        // Never fall back to the full canvas: that would place the watermark on
        // the border/footer when the engine has not reported the photo box yet.
        return
    }
    val photoW = pr.w * scale
    val photoH = pr.h * scale
    if (photoW <= 1f || photoH <= 1f) return
    val aspect = photoW / photoH

    // The Compose layer is the only phone watermark layer. Every gesture sample is
    // drawn locally, but the project value is published on the shared drag bubble
    // (`rememberDragCommit`, 10 Hz + commit on release) so a drag cannot force the
    // whole editor/project to recompose per touch sample.
    val latestOnChange by rememberUpdatedState(onChange)
    val latestSpec by rememberUpdatedState(spec)
    val commit = rememberDragCommit(spec) { next -> latestOnChange(next) }
    val liveSpec = if (commit.dragging) commit.live else spec

    val r = liveSpec.rect(aspect)
    val box = liveSpec.aabb(aspect)
    // Draw and clip with the angle the geometry (and the engine) actually use.
    val rotation = liveSpec.rotation.coerceIn(-WatermarkSpec.MAX_ROTATION, WatermarkSpec.MAX_ROTATION)

    // The rotated image is clipped to its AABB, not to the unrotated draw rect;
    // otherwise the corners would be cut off at 45°/90°. The box is rounded
    // outward in pixels, so the rotated layer can never be cropped by its own
    // box, and the inner box is `requiredSize` — a plain `size` would be coerced
    // by the clip box's constraints and squash the PNG (visible at 90°).
    val layer = watermarkLayerPx(
        rect = r,
        aabb = box,
        photoLeft = left + pr.x * scale,
        photoTop = top + pr.y * scale,
        photoWidth = photoW,
        photoHeight = photoH,
        rotation = rotation,
    )
    val hit = layer.hitBox

    LaunchedEffect(aspect, liveSpec.photoAspect) {
        if (abs(aspect - liveSpec.photoAspect) > 0.01f) {
            commit.nudge(liveSpec.copy(photoAspect = aspect))
        }
    }

    Box(
        modifier = Modifier
            // The stage Box centers its children; without this the photo-box
            // offset would be added to the centered position and the watermark
            // would drift down onto the border/footer.
            .align(Alignment.TopStart)
            .offset { IntOffset(hit.left.roundToInt(), hit.top.roundToInt()) }
            .size(
                with(density) { hit.width.toDp() },
                with(density) { hit.height.toDp() },
            )
            .clipToBounds()
            // 拖动节点放在**未旋转**的 AABB 框上（2026-11-18）。挂在
            // `graphicsLayer` 里时 `drag.x/drag.y` 是水印自己的局部轴：旋转 45°
            // 后手指横拖 (100, 0) 会被当成 (70.7, 70.7)，水印斜着走。移到外侧后
            // delta 就是屏幕轴，映射只是除以照片宽高，与角度无关。
            // 触控面 = AABB：比旋转后的可见图形略大（45° 时约 2 倍面积），
            // 照片其余位置仍归舞台平移，九宫格热点仍先命中。
            .pointerInput(liveSpec.path, aspect) {
                detectDragGestures(
                    onDragStart = { commit.sample(latestSpec) },
                    onDragEnd = { commit.release() },
                    onDragCancel = { commit.release() },
                ) { change, drag ->
                    change.consume()
                    val nudge = watermarkDragNudge(drag.x, drag.y, photoW, photoH)
                    commit.sample(commit.live.withRectNudge(nudge.dx, nudge.dy, aspect))
                }
            },
    ) {
        Box(
            modifier = Modifier
                .offset { IntOffset(layer.imageLeft - layer.clipLeft, layer.imageTop - layer.clipTop) }
                .requiredSize(
                    with(density) { layer.imageWidth.toFloat().toDp() },
                    with(density) { layer.imageHeight.toFloat().toDp() },
                )
                .graphicsLayer { rotationZ = rotation },
        ) {
            // The tray thumbnail path re-encodes to JPEG (no alpha); the overlay
            // must keep the PNG alpha so it reads the same as the exported file.
            val wmBitmap by produceState<androidx.compose.ui.graphics.ImageBitmap?>(
                initialValue = null,
                key1 = liveSpec.path,
            ) {
                value = withContext(Dispatchers.Default) {
                    runCatching {
                        WorkflowEnv.platform?.readBytes(liveSpec.path)?.let {
                            LibraryPreviewLoader.decode(it)
                        }
                    }.getOrNull()
                }
            }
            val ready = wmBitmap
            if (ready != null) {
                Image(
                    bitmap = ready,
                    contentDescription = null,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize().alpha(liveSpec.opacity),
                )
            }
        }
    }
}

// ---------------------------------------------------------------------------
// Photo strip
// ---------------------------------------------------------------------------

/** 一格缩略图 + 格间距（`PhotoTile` 的 52 × 48 + 6 间距）。 */
internal const val PHOTO_TILE_STRIDE_DP = 58

/**
 * 展开照片条时要不要滚、滚到哪：当前照片已经完整可见就返回 null（不打扰手动滑动），
 * 否则把它居中。`scroll` 是**编辑器持有**的滚动位置 —— 收起/展开、键盘弹起都不会
 * 让它回到开头（WP-Q2⑥ 摩擦二：展开只看得到第 1–7 张，关掉键盘又跳回开头）。
 */
internal fun photoStripScrollTarget(
    index: Int,
    stride: Float,
    viewport: Float,
    current: Float,
    maxValue: Float,
): Float? {
    if (index < 0 || stride <= 0f || viewport <= 0f) return null
    val start = index * stride
    val end = start + stride
    if (start >= current && end <= current + viewport) return null
    return (start - (viewport - stride) / 2f).coerceIn(0f, maxValue.coerceAtLeast(0f))
}

@Composable
internal fun PhotoStrip(
    tray: PhotoTray,
    onSelect: (TrayPhoto) -> Unit,
    onRemove: (TrayPhoto) -> Unit,
    onAdd: () -> Unit,
    customIds: Set<Int> = emptySet(),
    /** 收起/展开不丢的滚动位置，由 [com.framemark.native.shell.PhoneEditor] 持有。 */
    scroll: androidx.compose.foundation.ScrollState = androidx.compose.foundation.rememberScrollState(),
    modifier: Modifier = Modifier,
) {
    val density = androidx.compose.ui.platform.LocalDensity.current
    val stridePx = with(density) { PHOTO_TILE_STRIDE_DP.dp.toPx() }
    // 每次展开都对着当前照片定位：16 张时打开就停在第 16 张，而不是第 1 张。
    LaunchedEffect(Unit) {
        val index = tray.items.indexOfFirst { it.id == tray.selected?.id }
        val target = photoStripScrollTarget(
            index = index,
            stride = stridePx,
            viewport = scroll.viewportSize.toFloat(),
            current = scroll.value.toFloat(),
            maxValue = scroll.maxValue.toFloat(),
        )
        if (target != null) scroll.scrollTo(target.toInt())
    }
    // 托盘是**舞台的一部分**：底色跟舞台同一个（设置里的画布背景），不另起一条白带。
    // 以前这里铺的是 `surface`，于是屏幕自上而下变成「深色舞台 / 白条 / 白底板」三条，
    // 白条上还留着大半行空处 —— 看着像第三条工具栏。现在缩略图直接浮在舞台上，
    // 底板那条圆角就是唯一的分界（与「底板背后那一层必须是舞台色」是同一条规则）。
    Box(
        modifier = modifier
            .background(phoneStageColor())
            .padding(start = 12.dp, end = 12.dp, top = 2.dp, bottom = 10.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .horizontalScroll(scroll),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            tray.items.forEachIndexed { index, photo ->
                PhotoTile(
                    photo = photo,
                    index = index + 1,
                    selected = photo.id == tray.selected?.id,
                    customized = photo.id in customIds,
                    onSelect = { onSelect(photo) },
                    onRemove = { onRemove(photo) },
                )
            }
            AddPhotoTile(onAdd = onAdd)
        }
    }
}

@Composable
private fun PhotoTile(
    photo: TrayPhoto,
    index: Int,
    selected: Boolean,
    customized: Boolean,
    onSelect: () -> Unit,
    onRemove: () -> Unit,
) {
    // Keep selection and removal in separate gestures. An embedded remove badge
    // receives an expanded touch target that could swallow the tile centre.
    val isSelected = selected
    var showActions by remember(photo.id) { mutableStateOf(false) }
    Box(
        modifier = Modifier
            .size(width = 52.dp, height = 48.dp)
            .clip(RoundedCornerShape(7.dp))
            .background(FmPalette.surfaceMuted)
            .border(
                width = if (isSelected) 2.dp else 1.dp,
                color = if (isSelected) FmPalette.primary else FmPalette.outline,
                shape = RoundedCornerShape(7.dp),
            )
            .semantics(mergeDescendants = true) {
                contentDescription = "${photo.label}，第${index}张，长按管理照片"
                role = Role.RadioButton
                this.selected = isSelected
                stateDescription = if (isSelected) "当前照片" else "未选中"
            }
            .combinedClickable(
                onClick = onSelect,
                onLongClickLabel = "管理照片",
                onLongClick = { showActions = true },
            ),
    ) {
        PhotoThumbnail(
            path = photo.path ?: WorkflowEnv.platform?.samplePhotoPath(),
            maxEdge = 192,
            cornerRadius = 6.dp,
            modifier = Modifier.fillMaxSize(),
        )
        if (customized) {
            Text(
                text = "改",
                style = FmType.labelSmall.copy(fontSize = 10.sp),
                color = FmPalette.onPrimary,
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(2.dp)
                    .clip(RoundedCornerShape(4.dp))
                    .background(FmPalette.primaryStrong)
                    .padding(horizontal = 3.dp, vertical = 1.dp),
            )
        }
        Text(
            text = index.toString().padStart(2, '0'),
            style = FmType.labelSmall.copy(fontSize = 10.sp),
            color = if (isSelected) FmPalette.primaryStrong else FmPalette.onSurfaceSecondary,
            modifier = Modifier
                .align(Alignment.BottomStart)
                .padding(3.dp),
        )
        DropdownMenu(
            expanded = showActions,
            onDismissRequest = { showActions = false },
        ) {
            DropdownMenuItem(
                text = {
                    Column {
                        Text("移出项目")
                        Text("保留原文件", style = FmType.labelSmall)
                    }
                },
                onClick = { showActions = false; onRemove() },
            )
            DropdownMenuItem(
                text = { Text("取消") },
                onClick = { showActions = false },
            )
        }
    }
}

private fun Modifier.dashedBorder(color: Color, radius: androidx.compose.ui.unit.Dp): Modifier =
    drawBehind {
        val width = 1.5.dp.toPx()
        drawRoundRect(
            color = color,
            topLeft = Offset(width / 2f, width / 2f),
            size = Size(size.width - width, size.height - width),
            cornerRadius = CornerRadius(radius.toPx()),
            style = Stroke(
                width = width,
                pathEffect = PathEffect.dashPathEffect(floatArrayOf(5.dp.toPx(), 4.dp.toPx())),
            ),
        )
    }

@Composable
private fun AddPhotoTile(onAdd: () -> Unit) {
    // 浮在舞台上，所以不能再铺一块白色底板：虚线框与文字都用舞台墨色。
    Column(
        modifier = Modifier
            .size(width = 52.dp, height = 48.dp)
            .clip(RoundedCornerShape(7.dp))
            .background(FmPalette.stageInk.copy(alpha = 0.06f))
            // WP-T report §1.6 item 9: the dashed "add photo" outline is a token now.
            .dashedBorder(FmPalette.stageInk.copy(alpha = 0.32f), 7.dp)
            .semantics(mergeDescendants = true) {
                contentDescription = "添加照片"
                role = Role.Button
            }
            .clickable(onClick = onAdd),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(
            "＋",
            style = FmType.titleSmall.copy(fontSize = 14.sp),
            color = FmPalette.stageInk.copy(alpha = 0.75f),
        )
        Text(
            "添加",
            style = FmType.labelSmall.copy(fontSize = 10.sp),
            color = FmPalette.stageInk.copy(alpha = 0.75f),
        )
    }
}
