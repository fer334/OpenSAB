package com.opensab.app.source.ai

import com.opensab.domain.ai.AiModelState
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream

class LocalModelStoreTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun failedStartupRestorePreservesTheOnlyUsableBackup() {
        val dir = tempFolder.newFolder()
        val backup = java.io.File(dir, LocalModelStore.MODEL_LITERTLM_FILE_NAME + ".bak")
        val payload = liteRtLmPayload()
        backup.writeBytes(payload)

        val failedRestore = LocalModelStore(dir, minValidBytes = 16L, moveFile = { _, _ -> false })

        assertNull(failedRestore.activeModelFile())
        assertTrue(backup.isFile)
        assertTrue(payload.contentEquals(backup.readBytes()))

        val restarted = LocalModelStore(dir, minValidBytes = 16L)
        assertTrue(payload.contentEquals(restarted.activeModelFile()!!.readBytes()))
        assertFalse(backup.exists())
    }

    @Test
    fun startsNotInstalledWhenDirectoryIsEmpty() {
        val store = LocalModelStore(tempFolder.newFolder("ai"), minValidBytes = 16L)
        assertEquals(AiModelState.NotInstalled, store.state.value)
        assertNull(store.activeModelFile())
    }

    private fun validTaskPayload(size: Int = 32): ByteArray = ByteArray(size) { 0x42 }.apply {
        this[0] = 0x50
        this[1] = 0x4B
        this[2] = 0x03
        this[3] = 0x04
    }

    @Test
    fun importsAtomicallyAndDeletesCleanly() = runTest {
        val dir = tempFolder.newFolder("ai")
        val store = LocalModelStore(dir, minValidBytes = 16L)
        val payload = validTaskPayload(32)
        val initialGen = store.currentGeneration()

        val imported = store.importFrom("gemma-3-1b.task") { ByteArrayInputStream(payload) }
        assertTrue(imported.isSuccess)
        assertEquals(AiModelState.Installed("gemma-3-1b.task", 32L), store.state.value)
        assertNotNull(store.activeModelFile())
        assertTrue(store.currentGeneration() > initialGen)

        assertTrue(store.delete())
        assertEquals(AiModelState.NotInstalled, store.state.value)
        assertNull(store.activeModelFile())
    }

    @Test
    fun rejectsNonZipArchiveHeaderWithoutInstalling() = runTest {
        val dir = tempFolder.newFolder("ai")
        val store = LocalModelStore(dir, minValidBytes = 16L)
        val corrupt = ByteArray(64) { 0x42 }

        val result = store.importFrom("fake.task") { ByteArrayInputStream(corrupt) }
        assertTrue(result.isFailure)
        assertEquals(AiModelState.NotInstalled, store.state.value)
        assertTrue(dir.listFiles().orEmpty().isEmpty())
    }

    @Test
    fun cleansUpOrphanPartFilesOnStartup() {
        val dir = tempFolder.newFolder("ai")
        java.io.File(dir, "model.orphan.part").writeBytes(ByteArray(32))

        LocalModelStore(dir, minValidBytes = 16L)
        assertTrue(dir.listFiles().orEmpty().isEmpty())
    }

    @Test
    fun rejectsTooSmallFileWithoutLeavingPartBehind() = runTest {
        val dir = tempFolder.newFolder("ai")
        val store = LocalModelStore(dir, minValidBytes = 64L)

        val result = store.importFrom("tiny.task") { ByteArrayInputStream(ByteArray(8)) }
        assertTrue(result.isFailure)
        assertEquals(AiModelState.NotInstalled, store.state.value)
        assertTrue(dir.listFiles().orEmpty().isEmpty())
    }

    @Test
    fun promoteStagedFilePersistsCatalogIdAcrossStoreRestart() = runTest {
        val dir = tempFolder.newFolder("ai")
        val store = LocalModelStore(dir, minValidBytes = 16L)
        val staged = store.createStagingFile()
        staged.writeBytes(validTaskPayload(64))

        val result = store.promoteStagedFile(staged, "OpenSAB Assist v1", catalogId = "opensab-assist-v1")
        assertTrue(result.isSuccess)
        assertEquals("opensab-assist-v1", store.activeModelDescriptor()?.catalogId)

        val reloaded = LocalModelStore(dir, minValidBytes = 16L)
        val descriptor = reloaded.activeModelDescriptor()
        assertNotNull(descriptor)
        assertEquals("OpenSAB Assist v1", descriptor!!.displayName)
        assertEquals("opensab-assist-v1", descriptor.catalogId)
    }

    @Test
    fun safImportLeavesCatalogIdNull() = runTest {
        val dir = tempFolder.newFolder("ai")
        val store = LocalModelStore(dir, minValidBytes = 16L)

        val imported = store.importFrom("custom.task") { ByteArrayInputStream(validTaskPayload(32)) }
        assertTrue(imported.isSuccess)
        assertNull(store.activeModelDescriptor()?.catalogId)
    }

    @Test
    fun readsLegacyPlainTextMetaFileWithNullCatalogId() {
        val dir = tempFolder.newFolder("ai")
        java.io.File(dir, LocalModelStore.MODEL_FILE_NAME).writeBytes(validTaskPayload(48))
        java.io.File(dir, LocalModelStore.META_FILE_NAME).writeText("Qwen 2.5 0.5B Instruct")

        val store = LocalModelStore(dir, minValidBytes = 16L)
        val descriptor = store.activeModelDescriptor()
        assertNotNull(descriptor)
        assertEquals("Qwen 2.5 0.5B Instruct", descriptor!!.displayName)
        assertNull(descriptor.catalogId)
    }

    @Test
    fun acceptsLiteRtLmMagicHeader() = runTest {
        val dir = tempFolder.newFolder("ai")
        val store = LocalModelStore(dir, minValidBytes = 16L)
        val payload = ByteArray(64) { 0x11 }.apply {
            "LITERTLM".toByteArray(Charsets.US_ASCII).copyInto(this)
        }

        val imported = store.importFrom("opensab-assist.litertlm") { ByteArrayInputStream(payload) }
        assertTrue(imported.isSuccess)
        assertEquals(AiModelState.Installed("opensab-assist.litertlm", 64L), store.state.value)
        assertEquals("opensab-assist-saf", store.activeModelDescriptor()?.catalogId)
        assertEquals(LocalModelStore.MODEL_LITERTLM_FILE_NAME, store.activeModelFile()?.name)
    }

    @Test
    fun migratesPreviouslySavedLiteRtLmFileFromDotTaskToDotLiteRtLm() {
        val dir = tempFolder.newFolder("ai")
        val payload = ByteArray(64) { 0x11 }.apply {
            "LITERTLM".toByteArray(Charsets.US_ASCII).copyInto(this)
        }
        java.io.File(dir, LocalModelStore.MODEL_FILE_NAME).writeBytes(payload)

        val store = LocalModelStore(dir, minValidBytes = 16L)
        assertEquals(LocalModelStore.MODEL_LITERTLM_FILE_NAME, store.activeModelFile()?.name)
        assertFalse(java.io.File(dir, LocalModelStore.MODEL_FILE_NAME).exists())
    }

    @Test
    fun deleteAndPromoteClearDedicatedRuntimeCacheDirectory() = runTest {
        val dir = tempFolder.newFolder("ai")
        val cacheDir = tempFolder.newFolder("litertlm-cache")
        val cachedWeights = java.io.File(cacheDir, "xnnpack_weights.bin").apply { writeBytes(ByteArray(32)) }
        val store = LocalModelStore(dir, minValidBytes = 16L, cacheDirectory = cacheDir)
        val payload = ByteArray(64) { 0x11 }.apply {
            "LITERTLM".toByteArray(Charsets.US_ASCII).copyInto(this)
        }

        assertTrue(store.importFrom("opensab-assist.litertlm") { ByteArrayInputStream(payload) }.isSuccess)
        assertFalse(cachedWeights.exists())

        cacheDir.mkdirs()
        val cachedAfterLoad = java.io.File(cacheDir, "xnnpack_weights.bin").apply { writeBytes(ByteArray(32)) }
        assertTrue(store.delete())
        assertFalse(cachedAfterLoad.exists())
    }

    private fun liteRtLmPayload(size: Int = 64, fill: Byte = 0x11): ByteArray = ByteArray(size) { fill }.apply {
        "LITERTLM".toByteArray(Charsets.US_ASCII).copyInto(this)
    }

    private fun failingStagedMoves(fail: () -> Boolean): (java.io.File, java.io.File) -> Boolean = { from, to ->
        if (fail() && from.name.endsWith(".part")) false else from.renameTo(to)
    }

    @Test
    fun failedPromotionKeepsTheExistingWorkingModel() = runTest {
        val dir = tempFolder.newFolder("ai")
        var failStaged = false
        val store = LocalModelStore(dir, minValidBytes = 16L, moveFile = failingStagedMoves { failStaged })
        val working = validTaskPayload(48)
        assertTrue(store.importFrom("working.task") { ByteArrayInputStream(working) }.isSuccess)

        failStaged = true
        val result = store.importFrom("replacement.task") { ByteArrayInputStream(validTaskPayload(96)) }

        assertTrue(result.isFailure)
        assertEquals(AiModelState.Installed("working.task", 48L), store.state.value)
        assertTrue(working.contentEquals(store.activeModelFile()!!.readBytes()))
        assertEquals(
            listOf(LocalModelStore.META_FILE_NAME, LocalModelStore.MODEL_FILE_NAME),
            dir.list()!!.sorted(),
        )
    }

    @Test
    fun failedPromotionAcrossFormatsRestoresTheOtherFormatModel() = runTest {
        val dir = tempFolder.newFolder("ai")
        var failStaged = false
        val store = LocalModelStore(dir, minValidBytes = 16L, moveFile = failingStagedMoves { failStaged })
        val working = liteRtLmPayload()
        assertTrue(store.importFrom("assist.litertlm") { ByteArrayInputStream(working) }.isSuccess)

        failStaged = true
        assertTrue(store.importFrom("other.task") { ByteArrayInputStream(validTaskPayload(32)) }.isFailure)

        assertEquals(LocalModelStore.MODEL_LITERTLM_FILE_NAME, store.activeModelFile()?.name)
        assertTrue(working.contentEquals(store.activeModelFile()!!.readBytes()))
        assertFalse(dir.list()!!.any { it.endsWith(".bak") || it.endsWith(".part") })
    }

    @Test
    fun exceptionWhileMovingStagedFileRestoresTheExistingModel() = runTest {
        val dir = tempFolder.newFolder("ai")
        var explode = false
        val store = LocalModelStore(dir, minValidBytes = 16L, moveFile = { from, to ->
            if (explode && from.name.endsWith(".part")) throw java.io.IOException("disk gone")
            from.renameTo(to)
        })
        val working = validTaskPayload(48)
        assertTrue(store.importFrom("working.task") { ByteArrayInputStream(working) }.isSuccess)

        explode = true
        assertTrue(store.importFrom("replacement.task") { ByteArrayInputStream(validTaskPayload(96)) }.isFailure)

        assertEquals(AiModelState.Installed("working.task", 48L), store.state.value)
        assertTrue(working.contentEquals(store.activeModelFile()!!.readBytes()))
    }

    @Test
    fun failedPromotionAndRollbackPublishMissingModelAndKeepBackup() = runTest {
        val dir = tempFolder.newFolder()
        var failMoves = false
        val store = LocalModelStore(dir, minValidBytes = 16L, moveFile = { from, to ->
            if (failMoves && (from.name.endsWith(".part") || from.name.endsWith(".bak"))) {
                false
            } else {
                from.renameTo(to)
            }
        })
        val original = validTaskPayload(48)
        assertTrue(store.importFrom("original.task") { ByteArrayInputStream(original) }.isSuccess)

        failMoves = true
        assertTrue(store.importFrom("replacement.task") { ByteArrayInputStream(validTaskPayload(96)) }.isFailure)

        assertEquals(AiModelState.NotInstalled, store.state.value)
        assertNull(store.activeModelFile())
        val backup = java.io.File(dir, LocalModelStore.MODEL_FILE_NAME + ".bak")
        assertTrue(original.contentEquals(backup.readBytes()))
    }

    @Test
    fun successfulPromotionLeavesNoBackupBehind() = runTest {
        val dir = tempFolder.newFolder("ai")
        val store = LocalModelStore(dir, minValidBytes = 16L)
        assertTrue(store.importFrom("first.task") { ByteArrayInputStream(validTaskPayload(32)) }.isSuccess)
        assertTrue(store.importFrom("second.litertlm") { ByteArrayInputStream(liteRtLmPayload()) }.isSuccess)

        assertEquals(
            listOf(LocalModelStore.MODEL_LITERTLM_FILE_NAME, LocalModelStore.META_FILE_NAME),
            dir.list()!!.sorted(),
        )
    }

    @Test
    fun startupRestoresBackupWhenNoActiveModelExists() {
        val dir = tempFolder.newFolder("ai")
        val backup = liteRtLmPayload()
        java.io.File(dir, LocalModelStore.MODEL_LITERTLM_FILE_NAME + ".bak").writeBytes(backup)

        val store = LocalModelStore(dir, minValidBytes = 16L)

        assertEquals(LocalModelStore.MODEL_LITERTLM_FILE_NAME, store.activeModelFile()?.name)
        assertTrue(backup.contentEquals(store.activeModelFile()!!.readBytes()))
        assertTrue(store.state.value is AiModelState.Installed)
        assertFalse(dir.list()!!.any { it.endsWith(".bak") })
    }

    @Test
    fun startupDropsBackupWhenAnActiveModelAlreadyExists() {
        val dir = tempFolder.newFolder("ai")
        val active = validTaskPayload(48)
        java.io.File(dir, LocalModelStore.MODEL_FILE_NAME).writeBytes(active)
        java.io.File(dir, LocalModelStore.MODEL_LITERTLM_FILE_NAME + ".bak").writeBytes(liteRtLmPayload())

        val store = LocalModelStore(dir, minValidBytes = 16L)

        assertTrue(active.contentEquals(store.activeModelFile()!!.readBytes()))
        assertEquals(listOf(LocalModelStore.MODEL_FILE_NAME), dir.list()!!.sorted())
    }

    @Test
    fun startupDiscardsInvalidBackup() {
        val dir = tempFolder.newFolder("ai")
        java.io.File(dir, LocalModelStore.MODEL_FILE_NAME + ".bak").writeBytes(ByteArray(64) { 0x42 })

        val store = LocalModelStore(dir, minValidBytes = 16L)

        assertEquals(AiModelState.NotInstalled, store.state.value)
        assertTrue(dir.listFiles().orEmpty().isEmpty())
    }
}
