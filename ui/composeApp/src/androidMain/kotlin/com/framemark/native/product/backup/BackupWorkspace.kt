package com.framemark.native.product.backup

import com.framemark.native.product.ProductFileSystem
import com.framemark.native.product.SessionStore
import com.framemark.native.product.readFileBytesBounded
import java.io.File
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID

/** A running editor holds a fixed root, even during the last onPause of a restore. */
internal data class BackupWorkspace(val data: File, val pictures: File, val exports: File) {
    val originals get() = File(pictures, "Originals")
    val logos get() = File(data, "user-logos")
    val store get() = SessionStore(TransferFileSystem(data))

    companion object {
        fun original(data: File, externalPictures: File?): BackupWorkspace =
            BackupWorkspace(data, externalPictures ?: data, File(externalPictures ?: File(data, "Pictures"), "FrameMark"))

        fun restored(folder: File) = BackupWorkspace(folder, folder, File(folder, "FrameMark"))
    }
}

/**
 * No live document is replaced. Only a tiny private pointer is committed, and only after
 * the staged workspace has passed all checks. Keep prior roots addressable for rollback.
 */
internal class BackupWorkspaces(private val initial: BackupWorkspace) {
    private val directory = File(initial.data, "fm-restores")
    private val pointer = File(directory, "active")

    private fun records(): List<String> {
        if (!pointer.exists()) return listOf(ORIGINAL)
        require(pointer.isFile && pointer.length() in 1..65536) { "本机工程目录记录无效" }
        return pointer.readLines().also { names ->
            require(ORIGINAL in names && names.distinct().size == names.size &&
                names.all { it == ORIGINAL || idPattern.matches(it) }) { "本机工程目录记录损坏" }
        }
    }

    private fun resolve(id: String): BackupWorkspace {
        if (id == ORIGINAL) return initial
        require(idPattern.matches(id))
        val root = File(directory, id)
        require(root.isDirectory && !Files.isSymbolicLink(root.toPath())) { "找不到本机工程，已停止切换" }
        return BackupWorkspace.restored(root)
    }

    fun active(): BackupWorkspace = resolve(records().first())

    fun previous(): List<BackupWorkspace> = records().drop(1).mapNotNull {
        runCatching { resolve(it) }.getOrNull()
    }

    private fun pending(id: String) = File(directory, "pending-$id")

    fun stage(): BackupWorkspace = synchronized(lock) {
        check(directory.isDirectory || directory.mkdirs()) { "无法创建备份暂存目录" }
        val root = File(directory, UUID.randomUUID().toString())
        check(!root.exists() && pending(root.name).createNewFile())
        check(root.mkdir()) { "无法创建恢复目录，请检查可用空间" }
        staging += root
        BackupWorkspace.restored(root)
    }

    /** Process death can strand a partial extraction. Ignore ordinary folders and every committed slot. */
    fun cleanInterrupted() = synchronized(lock) {
        val active = records()
        directory.listFiles().orEmpty().filter { it.isFile && it.name.startsWith("pending-") }.forEach { marker ->
            val id = marker.name.removePrefix("pending-")
            if (!idPattern.matches(id)) return@forEach
            val root = File(directory, id)
            if (root in staging || Files.isSymbolicLink(root.toPath())) return@forEach
            if (id in active || !root.exists() || root.deleteRecursively()) marker.delete()
        }
    }

    /** Only a freshly staged, never activated child may be discarded. */
    fun discard(stage: BackupWorkspace) = synchronized(lock) {
        val root = stage.data
        require(root.parentFile == directory && idPattern.matches(root.name) && pending(root.name).isFile &&
            root.name !in records() && !Files.isSymbolicLink(root.toPath()))
        staging -= root
        if (root.deleteRecursively()) pending(root.name).delete()
        Unit
    }

    fun activate(expected: BackupWorkspace, target: BackupWorkspace) = synchronized(lock) {
        val names = records()
        check(resolve(names.first()) == expected) { "当前工程已改变，请重新打开迁移页面" }
        val name = if (target == initial) ORIGINAL else target.data.name
        require(resolve(name) == target && target != expected)
        val next = listOf(name) + (names - name)
        val bytes = next.joinToString("\n").toByteArray()
        check(bytes.size <= 65536) { "本机工程记录已满" }
        val temp = File(directory, "active.tmp")
        temp.outputStream().use { it.write(bytes); it.fd.sync() }
        Files.move(temp.toPath(), pointer.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        runCatching { FileChannel.open(directory.toPath()).use { it.force(true) } }
        staging -= target.data
        if (name != ORIGINAL) pending(name).delete()
        Unit
    }

    private companion object {
        const val ORIGINAL = "original"
        val idPattern = Regex("[a-f0-9]{8}(-[a-f0-9]{4}){3}-[a-f0-9]{12}")
        val lock = Any()
        val staging = mutableSetOf<File>()
    }
}

/** Reuse product codecs, migrations, resource tables and read limits in the inactive slot. */
private class TransferFileSystem(root: File) : ProductFileSystem {
    override val dataDir = root.absolutePath
    override fun exists(path: String) = File(path).isFile
    override fun fileSize(path: String) = File(path).length()
    override fun readText(path: String) = File(path).takeIf { it.isFile }?.readText()
    override fun readBytesBounded(path: String, limitBytes: Int) = readFileBytesBounded(path, limitBytes)
    override fun writeBytes(path: String, bytes: ByteArray): Boolean {
        File(path).outputStream().use { it.write(bytes); it.fd.sync() }
        return true
    }
    override fun rename(from: String, to: String): Boolean {
        Files.move(File(from).toPath(), File(to).toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        return true
    }
    override fun delete(path: String) = File(path).delete()
}
