package com.framemark.native.product

/** Stable document key, independent of the border catalogue. */
const val CANVAS_ID = "free-canvas"

/**
 * 自由画布的一层。几何全部归一化在**参照框**里：
 *  - `photo`：照片绘制框（已经扣掉边框），开/关边框时图层会跟着照片走；
 *  - `canvas`：整张画布，适合压在边框上的装饰。
 *
 * `x`/`y` 是左上角，`w`/`h` 是宽高。文字层的 `h` 同时是行高和字号，所以一个
 * 拖拽手柄就能同时改大小。
 */
data class CanvasLayer(
    val id: String,
    /** `image`（品牌字标与用户图片都走这一种）或 `text`。 */
    val kind: String,
    val reference: String = "photo",
    val x: Float,
    val y: Float,
    val w: Float,
    val h: Float,
    val rotation: Float = 0f,
    val opacity: Float = 1f,
    val z: Int = 0,
    val dataUrl: String? = null,
    val text: String? = null,
    val color: String? = null,
    val align: String? = null,
    val font: String? = null,
    val weight: Int? = null,
) {
    val isText: Boolean get() = kind == "text"
}

/** 图层数组与产品文档之间的编解码（项目文件与引擎 design JSON 共用一份写法）。 */
object CanvasLayers {
    fun encodeJson(layers: List<CanvasLayer>): String = encodeJson(layers, null)

    internal fun encodeJson(layers: List<CanvasLayer>, assets: DocumentAssets?): String = buildString {
        append('[')
        layers.forEachIndexed { index, layer ->
            if (index > 0) append(',')
            append('{')
            append("\"id\":").append(ProductJson.quote(layer.id))
            append(",\"kind\":").append(ProductJson.quote(layer.kind))
            append(",\"reference\":").append(ProductJson.quote(layer.reference))
            append(",\"x\":").append(ProductJson.number(layer.x))
            append(",\"y\":").append(ProductJson.number(layer.y))
            append(",\"w\":").append(ProductJson.number(layer.w))
            append(",\"h\":").append(ProductJson.number(layer.h))
            if (layer.rotation != 0f) append(",\"rotation\":").append(ProductJson.number(layer.rotation))
            if (layer.opacity != 1f) append(",\"opacity\":").append(ProductJson.number(layer.opacity))
            append(",\"z\":").append(layer.z)
            layer.dataUrl?.let { url ->
                if (assets == null) append(",\"dataUrl\":").append(ProductJson.quote(url))
                else append(",\"dataRef\":").append(ProductJson.quote(assets.canvasId(url)))
            }
            layer.text?.let { append(",\"text\":").append(ProductJson.quote(it)) }
            layer.color?.let { append(",\"color\":").append(ProductJson.quote(it)) }
            layer.align?.let { append(",\"align\":").append(ProductJson.quote(it)) }
            layer.font?.let { append(",\"font\":").append(ProductJson.quote(it)) }
            layer.weight?.let { append(",\"weight\":").append(it) }
            append('}')
        }
        append(']')
    }

    fun decode(raw: Any?, where: String): List<CanvasLayer> = decode(raw, where, null)

    internal fun decode(raw: Any?, where: String, assets: DecodedAssets?): List<CanvasLayer> {
        if (raw == null) return emptyList()
        val list = raw as? List<*> ?: throw ProductDecodeException("$where 不是数组")
        return list.mapIndexed { index, item ->
            val map = item as? Map<*, *> ?: throw ProductDecodeException("$where[$index] 不是对象")
            fun str(key: String): String? = (map[key] as? String)?.takeIf { it.isNotBlank() }
            fun num(key: String, fallback: Float): Float =
                (map[key] as? Number)?.toFloat()?.takeIf { it.isFinite() } ?: fallback
            CanvasLayer(
                id = str("id") ?: "layer-$index",
                kind = str("kind") ?: "image",
                reference = str("reference") ?: "photo",
                x = num("x", 0.4f),
                y = num("y", 0.4f),
                w = num("w", 0.2f),
                h = num("h", 0.2f),
                rotation = num("rotation", 0f),
                opacity = num("opacity", 1f),
                z = num("z", 0f).toInt(),
                dataUrl = when {
                    "dataRef" in map -> {
                        if (assets == null || "dataUrl" in map) throw ProductDecodeException("$where 画布素材引用无效")
                        assets.canvasUrl(str("dataRef") ?: throw ProductDecodeException("$where 缺少画布素材编号"))
                    }
                    else -> str("dataUrl")
                },
                text = str("text"),
                color = str("color"),
                align = str("align"),
                font = str("font"),
                weight = (map["weight"] as? Number)?.toInt(),
            )
        }
    }
}
