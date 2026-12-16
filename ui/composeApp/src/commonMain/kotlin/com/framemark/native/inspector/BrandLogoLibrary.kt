package com.framemark.native.inspector

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.framemark.native.library.Json
import com.framemark.native.library.jsonList
import com.framemark.native.library.jsonMap
import com.framemark.native.library.jsonString
import com.framemark.native.product.ControlOption
import com.framemark.native.theme.FmElevation
import com.framemark.native.theme.FmPalette
import com.framemark.native.theme.fmElevated
import com.framemark.native.theme.FmRadii
import com.framemark.native.theme.FmSpacing
import com.framemark.native.theme.FmType
import com.framemark.native.workflow.DesignSession
import com.framemark.native.resources.Res
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.compose.resources.decodeToImageBitmap
import com.framemark.native.workflow.trackTextEditing

/**
 * Brand Logo library (port of the webview `BrandPicker`).
 *
 * The old page was a 64-row text dropdown with no preview and no notion of a version,
 * which is why a pick often looked like nothing happened. This is the same information
 * architecture as the shipped webview version: brand grid with search + 相机/手机 filter,
 * a version page grouped by era, a 已选 badge, and 自动匹配 as an explicit choice.
 *
 * Native rendering keeps the catalog asset key as the persisted value. A cut is
 * selectable only when its exact preview resource is packaged; the renderers
 * resolve that same key to a platform-safe asset without substituting another cut.
 *  - Light/dark surface locking is not evaluated at runtime (no per-card surface here),
 *    so the surface of a version is shown as a badge instead of a lock.
 */
private const val LOGO_PREVIEW_DIR = "files/logov/"

data class LogoCut(
    val assetKey: String,
    val file: String,
    val preview: String,
    /**
     * Catalog `cuts[].ink`: `dark` / `light` / `color` / `ambiguous`. It only decides
     * the label of the swatch (黑标 / 白标 / 彩标), never the persisted value.
     */
    val ink: String = "",
)

data class LogoVersion(
    val id: String,
    val name: String,
    val era: String,
    val years: String,
    val surface: String,
    val cuts: List<LogoCut>,
) {
    val primaryStem: String? get() = cuts.firstOrNull()?.assetKey
    /** The webp this version is drawn with in the signed-off webview page. */
    val preview: String? get() = cuts.firstOrNull()?.preview
}

data class LogoBrand(
    val key: String,
    val label: String,
    val cn: String,
    val group: String,
    val canonicalVersion: String?,
    val versions: List<LogoVersion>,
    /** Source brands folded into this one, e.g. LUMIX → Panasonic. */
    val merged: List<String> = emptyList(),
) {
    fun stemFor(versionId: String?): String? {
        val preferred = versions.firstOrNull { it.id == versionId }
            ?: versions.firstOrNull { it.id == canonicalVersion }
            ?: versions.firstOrNull()
        return preferred?.primaryStem
    }

    /** Brand tile art: the canonical version's own webp, else the first version's. */
    val preview: String?
        get() = (versions.firstOrNull { it.id == canonicalVersion } ?: versions.firstOrNull())?.preview
}

/** Parsed catalog; [Res.readBytes] is the only source, so both platforms agree. */
object LogoBrandCatalog {
    private var cached: List<LogoBrand>? = null

    suspend fun load(): List<LogoBrand> {
        cached?.let { return it }
        val text = runCatching {
            withContext(Dispatchers.Default) { Res.readBytes("files/data/logos.json").decodeToString() }
        }.getOrNull() ?: return emptyList()
        return parse(text).also { cached = it }
    }

