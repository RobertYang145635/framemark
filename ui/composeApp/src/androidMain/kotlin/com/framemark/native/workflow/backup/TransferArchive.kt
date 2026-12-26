package com.framemark.native.workflow.backup

import com.framemark.native.product.MAX_DOCUMENT_BYTES
import com.framemark.native.userlogo.UserLogoLibrary
import java.io.File
import java.io.FilterInputStream
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.security.DigestOutputStream
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/** ZIP is user-readable. Checksums detect corruption, not the identity of the sender. */
internal object TransferArchive {
    private const val RECEIPT = "FrameMark-v1.sha256"
    private const val MIB = 1024L * 1024
    private const val MAX_TOTAL = 64 * 1024 * MIB
    private const val MAX_FILES = 20000
    private const val RESERVE = 128 * MIB
    private const val BLOCK = 128 * 1024
    private val photos = Regex("""Originals/user-[0-9]+-[0-9]+\.(jpg|png|tif)(\.hdrsrc)?""")
    private val exif = Regex("""exif/user-[0-9]+-[0-9]+\.jpg""")
    private val logos = Regex("""user-logos/ul-[0-9]+-[0-9a-f]{6}\.(png|webp)""")
    private val outputs = Regex("""FrameMark/[^./\\\p{Cntrl}:][^/\\\p{Cntrl}:]*\.(jpeg|jpg|png|webp)""", RegexOption.IGNORE_CASE)
    val settings = listOf("settings/appearance.json", "settings/recent-frames.json", "settings/onboarding.txt")
    val documents = setOf("project.json", "project.v2.json", "presets.json", "batch-queue.json",
        "batch-queue.v2.json", "batch-queue.v2.assets.json")

    private fun limit(name: String): Long {
        require(name.toByteArray().size <= 280 && name.substringAfterLast('/').toByteArray().size <= 255)
        return when {
            name in documents -> MAX_DOCUMENT_BYTES.toLong()
            name in settings || name == "user-logos/index.json" -> MIB
            logos.matches(name) -> UserLogoLibrary.MAX_BYTES.toLong()
            photos.matches(name) || outputs.matches(name) -> 1024 * MIB
            exif.matches(name) -> 4 * MIB
            else -> error("备份包含无法识别的文件")
        }
    }

    private fun digest() = MessageDigest.getInstance("SHA-256")
    private fun MessageDigest.hex() = digest().joinToString("") { "%02x".format(it) }

    private fun MessageDigest.record(name: String, size: Long, sha: String) {
        update("$sha $size $name\n".toByteArray())
    }

