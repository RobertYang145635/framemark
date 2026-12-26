package com.framemark.native.workflow.storage

import com.framemark.native.product.ProductFileSystem
import com.framemark.native.product.Sha256
import com.framemark.native.workflow.WorkflowPlatform

/**
 * Bridges the existing [WorkflowPlatform] read/write hooks into the store. The two
 * operations it does not expose (atomic replace, delete) are supplied by the
 * caller from its file API; wiring them into `AndroidWorkflowPlatform` /
 * `DesktopWorkflowPlatform` belongs to the UI slice.
 */
class PlatformFileSystem(
    private val platform: WorkflowPlatform,
    private val replaceFile: (from: String, to: String) -> Boolean,
    private val deleteFile: (path: String) -> Boolean,
) : ProductFileSystem {
    override val dataDir: String get() = platform.dataDir

    override fun exists(path: String): Boolean = platform.exists(path)

    override fun readText(path: String): String? = platform.readTextFile(path)

    override fun readBytes(path: String): ByteArray? = platform.readBytes(path)

    /**
     * This adapter forwards to a platform abstraction that already holds the bytes
     * (a fake platform, or a bridge-backed one), so the digest is taken from
     * [readBytes]. The real targets use [JvmProductFileSystem]/[AndroidProductFileSystem]
     * and get the streaming default.
     */
    override fun sha256Of(path: String): String? = readBytes(path)?.let(Sha256::hex)

    override fun writeBytes(path: String, bytes: ByteArray): Boolean = platform.writeBytes(path, bytes)

    override fun fileSize(path: String): Long = platform.fileSize(path)

    override fun rename(from: String, to: String): Boolean = replaceFile(from, to)

    override fun delete(path: String): Boolean = deleteFile(path)
}
