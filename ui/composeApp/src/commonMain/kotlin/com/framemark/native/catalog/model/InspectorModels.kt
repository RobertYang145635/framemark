package com.framemark.native.catalog.model

/** Card control definitions shared by design sessions, engine adaptation and inspectors. */
enum class InspectorSection(val title: String) {
    Border("边框"),
    Logo("Logo"),
    Text("文字"),
    Layout("布局"),
    Theme("主题"),
}

enum class ControlType { Switch, Slider, Select, Text, Color, Brand }

sealed interface ControlValue {
    data class Flag(val value: Boolean) : ControlValue
    data class Num(val value: Float) : ControlValue
    data class Str(val value: String) : ControlValue
}

data class ControlOption(val value: String, val display: String)

data class InspectorControl(
    /** Stable per-card key for local state; never displayed. */
    val key: String,
    val controlId: String,
    /** Design field this control writes (`params.*`, `text.*`, `theme`); engine binding only. */
    val param: String = "",
    /** Human display label; empty only for a control that is not rendered. */
    val label: String,
    val kind: String,
    val section: InspectorSection,
    val type: ControlType,
    val initial: ControlValue,
    val min: Float?,
    val max: Float?,
    val step: Float?,
    val options: List<ControlOption>,
    val multiline: Boolean,
    /** Exact declared default from the E1a source; null when the source has none. */
    val declaredDefault: String?,
    /** Audited current value (capabilities) or the row default (stock). */
    val currentText: String?,
    val autoMatch: Boolean?,
    /**
     * **Display** suffix (WP-C §4.1): `%`, `×`, `个`, `% 长边` or null. The raw
     * engine token is never stored here — see [FmUnits].
     */
    val unit: String?,
    /** Multiplier between the stored value and the displayed number (alpha ×100). */
    val unitScale: Float = 1f,
    val hidden: Boolean,
    /**
     * Extra design fields that carry the same value. A `slotOff` switch hides a
     * **node set**, so one control writes one key per node; the engine contract
     * forbids hiding a whole container by path prefix.
     */
    val companions: List<String> = emptyList(),
    /** Non-null means the control is shown but cannot take effect yet (engine gap). */
    val disabledReason: String? = null,
)

data class InspectorSectionModel(
    val section: InspectorSection,
    val controls: List<InspectorControl>,
)

data class InspectorCardModel(
    val cardId: String,
    val cardName: String,
    val audited: Boolean,
    /** WP-C §4.3: an IR-rendered card has no Logo tab (showcase `tabsFor`). */
    val isIr: Boolean = false,
    val effectiveCount: Int?,
    val gatedCount: Int?,
    val declaredCount: Int?,
    val effectiveIds: List<String>,
    val gatedIds: List<String>,
    val visibleIds: List<String>,
    val hiddenIds: List<String>,
    val controls: List<InspectorControl>,
    val sections: List<InspectorSectionModel>,
) {
    val visibleCount: Int get() = visibleIds.size

    /** True when this card has no renderable control; the editor shows a short empty state. */
    val empty: Boolean get() = visibleIds.isEmpty()
}