    internal fun parse(text: String): List<LogoBrand> = runCatching {
        val root = Json.parse(text).jsonMap()
        val rawBrands = root["brands"].jsonList().mapNotNull { raw ->
            val b = raw.jsonMap()
            val key = b.jsonString("key")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            key to b
        }
        val metaByKey = rawBrands.toMap()
        // Same folding as the signed-off page: LUMIX belongs to Panasonic, LUMO to OPPO,
        // and those two keys are not shown on their own (61 brands, not 63).
        val folded = mapOf("lumix" to "panasionic", "lumo" to "oppo")
        val displayKeys = LinkedHashSet<String>()
        rawBrands.forEach { (key, _) -> displayKeys += folded[key] ?: key }
        displayKeys.mapNotNull { displayKey ->
            val meta = metaByKey[displayKey] ?: return@mapNotNull null
            val sourceKeys = rawBrands.map { it.first }.filter { (folded[it] ?: it) == displayKey }
            val versions = root["versions"].jsonList().mapNotNull { vraw ->
                val v = vraw.jsonMap()
                val brandKey = v.jsonString("brandKey") ?: return@mapNotNull null
                if (brandKey !in sourceKeys) return@mapNotNull null
                // Only the versions the product page offers (218 of 268).
                if (v["selected"] != true) return@mapNotNull null
                LogoVersion(
                    id = v.jsonString("id") ?: return@mapNotNull null,
                    name = v.jsonString("name").orEmpty(),
                    era = v.jsonString("era") ?: "current",
                    years = v.jsonString("years").orEmpty(),
                    surface = v.jsonString("surface") ?: "light",
                    cuts = v["cuts"].jsonList().mapNotNull { craw ->
                        val c = craw.jsonMap()
                        val stem = c.jsonString("assetKey")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                        val resolved = c.jsonString("resolvedPath").orEmpty()
                        val preview = resolved.substringAfter("/assets/", "")
                            .takeIf { it.isNotBlank() }
                            ?.replace("/", "__")
                            .orEmpty()
                        LogoCut(stem, c.jsonString("file").orEmpty(), preview, c.jsonString("ink").orEmpty())
                    },
                )
            }
            if (versions.isEmpty()) return@mapNotNull null
            LogoBrand(
                key = displayKey,
                label = meta.jsonString("label") ?: displayKey,
                cn = meta.jsonString("cn").orEmpty(),
                group = meta.jsonString("group") ?: "camera",
                canonicalVersion = meta.jsonString("canonicalVersion"),
                versions = versions,
                merged = sourceKeys.filter { it != displayKey }
                    .map { metaByKey[it]?.jsonString("label") ?: it },
            )
        }
    }.getOrDefault(emptyList())

    /** Exact cut lookup. The returned key is the value persisted by the project. */
    suspend fun cutForAssetKey(assetKey: String): LogoCut? {
        if (assetKey.isBlank()) return null
        return load().asSequence()
            .flatMap { it.versions.asSequence() }
            .flatMap { it.cuts.asSequence() }
            .firstOrNull { it.assetKey == assetKey }
    }

    /**
     * 照片品牌键 → 自动匹配该画的字标（`<key>_black`，没有就退回 canonical version）。
     *
     * 这是**渲染器在每一帧**要问的那一步：设计里没有显式选择时（空 / `auto`），两个
     * 平台都按照片 EXIF 的 `Make` 走到这里，再把结果当 hand 引擎的 `logo` 传下去。
     * 品牌不在库里 / 目录载入失败 → null，引擎退回卡片自带字标（旧行为，不报错）。
     *
     * 放在目录上而不是渲染器里：渲染器只允许向下依赖 `product`，这一层是它已经
     * 在用的目录入口；厂商名 → 品牌键的匹配表仍只有 `product.PhotoBrandKeys` 一份。
     */
    suspend fun autoCutForBrandKey(brandKey: String?): String? {
        val key = brandKey?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val brand = load().firstOrNull { it.key == key } ?: return null
        return LogoPhotoBrand.autoCutKey(brand)
    }

    /**
     * 持久化的 cut 键 → 打包的预览 webp 名（`files/logov/` 里的文件名）。
     * 「当前 Logo」卡拿到的值是 cut 键，而占位图加载器认的是 webp 名，两者不同，
     * 中间这一步不能省；找不到就是真的没有这枚字标，返回 null。
     */
    suspend fun previewForAssetKey(assetKey: String): String? =
        cutForAssetKey(assetKey)?.preview?.takeIf { it.isNotBlank() }

