package com.framemark.native.catalog.logo

import com.framemark.native.util.json.Json
import com.framemark.native.util.json.jsonList
import com.framemark.native.util.json.jsonMap
import com.framemark.native.util.json.jsonString
import com.framemark.native.resources.Res
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal const val LOGO_PREVIEW_DIR = "files/logov/"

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
    /**
     * 自动匹配画的字标：先用品牌自己的 app-logo（`<key>_black`，引擎
     * `brand.rs` 走的就是这本 `logos/` 目录），没有就退回
     * `LogoBrand.stemFor(null)`（canonical version 的第一枚 cut）。
     */
    fun autoCutKey(): String? {
        val stems = listOf("${key}_black", "${key}_white")
        for (stem in stems) {
            for (version in versions) {
                version.cuts.firstOrNull { it.assetKey == stem }?.let { return it.assetKey }
            }
        }
        return stemFor(null)
    }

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
        return brand.autoCutKey()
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
