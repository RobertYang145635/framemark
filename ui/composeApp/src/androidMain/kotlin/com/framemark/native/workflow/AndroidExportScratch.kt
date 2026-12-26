package com.framemark.native.workflow

import java.io.File
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.util.UUID

/** Never scan an export destination. A killed encoder may leave a valid-looking PNG there. */
internal object AndroidExportScratch {
    private const val DIRECTORY = "framemark-export"
    private val owned = Regex("""[a-f0-9]{32}\.fm-(tmp|crop)-[a-f0-9]{1,8}\.(jpg|png|webp)""")
    private const val STAGING = ".framemark-pending"
    private val part = Regex("""[a-f0-9]{32}\.fm-part""")
    private val initialized = mutableSetOf<File>()

    // The app runs in one process. Startup and the first export can race, and
    // a recreated activity must never remove another worker's live file.
    @Synchronized
    private fun sweep(dir: File, pattern: Regex) {
        if (dir in initialized) return
        if (dir.isDirectory && !Files.isSymbolicLink(dir.toPath())) {
            dir.listFiles()?.forEach { file ->
                if (pattern.matches(file.name) && file.isFile) file.delete()
            }
        }
        initialized += dir
    }

    fun sweepOnce(cacheDir: File) = sweep(File(cacheDir, DIRECTORY), owned)

    fun sweepPending(exportDir: File) = sweep(File(exportDir, STAGING), part)

    // The encoder cache and the final file can be on separate filesystems.
    // Copy to the target volume before moving the completed file into place.
    fun newPending(exportDir: File): File {
        val dir = File(exportDir, STAGING)
        sweepPending(exportDir)
        check((dir.isDirectory || dir.mkdirs() || dir.isDirectory) && !Files.isSymbolicLink(dir.toPath())) {
            "导出暂存目录不可用"
        }
        return File(dir, UUID.randomUUID().toString().replace("-", "") + ".fm-part")
    }

    // Only the final no-replace move is serialized across the app's workers.
    // Do not use ATOMIC_MOVE: providers may then replace an existing target.
    @Synchronized
    fun publish(pending: File, target: File): Boolean = try {
        Files.move(pending.toPath(), target.toPath())
        true
    } catch (_: FileAlreadyExistsException) {
        false
    }

    fun newStem(cacheDir: File): String {
        sweepOnce(cacheDir)
        val dir = File(cacheDir, DIRECTORY)
        check(dir.isDirectory || dir.mkdirs() || dir.isDirectory) { "导出缓存目录不可用" }
        return File(dir, UUID.randomUUID().toString().replace("-", "")).absolutePath
    }
}