    /** Read the exact catalog WebP bytes used by both native platform adapters. */
    suspend fun readCutBytes(assetKey: String): ByteArray {
        val cut = cutForAssetKey(assetKey)
            ?: throw IllegalArgumentException("Logo asset is not in the selected catalog: $assetKey")
        val preview = cut.preview.takeIf { it.matches(Regex("[A-Za-z0-9_.-]+(?:__[A-Za-z0-9_.-]+)*\\.webp")) }
            ?: throw IllegalArgumentException("Logo asset has no packaged WebP: $assetKey")
        return Res.readBytes("$LOGO_PREVIEW_DIR$preview")
    }
}

/** Version art exactly as the signed-off webview page draws it (webp from `assets/`). */
internal object LogoPreviewBits {
    private val cache = mutableStateMapOf<String, ImageBitmap?>()
    private val order = ArrayDeque<String>()

    fun get(key: String): ImageBitmap? = cache[key]

    suspend fun load(key: String): ImageBitmap? {
        if (key.isBlank()) return null
        if (cache.containsKey(key)) return cache[key]
        val bitmap = runCatching {
            withContext(Dispatchers.Default) {
                Res.readBytes("$LOGO_PREVIEW_DIR$key").decodeToImageBitmap()
            }
        }.getOrNull()
        cache[key] = bitmap
        order.addLast(key)
        while (order.size > 128) cache.remove(order.removeFirst())
        return bitmap
    }
}

@Composable
internal fun rememberPreview(key: String?): ImageBitmap? {
    if (key.isNullOrBlank()) return null
    val bitmap = LogoPreviewBits.get(key)
    LaunchedEffect(key) {
        if (bitmap == null) LogoPreviewBits.load(key)
    }
    return bitmap
}

/**
 * Preview bitmap plus "the exact asset was already looked up" for one catalog
 * WebP. [LogoBrandPanel] needs the difference between *still loading* and
 * *missing on disk* to disable a version row and label it 不可用; a plain null
 * bitmap cannot express that. Reading [LogoPreviewBits] is observable, so a
 * preview loaded by another call is picked up without a second decode.
 */
internal data class LogoPreviewState(val bitmap: ImageBitmap?, val resolved: Boolean) {
    val available: Boolean get() = bitmap != null
    /** The asset was looked up and is not packaged: the row must not be selectable. */
    val missing: Boolean get() = resolved && bitmap == null
}

@Composable
internal fun rememberLogoPreview(key: String?): LogoPreviewState {
    if (key.isNullOrBlank()) return LogoPreviewState(bitmap = null, resolved = true)
    val cached = LogoPreviewBits.get(key)
    var bitmap by remember(key) { mutableStateOf(cached) }
    var resolved by remember(key) { mutableStateOf(cached != null) }
    LaunchedEffect(key) {
        val loaded = LogoPreviewBits.load(key)
        bitmap = loaded
        resolved = true
    }
    val effective = bitmap ?: cached
    return LogoPreviewState(bitmap = effective, resolved = resolved || effective != null)
}

/** Human label for a stored render key (a brand key or one specific cut stem). */
suspend fun logoValueLabel(value: String): String? {
    if (value.isBlank()) return null
    val brands = LogoBrandCatalog.load()
    brands.firstOrNull { it.key == value }?.let { return "${it.label} · ${it.cn}" }
    brands.forEach { brand ->
        brand.versions.forEach { version ->
            if (version.cuts.any { it.assetKey == value }) return "${brand.label} · ${version.name}"
        }
    }
    return null
}

private fun groupLabel(group: String): String = when (group) {
    "camera" -> "相机"
    "phone" -> "手机"
    else -> group
}

internal fun surfaceBadge(surface: String): String = when (surface) {
    "dark" -> "仅深底"
    "both" -> "黑白双版"
    else -> "仅浅底"
}

