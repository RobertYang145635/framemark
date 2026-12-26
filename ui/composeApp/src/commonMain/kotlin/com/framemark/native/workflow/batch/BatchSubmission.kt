package com.framemark.native.workflow.batch

import com.framemark.native.product.Project

/**
 * An already-existing photo the 「按照片批量」 entry cannot export because it has no
 * border of its own (M01 rule 1). Its real list position is kept so a pre-flight can
 * name it without renumbering anything (M01 rule 3).
 */
data class UndesignedPhoto(val photoId: String, val displayName: String, val nameIndex: Int)

/**
 * The result of a pre-flight check before a batch-by-photo submit is enqueued
 * (M01 rules 1-3). Both the phone (`PhoneShell`) and the desktop (`DesktopProjectController`)
 * reach the same rule here, so the backend — not silent UI filtering — states which
 * photos have their own binding and which are 未应用边框.
 */
data class BatchPreflight(
    val designedPhotoIds: List<String>,
    val undesigned: List<UndesignedPhoto>,
) {
    val designedCount: Int get() = designedPhotoIds.size
    val undesignedCount: Int get() = undesigned.size

    /** Some but not all photos lack a border: needs an explicit 「仅导出已设计的 X 张」 choice. */
    val hasUndesigned: Boolean get() = undesigned.isNotEmpty()

    /** Nothing is exportable: create zero tasks and prompt to apply a border first. */
    val allUndesigned: Boolean get() = designedPhotoIds.isEmpty() && undesigned.isNotEmpty()

    /** The un-borded file names with their original list positions, for the prompt. */
    val undesignedSummary: String
        get() = undesigned.joinToString("、") { "「${it.displayName}」(第${it.nameIndex}张)" }
}

/** Why a pending 「仅导出已设计的 X 张」 confirmation may no longer be honoured. */
enum class BatchConfirmGate { Submit, SelectionChanged, DesignChanged }

/**
 * Re-validates a pending pre-flight confirmation against the state at click time. The
 * desktop sheet holds the confirmation in composable state, so clearing or changing the
 * selection — or an asynchronous project change landing behind it — can leave the panel
 * pointing at a set the user no longer chose. Callers must pass the click through here
 * instead of enqueueing the originally computed ids.
 */
fun batchConfirmGate(
    pendingIds: List<String>,
    currentSelection: Set<String>,
    pending: BatchPreflight,
    current: BatchPreflight,
): BatchConfirmGate = when {
    pendingIds.size != currentSelection.size || pendingIds.toSet() != currentSelection ->
        BatchConfirmGate.SelectionChanged
    current.designedPhotoIds != pending.designedPhotoIds || current.undesigned != pending.undesigned ->
        BatchConfirmGate.DesignChanged
    else -> BatchConfirmGate.Submit
}

/**
 * Splits [photoIds] into exportable (own binding) and 未应用边框 ones using **only**
 * `designs[photo.id]`. A shared / active / selected design is never lent to an existing
 * photo here — borrowing it is the P1 defect M01 rule 1 forbids. The original list
 * index is preserved so filtering cannot renumber a name (M01 rule 3).
 */
fun Project.batchPreflight(photoIds: List<String>): BatchPreflight {
    val designed = ArrayList<String>()
    val undesigned = ArrayList<UndesignedPhoto>()
    photoIds.forEach { id ->
        if (designs.containsKey(id)) {
            designed += id
        } else {
            val photo = photos.firstOrNull { it.id == id } ?: return@forEach
            undesigned += UndesignedPhoto(photo.id, photo.displayName, photos.indexOf(photo) + 1)
        }
    }
    return BatchPreflight(designed, undesigned)
}


/**
 * Queue result for the UI: how many landed, how many were already there, what was refused.
 *
 * [selected] and [undesigned] make the press self-reconciling without the caller having to
 * remember the pre-flight: selected == added + undesigned + duplicates + rejected.size.
 * [addedIds] lets the panel split *these* jobs by status instead of counting the whole queue.
 */
data class SubmitReport(
    val added: Int,
    val duplicates: Int,
    val rejected: List<Pair<String, String>>,
    val selected: Int = added + duplicates + rejected.size,
    val undesigned: Int = 0,
    val addedIds: List<String> = emptyList(),
    /** The selected export already exists and is waiting for the desktop runner. */
    val hasPendingMatch: Boolean = false,
) {
    /** True when every photo of the selection is accounted for exactly once. */
    val reconciled: Boolean get() = selected == added + undesigned + duplicates + rejected.size
}
