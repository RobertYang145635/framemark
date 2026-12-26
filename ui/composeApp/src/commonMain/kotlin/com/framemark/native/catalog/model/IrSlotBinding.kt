package com.framemark.native.catalog.model

import com.framemark.native.util.json.Json
import com.framemark.native.util.json.jsonList
import com.framemark.native.util.json.jsonMap
import com.framemark.native.util.json.jsonString
import com.framemark.native.util.json.jsonInt

/**
 * P3c's IR slot binding: which **bundle IR node path** a stock-card control drives.
 *
 * The vendor document names nodes `b0/bottom0/…`; the bundle the engine renders
 * names them `b0/g0/…`. The two are not isomorphic, and the engine only ever reads
 * the bundle spelling — so this table is the one place that re-keys a UI control
 * onto an engine key. Nothing downstream may invent a path.
 */
data class IrSlotEntry(
    val styleId: String,
    val controlId: String,
    val param: String,
    val nodes: List<String>,
    val classification: String,
    val confidence: String,
    val reason: String,
    val kind: String,
    val slotType: String?,
    val maxLength: Int?,
    val multiline: Boolean,
) {
    /** Engine key for the primary node, e.g. `params.slotText:b0/g0/g0`. */
    val primaryConsumer: String? get() = nodes.firstOrNull()?.let { consumerFor(it) }

    /** Remaining nodes of a shared target: the same value must land on each. */
    val companionConsumers: List<String> get() = nodes.drop(1).map { consumerFor(it) }

    private fun consumerFor(node: String): String = when (param) {
        "slotText" -> "params.slotText:$node"
        "slotOff" -> "params.slotOff:$node"
        "slotAlpha" -> "params.slotAlpha:$node"
        "slotGravity" -> "params.slotGravity:$node"
        "stockAnchor" -> "params.stockAnchor"
        "stockOffsetXPct" -> "params.stockOffsetXPct"
        "stockOffsetYPct" -> "params.stockOffsetYPct"
        "stockOffset" -> "params.stockOffsetXPct"
        "theme" -> "theme"
        "brandLogoFile" -> "params.brandLogoFile"
        else -> ""
    }
}

class IrSlotBinding private constructor(
    private val entries: Map<String, IrSlotEntry>,
    val stats: Stats,
) {
    data class Stats(
        val styles: Int,
        val entries: Int,
        val expressible: Int,
        val unsupported: Int,
        val needsRegen: Int,
    )

    fun entry(styleId: String?, controlId: String): IrSlotEntry? =
        styleId?.let { entries["$it::$controlId"] }

    operator fun contains(styleId: String?): Boolean =
        styleId != null && entries.keys.any { it.startsWith("$styleId::") }

    companion object {
        val EMPTY = IrSlotBinding(emptyMap(), Stats(0, 0, 0, 0, 0))

        fun load(json: String): IrSlotBinding {
            val root = Json.parse(json).jsonMap()
            val styles = root["styles"].jsonMap()
            val out = HashMap<String, IrSlotEntry>()
            var expressible = 0
            var unsupported = 0
            var needsRegen = 0
            for ((styleId, rawStyle) in styles) {
                val style = rawStyle.jsonMap()
                for (rawEntry in style["controls"].jsonList()) {
                    val map = rawEntry.jsonMap()
                    val controlId = map.jsonString("controlId") ?: continue
                    val nodes = map["nodes"].jsonList().mapNotNull { it as? String }
                    val classification = map.jsonString("classification") ?: "unknown"
                    when (classification) {
                        "expressible" -> expressible++
                        "unsupported" -> unsupported++
                        "needs-ir-regen" -> needsRegen++
                    }
                    val domain = map["domain"].jsonMap()
                    out["$styleId::$controlId"] = IrSlotEntry(
                        styleId = styleId,
                        controlId = controlId,
                        param = map.jsonString("param") ?: "",
                        nodes = nodes,
                        classification = classification,
                        confidence = map.jsonString("confidence") ?: "",
                        reason = map.jsonString("reason") ?: "",
                        kind = map.jsonString("kind") ?: "",
                        slotType = map.jsonString("slotType"),
                        maxLength = domain.jsonInt("maxLength"),
                        multiline = domain["multiline"] as? Boolean ?: false,
                    )
                }
            }
            return IrSlotBinding(out, Stats(styles.size, out.size, expressible, unsupported, needsRegen))
        }
    }
}