/**
 * Era bucket of one logo version. `legacy` used to read 既有 — a catalogue word, not
 * something a user says about an old mark; it is 沿革款 now, as the fourth step of
 * 现行 → 经典 → 历史 (UI copy audit 2026-11-13, item 3). Display only: the stored `era`
 * value stays `current` / `classic` / `historical` / `legacy`.
 */
internal fun eraLabel(era: String): String = when (era) {
    "current" -> "现行"
    "classic" -> "经典"
    "historical" -> "历史"
    "legacy" -> "沿革款"
    else -> era
}

/**
 * `years` values that mean "the catalogue does not know the year" rather than a
 * year. `logos.json` uses a bare em dash on 110 versions and an empty string on the
 * rest of the undated ones, so the raw field cannot be shown: `现行 · —` reads as a
 * broken label.
 */
private val YEAR_PLACEHOLDERS: Set<String> = setOf("", "—", "–", "-", "?", "n/a", "null", "undefined")

/** `n.d. (pre-2002)` — the only `n.d.` note that carries a year. */
private val PRE_YEAR = Regex("^n\\.d\\.\\s*\\(pre-(\\d{4})\\)$", RegexOption.IGNORE_CASE)

/**
 * Display form of one catalogue `years` value, or null when there is nothing to
 * say.
 *
 * `n.d.` (no date) covers three shipped spellings: `n.d.`, `n.d. (pre-2002)` and
 * `n.d. (current site)`. Only the `pre-YYYY` note is information the user can use;
 * the other notes are review-sheet comments about where the mark was found, so the
 * line falls back to the era alone. Display only: the stored value is never
 * rewritten.
 */
internal fun yearLabel(years: String): String? {
    val raw = years.trim()
    if (raw.lowercase() in YEAR_PLACEHOLDERS) return null
    if (raw.lowercase().startsWith("n.d.")) {
        return PRE_YEAR.find(raw)?.let { "${it.groupValues[1]} 年前" }
    }
    return raw
}

/**
 * The `年代 · 年份` line under one logo version. A placeholder year collapses to the
 * era alone so the line never ends in a separator or in a review-sheet dash;
 * `n.d.` becomes Chinese instead of an English abbreviation. Callers render this
 * instead of joining [eraLabel] and `years` by hand.
 */
internal fun versionSubtitle(era: String, years: String): String {
    val eraText = eraLabel(era)
    val yearText = yearLabel(years) ?: return eraText
    return "$eraText · $yearText"
}

private val ERA_ORDER = listOf("current", "classic", "historical", "legacy")

/**
 * The library dialog. [control] is the brand control of the active card; selecting a
 * brand or version writes the render key (`brandLogoFile`) straight into the session,
 * so the preview and the export both change on the next frame.
 */
@Composable
fun BrandLogoLibraryDialog(
    control: InspectorControl,
    session: DesignSession,
    onDismiss: () -> Unit,
) {
    BrandLogoPicker(
        current = (session.value(control) as? String).orEmpty(),
        onChoose = { session.set(control, it) },
        onDismiss = onDismiss,
        allowAutomatic = true,
    )
}

