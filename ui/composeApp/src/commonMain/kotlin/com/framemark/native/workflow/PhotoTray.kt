package com.framemark.native.workflow

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** One entry of the phone photo strip; [path] null is the bundled sample photo. */
class TrayPhoto(val id: Int, val path: String?, displayName: String? = null) {
    private var displayName by mutableStateOf(displayName)

    val label: String
        get() = photoLabel(path, displayName)

    internal fun updateDisplayName(displayName: String?) {
        this.displayName = displayName
    }
}

/**
 * Names the app gives its **own copies** of an imported photo: Android rewrites every
 * import to `<app data>/photos/user-<epoch>-<index>.jpg` and the engine keeps its
 * `photo.png` / `exif.jpg` next to it. None of these is the file the user picked, so
 * none of them may be used as a title or as a screen-reader label.
 */
private val internalCopyName = Regex("^(user-\\d+-\\d+|photo|exif)\\.(jpe?g|png|webp)$", RegexOption.IGNORE_CASE)

/**
 * Title for one photo in the tray and in the editor top bar.
 *
 * [displayName] is the picked file's own name and wins whenever it exists. The
 * fallback never goes to an internal copy name: if there is no display name and the
 * path is one of the app's own copies, the entry reads 照片. Display only — [path]
 * stays the value that is persisted and rendered.
 */
internal fun photoLabel(path: String?, displayName: String?): String {
    if (path == null) return "示例照片"
    displayName?.takeIf { it.isNotBlank() }?.let { return it }
    val base = path.substringAfterLast('/').substringAfterLast('\\')
    return when {
        base.isBlank() -> "照片"
        internalCopyName.matches(base) -> "照片"
        else -> base
    }
}

/**
 * UI-side list of the photos the editor can show. The engine still renders one
 * photo at a time — [selected] is what the shell writes into [PhotoSelection].
 */
class PhotoTray {
    val items = mutableStateListOf<TrayPhoto>()

    var selectedId by mutableIntStateOf(NO_SELECTION)
        private set

    private var nextId = 1

    val selected: TrayPhoto? get() = items.firstOrNull { it.id == selectedId }
    val isEmpty: Boolean get() = items.isEmpty()
    val count: Int get() = items.size

    /** Adds [paths] not already in the tray, applies display names, and selects [selectPath] (or the last one). */
    fun adopt(
        paths: List<String>,
        selectPath: String?,
        displayNamesByPath: Map<String, String> = emptyMap(),
    ): Int {
        var added = 0
        paths.forEach { path ->
            val existing = items.firstOrNull { it.path == path }
            if (existing == null) {
                items += TrayPhoto(nextId++, path, displayNamesByPath[path])
                added++
            } else if (displayNamesByPath.containsKey(path)) {
                existing.updateDisplayName(displayNamesByPath[path])
            }
        }
        val target = selectPath?.let { select -> items.firstOrNull { it.path == select } }
            ?: items.lastOrNull()
        if (target != null) selectedId = target.id
        return added
    }

    /** Updates labels from the project projection without changing tray order or selection. */
    fun updateDisplayNames(displayNamesByPath: Map<String, String>) {
        items.forEach { photo ->
            val path = photo.path ?: return@forEach
            if (displayNamesByPath.containsKey(path)) {
                photo.updateDisplayName(displayNamesByPath[path])
            }
        }
    }

    fun addSample(): TrayPhoto {
        val existing = items.firstOrNull { it.path == null }
        val entry = existing ?: TrayPhoto(nextId++, null).also { items += it }
        selectedId = entry.id
        return entry
    }

    fun select(id: Int) {
        if (items.any { it.id == id }) selectedId = id
    }

    /** Removes [id]; returns the entry that becomes selected, or null when the tray empties. */
    fun remove(id: Int): TrayPhoto? {
        val index = items.indexOfFirst { it.id == id }
        if (index < 0) return selected
        items.removeAt(index)
        if (items.isEmpty()) {
            selectedId = NO_SELECTION
            return null
        }
        if (selectedId == id) {
            val next = items.getOrNull((index - 1).coerceAtLeast(0)) ?: items.first()
            selectedId = next.id
        }
        return selected
    }

    fun clear() {
        items.clear()
        selectedId = NO_SELECTION
    }

    companion object {
        const val NO_SELECTION = -1
    }
}
