package com.framemark.native.workflow.backup

import com.framemark.native.product.backup.BackupWorkspace
import com.framemark.native.product.backup.BackupWorkspaces

import com.framemark.native.product.sha256OfFile
import java.io.File
import java.io.InputStream
import java.io.OutputStream

/** Inputs come from the system document picker. The live root stays fixed for the whole operation. */
internal class ProjectTransfer(
    private val workspaces: BackupWorkspaces,
    private val current: BackupWorkspace = workspaces.active(),
) {
    class Preview internal constructor(
        internal val workspace: BackupWorkspace,
        val summary: TransferSummary,
        private val owner: BackupWorkspaces?,
    ) : AutoCloseable {
        private var finished = false

        @Synchronized
        fun confirm(registry: BackupWorkspaces, expected: BackupWorkspace) {
            check(!finished)
            registry.activate(expected, workspace)
            finished = true
        }

        @Synchronized
        override fun close() {
            if (!finished) owner?.discard(workspace)
            finished = true
        }
    }

    private fun snapshot(): Map<String, String> {
        val names = TransferArchive.documents + TransferArchive.settings + "user-logos/index.json"
        return names.mapNotNull { name ->
            val file = File(current.data, name)
            if (!file.isFile) null else name to requireNotNull(sha256OfFile(file.path)) { "无法核对工程文件" }
        }.toMap()
    }

    fun backup(
        destination: () -> OutputStream,
        readBack: () -> InputStream,
        progress: (String, Long) -> Unit,
    ): TransferSummary {
        check(workspaces.active() == current)
        val before = snapshot()
        val plan = TransferDocuments(current).inspect()
        val receipt = destination().use { stream ->
            TransferArchive.write(plan.files, stream, { progress("正在备份", it) }) {
                check(snapshot() == before) { "工程在备份时发生变化，请等保存完成后重试" }
            }
        }
        TransferArchive.verify(readBack(), receipt) { progress("正在回读校验", it) }
        return plan.summary
    }

    fun prepare(source: InputStream, progress: (String, Long) -> Unit): Preview = source.use { input ->
        val stage = workspaces.stage()
        try {
            val contents = TransferArchive.extract(input, stage.data, { progress("正在读取", it) })
            require(listOf("project", "batch-queue").none { "$it.json" in contents && "$it.v2.json" in contents }) {
                "备份含冲突的文档版本"
            }
            progress("正在核对素材和工程", 0)
            val plan = TransferDocuments(stage).inspect(contents)
            Preview(stage, plan.summary, workspaces)
        } catch (failure: Throwable) {
            runCatching { workspaces.discard(stage) }
            throw failure
        }
    }

    fun previous() = workspaces.previous()

    fun inspectPrevious(workspace: BackupWorkspace): Preview {
        check(workspace in previous())
        val summary = TransferDocuments(workspace).inspect().summary
        return Preview(workspace, summary, null)
    }

    fun confirm(preview: Preview) = preview.confirm(workspaces, current)
}
