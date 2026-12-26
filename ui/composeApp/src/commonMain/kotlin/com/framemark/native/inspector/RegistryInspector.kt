package com.framemark.native.inspector

import com.framemark.native.catalog.model.ControlOption
import com.framemark.native.catalog.model.ControlType
import com.framemark.native.catalog.model.ControlValue
import com.framemark.native.catalog.model.InspectorCardModel
import com.framemark.native.catalog.model.InspectorControl
import com.framemark.native.catalog.model.InspectorSection
import com.framemark.native.catalog.model.InspectorSectionModel
import com.framemark.native.catalog.model.IrSlotBinding
import com.framemark.native.catalog.model.IrSlotEntry
import com.framemark.native.product.CardControlModel
import com.framemark.native.product.ControlBackend
import com.framemark.native.product.ControlSpec

/**
 * Builds the editor's card model out of `product.ControlRegistry` plus the IR slot
 * binding, so membership, label, type, range and options all come from the audited
 * registry and the design key is the one the engine really reads.
 */
object RegistryInspectorFactory {

    const val DISABLED_REASON = "当前版本暂不支持"

    /** What the factory decided per control, for the static "no dead control" gate. */
    data class Decision(
        val cardId: String,
        val controlId: String,
        val shown: Boolean,
        val disabled: Boolean,
        val consumer: String,
        val companions: List<String>,
        val reason: String,
    )

    data class Built(val model: InspectorCardModel, val decisions: List<Decision>)

    fun build(
        cardId: String,
        cardName: String,
        category: String,
        categoryName: String,
        spec: CardControlModel,
        binding: IrSlotBinding,
    ): Built {
        val decisions = ArrayList<Decision>(spec.controls.size)
        val controls = ArrayList<InspectorControl>(spec.controls.size)
        for (control in spec.controls) {
            val entry = if (spec.backend == ControlBackend.Ir) binding.entry(spec.styleId, control.controlId) else null
            val verdict = decide(spec.backend, control, entry)
            decisions += Decision(
                cardId = cardId,
                controlId = control.controlId,
                shown = verdict.shown,
                disabled = verdict.disabled,
                consumer = verdict.consumer,
                companions = verdict.companions,
                reason = verdict.reason,
            )
            if (!verdict.shown) continue
            controls += toControl(cardId, control, verdict)
        }
        val sections = InspectorSection.entries.mapNotNull { section ->
            val rows = controls.filter { it.section == section }
            if (rows.isEmpty()) null else InspectorSectionModel(section, rows)
        }
        val visibleIds = controls.map { it.controlId }
        val hiddenIds = spec.controls.map { it.controlId }.filterNot { it in visibleIds }
        val model = InspectorCardModel(
            cardId = cardId,
            cardName = cardName,
            audited = spec.audited,
            isIr = spec.backend == ControlBackend.Ir,
            effectiveCount = spec.effectiveCount,
            gatedCount = spec.gatedCount,
            declaredCount = spec.controls.size,
            effectiveIds = visibleIds,
            gatedIds = spec.controls.filter { it.gated }.map { it.controlId },
            visibleIds = visibleIds,
            hiddenIds = hiddenIds,
            controls = controls,
            sections = sections,
        )
        return Built(model, decisions)
    }

    private data class Verdict(
        val shown: Boolean,
        val disabled: Boolean,
        val consumer: String,
        val companions: List<String>,
        val reason: String,
    )

    /**
     * The dead-control policy, in one place:
     * gated → never shown; `unsupported` → not shown; `needs-ir-regen` → shown but
     * disabled with a reason; an IR control with no binding → shown but disabled
     * (we refuse to guess a node path).
     */
    private fun decide(backend: ControlBackend, control: ControlSpec, entry: IrSlotEntry?): Verdict {
        if (control.gated) return Verdict(false, false, control.consumer, emptyList(), "gated")
        if (!control.visible) {
            return Verdict(false, false, control.consumer, emptyList(), control.hiddenReason ?: "hidden")
        }
        if (entry == null) {
            // Hand cards carry the audited param already; IR cards must be bound.
            if (backend == ControlBackend.Hand) {
                return Verdict(true, false, control.consumer, emptyList(), "hand-audited")
            }
            return Verdict(
                shown = true,
                disabled = true,
                consumer = control.consumer,
                companions = emptyList(),
                reason = "no-ir-binding",
            )
        }
        return when (entry.classification) {
            "unsupported" -> Verdict(false, false, entry.primaryConsumer ?: control.consumer, emptyList(), "unsupported")
            "needs-ir-regen" -> Verdict(
                shown = true,
                disabled = true,
                consumer = entry.primaryConsumer ?: control.consumer,
                companions = entry.companionConsumers,
                reason = "needs-ir-regen",
            )
            else -> Verdict(
                shown = true,
                disabled = false,
                consumer = entry.primaryConsumer ?: control.consumer,
                companions = entry.companionConsumers,
                reason = "bound:${entry.confidence.ifBlank { "n/a" }}",
            )
        }
    }

    private fun toControl(cardId: String, control: ControlSpec, verdict: Verdict): InspectorControl {
        val type = when (control.type) {
            com.framemark.native.product.ControlType.Toggle -> ControlType.Switch
            com.framemark.native.product.ControlType.Slider,
            com.framemark.native.product.ControlType.Number,
            com.framemark.native.product.ControlType.Stepper,
            -> ControlType.Slider
            com.framemark.native.product.ControlType.Segmented,
            com.framemark.native.product.ControlType.Select,
            -> if (control.consumer == "logo" || control.sourceKind == "brandPicker") ControlType.Brand else ControlType.Select
            com.framemark.native.product.ControlType.Color -> ControlType.Color
            com.framemark.native.product.ControlType.Text -> ControlType.Text
            null -> ControlType.Text
        }
        val section = InspectorModelFactory.inspectorSectionFor(
            kind = control.sourceKind,
            param = verdict.consumer,
            scope = control.scope,
            group = control.group,
            label = control.label,
        )
        val initial = when (val default = control.defaultValue ?: control.currentValue) {
            is Boolean -> ControlValue.Flag(default)
            is Number -> ControlValue.Num(default.toFloat())
            null -> when (type) {
                ControlType.Switch -> ControlValue.Flag(false)
                ControlType.Slider -> ControlValue.Num(control.min?.toFloat() ?: 0f)
                else -> ControlValue.Str("")
            }
            else -> ControlValue.Str(default.toString())
        }
        val declared = control.defaultValue?.toString()
        val maxValue = control.max?.toFloat()
        return InspectorControl(
            key = "$cardId::${control.controlId}",
            controlId = control.controlId,
            param = verdict.consumer,
            label = control.label,
            kind = control.sourceKind,
            section = section,
            type = type,
            initial = initial,
            min = control.min?.toFloat(),
            max = maxValue,
            step = control.step?.toFloat(),
            options = control.options.map { ControlOption(it.value, it.label) },
            multiline = false,
            declaredDefault = declared,
            currentText = control.currentValue?.toString() ?: declared,
            autoMatch = null,
            // P0: never pass the raw engine unit through — map it to display copy.
            unit = FmUnits.suffixFor(control.unit, maxValue, verdict.consumer),
            unitScale = FmUnits.scaleFor(control.unit, maxValue, verdict.consumer),
            hidden = false,
            companions = verdict.companions,
            disabledReason = if (verdict.disabled) DISABLED_REASON else null,
        )
    }
}