    fun write(
        files: Map<String, File>,
        output: OutputStream,
        progress: (Long) -> Unit,
        beforeSeal: () -> Unit,
    ): String {
        require(files.size in 1..MAX_FILES) { "没有可备份的数据，或文件数量超过上限" }
        val archive = digest()
        val inventory = digest()
        val buffer = ByteArray(BLOCK)
        var total = 0L
        ZipOutputStream(DigestOutputStream(output.buffered(BLOCK), archive)).use { zip ->
            zip.setLevel(1)
            for ((name, file) in files.toSortedMap()) {
                val expected = file.length()
                require(file.isFile && !Files.isSymbolicLink(file.toPath()) && expected in 1..limit(name)) {
                    "备份文件缺失、为空或过大。请检查 $name"
                }
                require(expected <= MAX_TOTAL - total) { "备份超过 64 GB" }
                zip.putNextEntry(ZipEntry(name))
                val hash = digest()
                var size = 0L
                file.inputStream().use { input ->
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        size += count
                        require(size <= expected) { "备份时文件发生变化，请重试" }
                        zip.write(buffer, 0, count)
                        hash.update(buffer, 0, count)
                        progress(total + size)
                    }
                }
                check(size == expected) { "读取未完成，请重新备份" }
                zip.closeEntry()
                inventory.record(name, size, hash.hex())
                total += size
            }
            beforeSeal()
            zip.putNextEntry(ZipEntry(RECEIPT))
            zip.write(inventory.hex().toByteArray())
            zip.closeEntry()
        }
        return archive.hex()
    }

    /** Read back the provider's actual file before telling the user it is safe to move on. */
    fun verify(input: InputStream, expected: String, progress: (Long) -> Unit) {
        val hash = digest()
        val block = ByteArray(BLOCK)
        var total = 0L
        input.use {
            while (true) {
                val count = it.read(block)
                if (count < 0) break
                total += count
                require(total <= MAX_TOTAL + 256 * MIB)
                hash.update(block, 0, count)
                progress(total)
            }
        }
        check(hash.hex() == expected) { "写入后校验失败，请重新备份到手机本地" }
    }

    /** Only ever extract into an empty, app-private slot. Never follow paths supplied by the archive. */
    fun extract(
        input: InputStream,
        root: File,
        progress: (Long) -> Unit,
        space: Long = root.usableSpace,
    ): Set<String> {
        require(root.isDirectory && root.list()?.isEmpty() == true)
        val capacity = minOf(MAX_TOTAL, space - RESERVE)
        val seen = linkedSetOf<String>()
        val unique = hashSetOf<String>()
        val inventory = digest()
        val block = ByteArray(BLOCK)
        val raw = ArchiveInput(input.buffered(BLOCK))
        var total = 0L
        ZipInputStream(raw).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: error("不是 FrameMark 备份，或备份缺少校验记录")
                val name = entry.name
                if (name == RECEIPT) {
                    val seal = ByteArray(64)
                    java.io.DataInputStream(zip).readFully(seal)
                    require(seen.isNotEmpty() && zip.read() == -1 && seal.decodeToString() == inventory.hex() &&
                        zip.nextEntry == null) { "文件清单校验失败，请选择完整备份" }
                    raw.checkEnd(seen.size + 1)
                    return seen
                }
                val max = limit(name)
                require(!entry.isDirectory && seen.size < MAX_FILES && unique.add(name.lowercase()) && seen.add(name)) {
                    "备份中有重复文件或文件过多"
                }
                val file = File(root, name)
                check(file.canonicalFile == File(root.canonicalFile, name)) { "备份路径无效" }
                val parent = requireNotNull(file.parentFile)
                check(parent.isDirectory || parent.mkdir())
                check(file.createNewFile())
                val hash = digest()
                var size = 0L
                file.outputStream().use { output ->
                    while (true) {
                        val count = zip.read(block)
                        if (count < 0) break
                        size += count
                        require(size <= max) { "备份内文件超过安全上限" }
                        require(total + size <= capacity) { "可用空间不足，请释放空间后重试" }
                        hash.update(block, 0, count)
                        output.write(block, 0, count)
                        progress(total + size)
                    }
                    output.fd.sync()
                }
                require(size > 0 && file.length() == size) { "备份文件写入不完整" }
                inventory.record(name, size, hash.hex())
                total += size
            }
        }
    }

    /** ZipInputStream alone accepts a truncated central directory. Our own writer uses no comment. */
    private class ArchiveInput(source: InputStream) : FilterInputStream(source) {
        private val tail = ByteArray(22)
        private val single = ByteArray(1)
        private var bytes = 0L
        override fun read(): Int = if (read(single, 0, 1) == 1) single[0].toInt() and 255 else -1
        override fun read(data: ByteArray, offset: Int, len: Int): Int {
            val count = super.read(data, offset, len)
            if (count <= 0) return count
            bytes += count
            require(bytes <= MAX_TOTAL + 256 * MIB) { "备份文件过大" }
            val keep = minOf(count, tail.size)
            if (keep < tail.size) tail.copyInto(tail, 0, keep)
            data.copyInto(tail, tail.size - keep, offset + count - keep, offset + count)
            return count
        }
        fun checkEnd(count: Int) {
            val buffer = ByteArray(BLOCK)
            val start = bytes
            while (read(buffer, 0, buffer.size) >= 0) {
                require(bytes - start <= 16 * MIB) { "备份目录异常" }
            }
            val end = java.nio.ByteBuffer.wrap(tail).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            require(end.int == 0x06054b50 && end.int == 0 &&
                end.short.toInt() == count && end.short.toInt() == count && end.getShort(20).toInt() == 0) {
                "备份被截断或目录不完整，请重新选择"
            }
        }
    }
}