@Composable
internal fun BrandLogoPicker(
    current: String = "",
    onChoose: (String) -> Unit,
    onDismiss: () -> Unit,
    allowAutomatic: Boolean = false,
) {
    val brands = remember { mutableStateOf<List<LogoBrand>>(emptyList()) }
    LaunchedEffect(Unit) { LogoBrandCatalog.load().let { brands.value = it } }
    var query by remember { mutableStateOf("") }
    var group by remember { mutableStateOf("all") }
    var openedBrand by remember { mutableStateOf<LogoBrand?>(null) }

    val filtered = remember(brands.value, query, group) {
        val q = query.trim().lowercase()
        brands.value.filter { brand ->
            (group == "all" || brand.group == group) &&
                (q.isEmpty() || listOf(brand.label, brand.cn, brand.key).any { it.lowercase().contains(q) } ||
                    brand.versions.any { it.name.lowercase().contains(q) })
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(FmSpacing.md)
                .background(FmPalette.surface, RoundedCornerShape(FmRadii.card))
                .border(1.dp, FmPalette.outline, RoundedCornerShape(FmRadii.card))
                .padding(FmSpacing.md),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = if (openedBrand == null) "品牌 Logo 库" else "选择 Logo 版本",
                        style = FmType.titleMedium,
                        color = FmPalette.onSurface,
                    )
                    Text(
                        text = openedBrand?.let { "${it.label} · ${it.cn} · ${it.versions.size} 个版本" }
                            ?: "${brands.value.size} 个品牌 · 选择字标",
                        style = FmType.labelSmall,
                        color = FmPalette.onSurfaceMuted,
                    )
                }
                Text(
                    text = "关闭",
                    style = FmType.labelMedium,
                    color = FmPalette.onSurfaceSecondary,
                    modifier = Modifier
                        .clip(RoundedCornerShape(FmRadii.pill))
                        .background(FmPalette.surfaceMuted)
                        .clickable(onClick = onDismiss)
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                )
            }
            Spacer(Modifier.height(FmSpacing.sm))

            if (openedBrand == null) {
                Toolbar(
                    query = query,
                    onQuery = { query = it },
                    group = group,
                    onGroup = { group = it },
                    onAuto = if (allowAutomatic) ({ onChoose(""); onDismiss() }) else null,
                )
                Spacer(Modifier.height(FmSpacing.sm))
                if (filtered.isEmpty()) {
                    Text("没有匹配的品牌。", style = FmType.bodyMedium, color = FmPalette.onSurfaceMuted)
                } else {
                    LazyVerticalGrid(
                        columns = GridCells.Adaptive(minSize = 168.dp),
                        modifier = Modifier.fillMaxWidth().weight(1f),
                        horizontalArrangement = Arrangement.spacedBy(FmSpacing.sm),
                        verticalArrangement = Arrangement.spacedBy(FmSpacing.sm),
                    ) {
                        items(filtered, key = { it.key }) { brand ->
                            BrandCard(
                                brand = brand,
                                active = brand.versions.any { it.primaryStem == current } || brand.key == current,
                                onClick = {
                                    // One-version brands apply directly, like the webview page.
                                    if (brand.versions.size <= 1) {
                                        brand.versions.singleOrNull()?.primaryStem?.let(onChoose)
                                        onDismiss()
                                    } else {
                                        openedBrand = brand
                                    }
                                },
                            )
                        }
                    }
                }
                Spacer(Modifier.height(FmSpacing.xs))
                Text(
                    text = "品牌归属：LUMIX → Panasonic，LUMO → OPPO。黑标只用于浅色底，白标只用于深色底。",
                    style = FmType.labelSmall,
                    color = FmPalette.onSurfaceMuted,
                )
            } else {
                Box(modifier = Modifier.fillMaxWidth().weight(1f)) {
                    VersionPage(
                        brand = openedBrand!!,
                        current = current,
                        onBack = { openedBrand = null },
                        onPick = { stem ->
                            onChoose(stem)
                            onDismiss()
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun Toolbar(
    query: String,
    onQuery: (String) -> Unit,
    group: String,
    onGroup: (String) -> Unit,
    onAuto: (() -> Unit)?,
) {
    Column {
        BasicTextField(
            value = query,
            onValueChange = onQuery,
            singleLine = true,
            textStyle = FmType.bodyMedium.copy(color = FmPalette.onSurface),
            modifier = Modifier
                .fillMaxWidth()
                .trackTextEditing()
                .heightIn(min = 40.dp)
                .clip(RoundedCornerShape(FmRadii.input))
                .background(FmPalette.surfaceMuted)
                .border(1.dp, FmPalette.outline, RoundedCornerShape(FmRadii.input))
                .padding(horizontal = FmSpacing.md, vertical = 10.dp),
            decorationBox = { inner ->
                Box {
                    if (query.isEmpty()) {
                        Text(
                            text = "搜索品牌，如 FUJIFILM / Hasselblad / 柯达…",
                            style = FmType.bodyMedium,
                            color = FmPalette.onSurfaceMuted,
                        )
                    }
                    inner()
                }
            },
        )
        Spacer(Modifier.height(FmSpacing.xs))
        Row(horizontalArrangement = Arrangement.spacedBy(FmSpacing.xs), verticalAlignment = Alignment.CenterVertically) {
            listOf("all" to "全部", "camera" to "相机", "phone" to "手机").forEach { (value, label) ->
                val on = group == value
                Text(
                    text = label,
                    style = FmType.labelMedium,
                    color = if (on) FmPalette.onPrimary else FmPalette.onSurfaceSecondary,
                    modifier = Modifier
                        .clip(RoundedCornerShape(FmRadii.pill))
                        .background(if (on) FmPalette.primary else FmPalette.surfaceMuted)
                        .clickable { onGroup(value) }
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                )
            }
            Spacer(Modifier.weight(1f))
            if (onAuto != null) Text(
                text = "自动匹配",
                style = FmType.labelMedium,
                color = FmPalette.primaryStrong,
                modifier = Modifier
                    .clip(RoundedCornerShape(FmRadii.pill))
                    .background(FmPalette.primarySoft)
                    .clickable(onClick = onAuto)
                    .padding(horizontal = 12.dp, vertical = 6.dp),
            )
        }
    }
}

// A black wordmark still needs a light swatch when the system theme is dark.
private fun logoSwatch(cut: LogoCut?): Color =
    if (cut?.ink == "light" || cut?.assetKey?.endsWith("_white") == true) Color(0xFF34383C)
    else Color(0xFFF0F2EF)

@Composable
private fun BrandCard(brand: LogoBrand, active: Boolean, onClick: () -> Unit) {
    val bitmap = rememberPreview(brand.preview)
    val cut = (brand.versions.find { it.id == brand.canonicalVersion } ?: brand.versions.firstOrNull())?.cuts?.firstOrNull()
    val singleAssetKey = brand.versions.singleOrNull()?.primaryStem
    var available by remember(singleAssetKey) { mutableStateOf(brand.versions.size > 1) }
    LaunchedEffect(singleAssetKey, brand.versions.size) {
        available = if (brand.versions.size > 1) true
        else singleAssetKey?.let { key -> LogoPreviewBits.load(brand.versions.single().preview.orEmpty()) != null } == true
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .fmElevated(FmElevation.card, RoundedCornerShape(FmRadii.card))
            .clip(RoundedCornerShape(FmRadii.card))
            .background(if (active) FmPalette.primarySoft else FmPalette.surface)
            .border(
                1.dp,
                if (active) FmPalette.primary else FmPalette.outline,
                RoundedCornerShape(FmRadii.card),
            )
            .clickable(enabled = available, onClick = onClick)
            .padding(FmSpacing.sm),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(56.dp)
                .clip(RoundedCornerShape(FmRadii.input))
                .background(logoSwatch(cut)),
            contentAlignment = Alignment.Center,
        ) {
            if (bitmap != null) {
                Image(
                    bitmap = bitmap,
                    contentDescription = brand.label,
                    modifier = Modifier.fillMaxWidth(0.7f).height(32.dp),
                )
            } else {
                Text("…", style = FmType.labelSmall, color = FmPalette.onSurfaceMuted)
            }
        }
        Spacer(Modifier.height(FmSpacing.xs))
        Text(
            text = brand.label,
            style = FmType.bodyMedium,
            color = FmPalette.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = buildString {
                append(brand.cn)
                if (brand.versions.isNotEmpty()) append(" · ${brand.versions.size} 个版本")
                if (brand.merged.isNotEmpty()) append(" · 含 ${brand.merged.joinToString(" / ")}")
            },
            style = FmType.labelSmall,
            color = FmPalette.onSurfaceMuted,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun VersionPage(
    brand: LogoBrand,
    current: String,
    onBack: () -> Unit,
    onPick: (String) -> Unit,
) {
    val grouped = remember(brand) {
        ERA_ORDER.mapNotNull { era ->
            val list = brand.versions.filter { it.era == era }
            if (list.isEmpty()) null else era to list
        }
    }
    Column(modifier = Modifier.fillMaxSize()) {
        Text(
            text = "← 返回品牌",
            style = FmType.labelMedium,
            color = FmPalette.onSurfaceSecondary,
            modifier = Modifier
                .clip(RoundedCornerShape(FmRadii.pill))
                .background(FmPalette.surfaceMuted)
                .clickable(onClick = onBack)
                .padding(horizontal = 12.dp, vertical = 6.dp),
        )
        Spacer(Modifier.height(FmSpacing.sm))
        LazyColumn(verticalArrangement = Arrangement.spacedBy(FmSpacing.xs)) {
            grouped.forEach { (era, versions) ->
                item(key = "era:$era") {
                    Text(
                        text = "${eraLabel(era)} · ${versions.size}",
                        style = FmType.labelMedium,
                        color = FmPalette.onSurfaceSecondary,
                        modifier = Modifier.padding(top = FmSpacing.sm, bottom = FmSpacing.xxs),
                    )
                }
                items(versions, key = { it.id }) { version ->
                    VersionRow(
                        version = version,
                        selected = version.primaryStem == current,
                        onPick = onPick,
                    )
                }
            }
        }
    }
}

@Composable
private fun VersionRow(version: LogoVersion, selected: Boolean, onPick: (String) -> Unit) {
    // Preview and render both use the exact catalog cut selected by the user.
    val bitmap = rememberPreview(version.preview)
    val exactKey = version.primaryStem
    var available by remember(version.preview, exactKey) { mutableStateOf(false) }
    LaunchedEffect(version.preview, exactKey) {
        available = exactKey != null && version.preview?.let { LogoPreviewBits.load(it) != null } == true
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .fmElevated(FmElevation.card, RoundedCornerShape(FmRadii.card))
            .clip(RoundedCornerShape(FmRadii.card))
            .background(if (selected) FmPalette.primarySoft else FmPalette.surface)
            .border(
                1.dp,
                if (selected) FmPalette.primary else FmPalette.outline,
                RoundedCornerShape(FmRadii.card),
            )
            .clickable(enabled = available) { exactKey?.let(onPick) }
            .padding(FmSpacing.sm),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(width = 96.dp, height = 44.dp)
                    .clip(RoundedCornerShape(FmRadii.input))
                    .background(logoSwatch(version.cuts.firstOrNull())),
                contentAlignment = Alignment.Center,
            ) {
                if (bitmap != null) {
                    Image(
                        bitmap = bitmap,
                        contentDescription = version.name,
                        modifier = Modifier.fillMaxWidth(0.75f).height(26.dp),
                    )
                }
            }
            Spacer(Modifier.width(FmSpacing.sm))
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = if (selected) "已选" else surfaceBadge(version.surface),
                        style = FmType.labelSmall,
                        color = if (selected) FmPalette.primaryStrong else FmPalette.onSurfaceMuted,
                    )
                    if (!available) {
                        Spacer(Modifier.width(FmSpacing.xs))
                        Text("未收录", style = FmType.labelSmall, color = FmPalette.error)
                    }
                }
                Text(
                    text = version.name,
                    style = FmType.bodyMedium,
                    color = FmPalette.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = versionSubtitle(version.era, version.years),
                    style = FmType.labelSmall,
                    color = FmPalette.onSurfaceMuted,
                )
            }
        }
    }
}

/** Options for a plain dropdown fallback (kept for cards without a brand picker). */
internal fun logoOptions(brands: List<LogoBrand>): List<ControlOption> =
    listOf(ControlOption("auto", "自动匹配")) + brands.map { ControlOption(it.key, it.label) }
