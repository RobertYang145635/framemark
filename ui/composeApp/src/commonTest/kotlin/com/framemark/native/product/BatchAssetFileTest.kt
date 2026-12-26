package com.framemark.native.product

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The main queue is the only commit point, including when an export is interrupted. */
class BatchAssetFileTest {
    private val fs = FakeFs()
    private val store = SessionStore(fs)
    private val primary = fs.dataDir + "/batch-queue.v2.json"
    private val pack = fs.dataDir + "/batch-queue.v2.assets.json"

    private fun queue(seed: Int = 1): BatchQueue {
        val spec = watermarkSpec(seed, 208 * 1024)
        val design = PhotoDesign.base("simple-1").withOverlay(spec)
        return BatchQueue(listOf("a", "b").mapIndexed { i, id ->
            BatchJob.forPhoto(id, "/photo/$id.png", null, "$id.png", design, ExportSettings(),
                nameIndex = i + 1, outputDirectory = "/out")
        })
    }

    @Test fun progressOnlyRewritesJobsThenFoldsBackIntoASingleFile() {
        val initial = queue()
        store.saveBatch(initial).ok()
        val bytes = fs.fileSize(primary)
        assertFalse(fs.exists(pack))
        val running = initial.claim("a", 10)
        store.saveBatchProgress(running).ok()
        assertTrue(fs.fileSize(primary) < bytes / 10)
        assertTrue(fs.fileSize(pack) > bytes / 2)
        val reopened = SessionStore(fs)
        assertEquals(running, reopened.loadBatch().ok())
        val next = running.complete("a", "a.jpg", 11).claim("b", 12)
        reopened.saveBatchProgress(next).ok()
        assertEquals(1, fs.renames.count { it.second == pack })
        assertEquals(next, SessionStore(fs).loadBatch().ok())
        val finished = next.complete("b", "b.jpg", 15)
        reopened.saveBatchProgress(finished).ok()
        assertFalse(fs.exists(pack))
        assertEquals(finished, SessionStore(fs).loadBatch().ok())
        assertEquals(finished, BatchCodec.decode(ProductJson.parseRoot(fs.readText(primary)!!)))
    }

    @Test fun failedAssetOrHeadStagingCannotReplaceTheLastGoodQueue() {
        val before = queue()
        store.saveBatch(before).ok()
        val original = fs.files.getValue(primary).copyOf()
        val running = before.claim("a")
        for (path in listOf(pack, primary)) {
            fs.failWritePath = "$path.tmp"
            assertTrue(store.saveBatchProgress(running) is StoreResult.Failed)
            assertContentEquals(original, fs.files[primary])
            assertEquals(before, SessionStore(fs).loadBatch().ok())
        }
        // Restart after the first asset write but before the new head was committed.
        fs.failWritePath = null
        val retry = SessionStore(fs)
        assertEquals(before, retry.loadBatch().ok())
        retry.saveBatchProgress(running).ok()
        assertEquals(running, SessionStore(fs).loadBatch().ok())
        assertEquals(1, fs.renames.count { it.second == pack })
    }

    @Test fun failedFinalReplacementKeepsActiveReceiptsAndAssets() {
        val initial = queue()
        store.saveBatch(initial).ok()
        val running = initial.claim("a").claim("b")
        store.saveBatchProgress(running).ok()
        val head = fs.files.getValue(primary).copyOf()
        val payload = fs.files.getValue(pack).copyOf()
        fs.failRename = true
        val done = running.complete("a", "a.jpg").complete("b", "b.jpg")
        assertTrue(store.saveBatchProgress(done) is StoreResult.Failed)
        assertContentEquals(head, fs.files[primary])
        assertContentEquals(payload, fs.files[pack])
        assertEquals(running, SessionStore(fs).loadBatch().ok())
    }

    @Test fun missingCorruptOrMixedPayloadsBlockRecoveryInsteadOfUsingV1() {
        store.saveBatch(BatchQueue()).ok()
        val original = fs.files.getValue(fs.batchPath).copyOf()
        val initial = queue()
        store.saveBatch(initial).ok()
        store.saveBatchProgress(initial.claim("a")).ok()
        val head = fs.files.getValue(primary).copyOf()
        val payload = fs.files.remove(pack)!!
        assertTrue(SessionStore(fs).loadBatch() is StoreResult.Failed)
        fs.files[pack] = ByteArray(payload.size)
        assertTrue(SessionStore(fs).loadBatch() is StoreResult.Failed)
        assertTrue(store.saveBatchProgress(initial.claim("b")) is StoreResult.Failed)
        assertContentEquals(head, fs.files[primary])
        fs.files[pack] = payload
        fs.files[primary] = head.decodeToString().replaceFirst("{", "{\"assets\":{},").encodeToByteArray()
        assertTrue(SessionStore(fs).loadBatch() is StoreResult.Failed)
        fs.files.remove(primary)
        assertTrue(SessionStore(fs).loadBatch() is StoreResult.Failed)
        assertContentEquals(original, fs.files[fs.batchPath])
    }

    @Test fun aggregateLimitCoversBothPartsOfTheActiveDocument() {
        val initial = queue()
        store.saveBatch(initial).ok()
        val running = initial.claim("a")
        store.saveBatchProgress(running).ok()
        val headBytes = fs.fileSize(primary)
        val dataBytes = fs.fileSize(pack)
        val strict = SessionStore(fs, maxDocumentBytes = (headBytes + dataBytes - 1).toInt())
        assertTrue(strict.loadBatch() is StoreResult.Failed)
        assertTrue(strict.saveBatchProgress(running) is StoreResult.Failed)
        assertEquals(running, SessionStore(fs).loadBatch().ok())
    }

    @Test fun aDifferentWatermarkCannotChangeThePayloadOfAnEarlierSnapshot() {
        val initial = queue()
        store.saveBatch(initial).ok()
        val running = initial.claim("a")
        store.saveBatchProgress(running).ok()
        val replacement = queue(31).claim("a")
        fs.failRename = true
        assertTrue(store.saveBatchProgress(replacement) is StoreResult.Failed)
        assertEquals(running, SessionStore(fs).loadBatch().ok())
        fs.failRename = false
        store.saveBatchProgress(replacement).ok()
        assertFalse(fs.exists(pack))
        assertEquals(replacement, SessionStore(fs).loadBatch().ok())
    }

    @Test fun aLeftoverIsCleanedOnlyWhenItMatchesTheStandaloneQueue() {
        val initial = queue()
        store.saveBatch(initial).ok()
        fs.failWritePath = "$primary.tmp"
        assertTrue(store.saveBatchProgress(initial.claim("a")) is StoreResult.Failed)
        assertTrue(fs.exists(pack))
        fs.failWritePath = null
        val reopened = SessionStore(fs)
        assertEquals(initial, reopened.loadBatch().ok())
        reopened.saveBatch(BatchQueue()).ok()
        assertFalse(fs.exists(pack))
        val unrelated = "unrecognized".encodeToByteArray()
        fs.files[pack] = unrelated.copyOf()
        val again = SessionStore(fs)
        assertEquals(BatchQueue(), again.loadBatch().ok())
        again.saveBatch(initial).ok()
        assertContentEquals(unrelated, fs.files[pack])
    }
}
