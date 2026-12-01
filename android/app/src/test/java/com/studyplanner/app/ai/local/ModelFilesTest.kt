package com.studyplanner.app.ai.local

import java.io.File
import java.nio.file.Files
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class ModelFilesTest {
    private lateinit var dir: File
    private lateinit var files: ModelFiles
    private val big = ModelFiles.MIN_MODEL_BYTES.toInt() + 10

    @Before fun setUp() {
        dir = Files.createTempDirectory("models").toFile()
        files = ModelFiles(dir)
    }

    @After fun tearDown() { dir.deleteRecursively() }

    private fun put(name: String, size: Int = big) = File(dir, name).also { it.writeBytes(ByteArray(size)) }

    @Test fun anEmptyFolderHasNothingInstalled() = assertTrue(files.installed().isEmpty())

    @Test fun eachSlotHasItsOwnFileAndIsInstalledIndependently() {
        put(ModelSlot.CHAT.fileName)
        assertEquals(setOf(ModelSlot.CHAT), files.installed().keys)
        put(ModelSlot.ACTION.fileName, big + 5)
        assertEquals(mapOf(ModelSlot.CHAT to big.toLong(), ModelSlot.ACTION to big + 5L), files.installed())
        assertTrue(files.file(ModelSlot.CHAT) != files.file(ModelSlot.ACTION))
    }

    @Test fun aPartialDownloadOrTinyFileIsNotInstalled() {
        put(ModelSlot.CHAT.fileName + ".part")
        put(ModelSlot.ACTION.fileName, 100)
        assertTrue(files.installed().isEmpty())
    }

    @Test fun deleteRemovesTheFilePartAndName() {
        put(ModelSlot.CHAT.fileName)
        put(ModelSlot.CHAT.fileName + ".part")
        files.setSourceName(ModelSlot.CHAT, "mine.litertlm")
        put(ModelSlot.ACTION.fileName)
        files.delete(ModelSlot.CHAT)
        assertEquals(setOf(ModelSlot.ACTION), files.installed().keys)
        assertFalse(files.partFile(ModelSlot.CHAT).exists())
        assertNull(files.sourceName(ModelSlot.CHAT))
    }

    @Test fun sourceNameIsRemembered() {
        assertNull(files.sourceName(ModelSlot.ACTION))
        files.setSourceName(ModelSlot.ACTION, "my-functiongemma.litertlm")
        assertEquals("my-functiongemma.litertlm", files.sourceName(ModelSlot.ACTION))
    }

    @Test fun oldGemmaDownloadsAreDeleted() {
        put("gemma-4-E2B-it.litertlm")
        put("gemma3-1b-it-int4.litertlm")
        put("gemma-4-E2B-it.litertlm.part")
        files.migrateLegacy()
        assertEquals(emptyList<String>(), dir.list()!!.toList())
        assertTrue(files.installed().isEmpty())
    }

    @Test fun anOldImportedFileBecomesTheChatModel() {
        put("imported.litertlm")
        File(dir, "imported.name").writeText("my-own.litertlm")
        files.migrateLegacy()
        assertEquals(setOf(ModelSlot.CHAT), files.installed().keys)
        assertEquals("my-own.litertlm", files.sourceName(ModelSlot.CHAT))
        assertFalse(File(dir, "imported.litertlm").exists())
        assertFalse(File(dir, "imported.name").exists())
    }

    @Test fun anOldImportedFileNeverReplacesAChatModelAlreadyThere() {
        put(ModelSlot.CHAT.fileName, big + 1)
        put("imported.litertlm")
        files.migrateLegacy()
        assertEquals(big + 1L, files.installed().getValue(ModelSlot.CHAT))
        assertFalse(File(dir, "imported.litertlm").exists())
    }

    @Test fun migrationIsSafeToRepeatAndOnAMissingFolder() {
        put(ModelSlot.ACTION.fileName)
        files.migrateLegacy()
        files.migrateLegacy()
        assertEquals(setOf(ModelSlot.ACTION), files.installed().keys)
        ModelFiles(File(dir, "nope")).migrateLegacy()
    }

    @Test fun theStockModelsArePinnedAndNeedNoLogin() {
        for (m in KnownModels.ALL) {
            assertTrue(m.url.startsWith("https://huggingface.co/"))
            assertTrue(m.url, Regex("/resolve/[0-9a-f]{40}/").containsMatchIn(m.url)) // a commit, not a moving branch
            assertEquals(64, m.sha256.length)
            assertTrue(m.sizeBytes > 100_000_000L)
            assertFalse(m.url.contains("token", ignoreCase = true))
        }
        assertEquals(setOf(ModelSlot.CHAT, ModelSlot.ACTION), KnownModels.ALL.map { it.slot }.toSet())
        assertEquals(486_539_264L, KnownModels.QWEN_3_5_0_8B.sizeBytes)
    }
}
