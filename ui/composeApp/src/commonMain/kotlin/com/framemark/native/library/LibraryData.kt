package com.framemark.native.library

import com.framemark.native.catalog.model.DeclaredText
import com.framemark.native.catalog.model.LibraryCard
import com.framemark.native.util.json.Json
import com.framemark.native.util.json.jsonBool
import com.framemark.native.util.json.jsonInt
import com.framemark.native.util.json.jsonList
import com.framemark.native.util.json.jsonMap
import com.framemark.native.util.json.jsonString

import com.framemark.native.resources.Res
import org.jetbrains.compose.resources.ExperimentalResourceApi

/** The no-border action opens the editor directly. It does not need a captured
 * template, a preview resource or an entry in the border categories. */
internal val CanvasMode = LibraryCard(
    id = com.framemark.native.product.CANVAS_ID,
    name = "自由画布",
    category = "canvas",
    categoryName = "照片与水印",
    brand = null, vendor = null, family = null, fidelity = null, badge = null,
    en = null, systemStyle = null, previewSourcePath = "", previewFile = "",
)

data class LibraryCategory(
    val key: String,
    val name: String,
    val count: Int,
)

data class LibrarySnapshot(
    val cards: List<LibraryCard>,
    val categories: List<LibraryCategory>,
    /** Number of cards that have a mapped preview row. */
    val mappedPreviews: Int,
    /** Cards whose preview row is missing/empty — reported, never silently blank. */
    val unmappedPreviewIds: List<String>,
    val generatedAt: String,
) {
    /** Used only to resolve a saved design, preset, batch item or undo target. */
    internal val projectCards = cards + CanvasMode
}

data class LibraryLoadResult(
    val snapshot: LibrarySnapshot,
    /**
     * `null` when the bundle loaded; otherwise the sentence the error screen shows.
     * The exception text is not copy — it lives in [diagnostic] (audit item 5).
     */
    val error: String? = null,
    /** Raw exception text for support, never rendered. */
    val diagnostic: String? = null,
)

sealed interface LibraryLoadState {
    data object Loading : LibraryLoadState
    data class Ready(val snapshot: LibrarySnapshot) : LibraryLoadState
    data class Failed(val message: String) : LibraryLoadState
}

/**
 * Loads the E1a JSON exactly as shipped. The two files are copies of
 * `framemark/engine/data/{taxonomy,previews}.json` under
 * `composeResources/files/data/` (sha256 recorded in `_research/native/u2/`).
 */
object LibraryDataSource {
    const val TAXONOMY_RESOURCE = "files/data/taxonomy.json"
    const val PREVIEWS_RESOURCE = "files/data/previews.json"

    @OptIn(ExperimentalResourceApi::class)
    suspend fun load(): LibraryLoadResult {
        return try {
            val taxonomyText = Res.readBytes(TAXONOMY_RESOURCE).decodeToString()
            val previewsText = Res.readBytes(PREVIEWS_RESOURCE).decodeToString()
            LibraryLoadResult(parse(taxonomyText, previewsText))
        } catch (t: Throwable) {
            LibraryLoadResult(
                snapshot = emptySnapshot(),
                error = "边框库数据读取失败，请重试。",
                diagnostic = t.message ?: t::class.simpleName ?: "unknown error",
            )
        }
    }

    fun parse(taxonomyText: String, previewsText: String): LibrarySnapshot {
        val taxonomy = Json.parse(taxonomyText).jsonMap()
        val previewsDoc = Json.parse(previewsText).jsonMap()

        val previewRows = previewsDoc["rows"].jsonList()
            .map { it.jsonMap() }
            .associateBy { it.jsonString("cardId").orEmpty() }

        val cards = taxonomy["cards"].jsonList().mapNotNull { raw ->
            val c = raw.jsonMap()
            val id = c.jsonString("id") ?: return@mapNotNull null
            val row = previewRows[id]
            val sourcePath = row?.jsonString("path").orEmpty()
            val file = sourcePath.substringAfterLast('/').takeIf {
                it.isNotBlank() && it.endsWith(".webp", ignoreCase = true)
            }.orEmpty()
            LibraryCard(
                id = id,
                name = c.jsonString("name") ?: id,
                category = c.jsonString("category") ?: "",
                categoryName = c.jsonString("categoryName") ?: "",
                brand = c.jsonString("brand"),
                vendor = c.jsonString("vendor"),
                family = c.jsonString("family"),
                fidelity = c.jsonString("fidelity"),
                badge = c.jsonString("badge"),
                en = c.jsonString("en"),
                systemStyle = c.jsonString("systemStyle"),
                templateCategory = c.jsonString("templateCategory"),
                styleFamily = c.jsonString("styleFamily"),
                styleFamilyLabel = c.jsonString("styleFamilyLabel"),
                familyNameProvenance = c.jsonString("familyNameProvenance"),
                styleFamilyLabelSource = c.jsonString("styleFamilyLabelSource"),
                previewSourcePath = sourcePath,
                previewFile = file,
                declaredText = c.jsonMap("declaredText").let { dt ->
                    DeclaredText(
                        make = dt.jsonBool("showMake") == true,
                        model = dt.jsonBool("showModel") == true,
                        exif = dt.jsonBool("showExif") == true,
                        date = dt.jsonBool("showDate") == true,
                    )
                },
            )
        }

        val declaredCategories = taxonomy["categories"].jsonList().map { raw ->
            val c = raw.jsonMap()
            LibraryCategory(
                key = c.jsonString("key").orEmpty(),
                name = c.jsonString("name").orEmpty(),
                count = c.jsonInt("actualCount") ?: 0,
            )
        }.filter { it.key.isNotBlank() }

        // Counts are recomputed from the loaded cards so a drift is visible instead
        // of silently trusting a stale header.
        val categories = declaredCategories.map { cat ->
            cat.copy(count = cards.count { it.category == cat.key })
        }

        return LibrarySnapshot(
            cards = cards,
            categories = categories,
            mappedPreviews = cards.count { it.previewFile.isNotBlank() },
            unmappedPreviewIds = cards.filter { it.previewFile.isBlank() }.map { it.id },
            generatedAt = taxonomy["generatedAt"] as? String ?: "",
        )
    }

    private fun emptySnapshot() = LibrarySnapshot(
        cards = emptyList(),
        categories = emptyList(),
        mappedPreviews = 0,
        unmappedPreviewIds = emptyList(),
        generatedAt = "",
    )
}
