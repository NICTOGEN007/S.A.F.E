package com.studyplanner.app.vault

import com.studyplanner.app.data.VaultItem

/** What kind of file a vault item is, for the filter pills and how its tile is drawn. */
enum class VaultKind { Image, Video, Note, File }

/** The vault's filter pills. [All] shows everything; the others show one [VaultKind]. */
enum class VaultFilter(val label: String, val kind: VaultKind?) {
    All("All", null),
    Images("Images", VaultKind.Image),
    Videos("Videos", VaultKind.Video),
    Notes("Notes", VaultKind.Note),
    Files("Files", VaultKind.File),
}

enum class VaultSort(val label: String) { Newest("Newest first"), Oldest("Oldest first"), Name("Name"), Largest("Largest first") }

object VaultKinds {

    /** The MIME type of a note written in the vault, so it isn't mistaken for an imported .txt file. */
    const val NOTE_MIME = "text/x-safe-note"

    private val IMAGE_EXT = setOf("jpg", "jpeg", "png", "webp", "gif", "bmp", "heic", "heif")
    private val VIDEO_EXT = setOf("mp4", "m4v", "mkv", "webm", "3gp", "mov", "avi")

    /** By MIME type first; by extension when the picker gave a vague one (e.g. application/octet-stream). */
    fun kindOf(mimeType: String, name: String): VaultKind {
        val mime = mimeType.lowercase()
        return when {
            mime == NOTE_MIME -> VaultKind.Note
            mime.startsWith("image/") -> VaultKind.Image
            mime.startsWith("video/") -> VaultKind.Video
            extensionOf(name) in IMAGE_EXT -> VaultKind.Image
            extensionOf(name) in VIDEO_EXT -> VaultKind.Video
            else -> VaultKind.File
        }
    }

    fun kindOf(item: VaultItem): VaultKind = kindOf(item.mimeType, item.name)

    /** "pdf" for "Notes.PDF"; "" when there's no extension. */
    fun extensionOf(name: String): String {
        val dot = name.lastIndexOf('.')
        return if (dot <= 0 || dot == name.length - 1) "" else name.substring(dot + 1).lowercase()
    }

    /** The items [filter] lets through, in [sort] order. */
    fun arrange(items: List<VaultItem>, filter: VaultFilter, sort: VaultSort): List<VaultItem> {
        val shown = if (filter.kind == null) items else items.filter { kindOf(it) == filter.kind }
        return when (sort) {
            VaultSort.Newest -> shown.sortedByDescending { it.addedAt }
            VaultSort.Oldest -> shown.sortedBy { it.addedAt }
            VaultSort.Name -> shown.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name })
            VaultSort.Largest -> shown.sortedByDescending { it.sizeBytes }
        }
    }

    /** How many items each filter would show, for the counts on the pills. */
    fun counts(items: List<VaultItem>): Map<VaultFilter, Int> {
        val byKind = items.groupingBy { kindOf(it) }.eachCount()
        return VaultFilter.entries.associateWith { f -> if (f.kind == null) items.size else byKind[f.kind] ?: 0 }
    }
}
