package com.framemark.native.catalog.model

/**
 * One border card from the frozen E1a bundle (`engine/data/taxonomy.json` +
 * `previews.json`). All source fields are kept verbatim: nothing is derived,
 * normalised or guessed. `brand` is the vendor chip used for grouping (D-010),
 * `vendor`/`family`/`fidelity`/`badge`/`systemStyle` keep their original values.
 */
/** 演示稿声明的四行文字开关（taxonomy `declaredText`）：决定缺值占位该显示哪种示例。 */
data class DeclaredText(
    val make: Boolean = false,
    val model: Boolean = false,
    val exif: Boolean = false,
    val date: Boolean = false,
) {
    val any: Boolean get() = make || model || exif || date
}

data class LibraryCard(
    val id: String,
    val name: String,
    val category: String,
    val categoryName: String,
    val brand: String?,
    val vendor: String?,
    val family: String?,
    val fidelity: String?,
    val badge: String?,
    val en: String?,
    val systemStyle: String?,
    /**
     * taxonomy `templateCategory`：非厂商卡的子类（如“文字边框 → 厂商水印”）。现有分组不读这个字段，
     * 新边框库用它做非厂商类别的子类分组（报告 §6“其他类别是各自的子类”、§7 搜索示例“文字 · 厂商水印”）。
     * 有默认值，两处现有构造点不受影响。
     */
    val templateCategory: String? = null,
    /**
     * D-035 三级族（落盘后由 `engine/data/taxonomy.json` 提供）：`styleFamily` 是带命名空间的族键
     * （`"<厂商> / <固件中文族>"`），`styleFamilyLabel` 是固件中文族名，`familyNameProvenance` 是来路等级
     * （verified-in-file / name-exists-in-package / key-token-derived / unverified / no-family-by-design）。
     * UI 只读这些字段本身，不写死族数或族名。
     */
    val styleFamily: String? = null,
    val styleFamilyLabel: String? = null,
    val familyNameProvenance: String? = null,
    /** 来路的人话标注（仅无族档用于卡片组说明）。 */
    val styleFamilyLabelSource: String? = null,
    /** Original E1a repo-relative image path (`previews.rows[].path`). */
    val previewSourcePath: String,
    /** File name inside `composeResources/files/previews/`; empty when unmapped. */
    val previewFile: String,
    /** 这套边框声明了哪几行文字（taxonomy `declaredText`）；缺值占位按它挑示例。 */
    val declaredText: DeclaredText = DeclaredText(),
)
