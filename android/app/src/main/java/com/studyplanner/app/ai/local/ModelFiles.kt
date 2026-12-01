package com.studyplanner.app.ai.local

import java.io.File

/**
 * The two places a model can go. Each slot holds at most one file, always under the same private name, so the rest of
 * the app never needs to know what the file was originally called.
 */
enum class ModelSlot(val fileName: String, val title: String) {
    /** Qwen3.5 0.8B (4-bit): offline Ask, the news brief, article and note summaries. */
    CHAT("chat.litertlm", "Chat model"),

    /** FunctionGemma 270M (8-bit, fine-tuned): turns a reminder sentence into a `create_reminder` call. */
    ACTION("action.litertlm", "Action model"),
}

/** A model the app can fetch for you. The link names a commit, so [sizeBytes] and [sha256] can't drift under it. */
data class KnownModel(
    val slot: ModelSlot,
    val label: String,
    val note: String,
    val sizeBytes: Long,
    val url: String,
    val pageUrl: String,
    val sha256: String,
)

object KnownModels {
    /** Qwen3.5 0.8B, Google's stock mixed 4-bit/8-bit build (Apache-2.0, not gated). For trying the chat features before your own fine-tune is ready. */
    val QWEN_3_5_0_8B = KnownModel(
        slot = ModelSlot.CHAT,
        label = "Qwen3.5 0.8B (stock, mixed 4/8-bit)",
        note = "Google's ready-made build, about 0.5 GB, to try the chat features. Import your own fine-tune to replace it.",
        sizeBytes = 486_539_264L,
        url = "https://huggingface.co/litert-community/Qwen3.5-0.8B/resolve/" +
            "7c656dc9e84b135df6b702e54fbe14a05c67abb8/Qwen3.5-0.8B_mixed48_h1024.litertlm",
        pageUrl = "https://huggingface.co/litert-community/Qwen3.5-0.8B",
        sha256 = "61c65dbcaa86461184df1b60a82941c5d3e65fb535411d1b2192ccf222e98b35",
    )

    /**
     * Google's own FunctionGemma 270M fine-tune for phone actions (8-bit, not gated). It knows other tools than ours, so
     * it is only a stand-in for trying the flow; the reminder model is your own fine-tune, brought in with Import.
     */
    val FUNCTION_GEMMA_STOCK = KnownModel(
        slot = ModelSlot.ACTION,
        label = "FunctionGemma 270M (Google's mobile-actions build, 8-bit)",
        note = "About 0.3 GB. Google's example fine-tune, to try the flow. Import your own reminder fine-tune for real use.",
        sizeBytes = 284_426_240L,
        url = "https://huggingface.co/litert-community/functiongemma-mobile-actions_q8_ekv1024.litertlm/resolve/" +
            "5683618019f1025f4dd567d26f58dc0ebb6244f2/mobile-actions_q8_ekv1024.litertlm",
        pageUrl = "https://huggingface.co/litert-community/functiongemma-mobile-actions_q8_ekv1024.litertlm",
        sha256 = "92109695f911d1872fa8ae07c1e3ff0ed70f2c3d1690d410ec6db8587c2ab409",
    )

    val ALL = listOf(QWEN_3_5_0_8B, FUNCTION_GEMMA_STOCK)

    fun forSlot(slot: ModelSlot): KnownModel? = ALL.firstOrNull { it.slot == slot }
}

/**
 * The model files in `filesDir/models/`, as plain file operations (no Android), so they can be tested. A file only
 * counts once it is complete: a download is a ".part" until checked, an import a ".tmp" until copied.
 */
class ModelFiles(val dir: File) {

    fun file(slot: ModelSlot): File = File(dir, slot.fileName)
    fun partFile(slot: ModelSlot): File = File(dir, slot.fileName + ".part")
    val importTemp: File get() = File(dir, "import.tmp")
    private fun nameFile(slot: ModelSlot) = File(dir, slot.fileName + ".name")

    /** Slot to size on disk, for every slot whose file is in place. */
    fun installed(): Map<ModelSlot, Long> {
        val found = LinkedHashMap<ModelSlot, Long>()
        for (slot in ModelSlot.entries) {
            val f = file(slot)
            if (f.isFile && f.length() > MIN_MODEL_BYTES) found[slot] = f.length()
        }
        return found
    }

    /** What the installed file was: the person's own file name, or the stock model's label. */
    fun sourceName(slot: ModelSlot): String? =
        runCatching { nameFile(slot).readText().trim() }.getOrNull()?.ifEmpty { null }

    fun setSourceName(slot: ModelSlot, name: String) {
        runCatching { nameFile(slot).writeText(name) }
    }

    fun delete(slot: ModelSlot) {
        file(slot).delete()
        partFile(slot).delete()
        nameFile(slot).delete()
    }

    /**
     * Tidies what an older version left: the Gemma 3 1B and Gemma 4 E2B downloads (and their partial files) are deleted,
     * since the app no longer uses them, and a file the person imported themselves becomes the chat model if that slot
     * is empty. Safe to run every time.
     */
    fun migrateLegacy() {
        if (!dir.isDirectory) return
        for (name in LEGACY_DELETE) File(dir, name).delete()
        val imported = File(dir, LEGACY_IMPORTED)
        if (imported.isFile) {
            if (!file(ModelSlot.CHAT).isFile && imported.renameTo(file(ModelSlot.CHAT))) {
                runCatching {
                    val old = File(dir, LEGACY_IMPORTED_NAME)
                    if (old.isFile) setSourceName(ModelSlot.CHAT, old.readText().trim())
                }
            } else {
                imported.delete()
            }
        }
        File(dir, LEGACY_IMPORTED_NAME).delete()
    }

    companion object {
        const val MIN_MODEL_BYTES = 1L * 1024 * 1024
        private const val LEGACY_IMPORTED = "imported.litertlm"
        private const val LEGACY_IMPORTED_NAME = "imported.name"
        private val LEGACY_DELETE = listOf(
            "gemma-4-E2B-it.litertlm", "gemma-4-E2B-it.litertlm.part",
            "gemma3-1b-it-int4.litertlm", "gemma3-1b-it-int4.litertlm.part",
            "imported.litertlm.part",
        )
    }
}
