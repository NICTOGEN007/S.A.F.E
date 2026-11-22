package com.studyplanner.app.vault

import com.studyplanner.app.data.VaultItem
import org.junit.Assert.assertEquals
import org.junit.Test

class VaultKindsTest {

    private fun item(id: Long, name: String, mime: String, size: Long = 1, addedAt: Long = id) =
        VaultItem(id = id, name = name, mimeType = mime, isImage = mime.startsWith("image/"), encPath = "/v$id.enc", sizeBytes = size, addedAt = addedAt)

    private val photo = item(1, "Photo 2026-11-22 02.00.28.jpg", "image/jpeg", size = 40_000, addedAt = 300)
    private val clip = item(2, "holiday.MP4", "application/octet-stream", size = 9_000_000, addedAt = 100)
    private val pdf = item(3, "notes.pdf", "application/pdf", size = 120_000, addedAt = 200)
    private val png = item(4, "Diagram.png", "image/png", size = 5_000, addedAt = 400)
    private val note = item(5, "Note 2026-11-22 10.00.00.txt", VaultKinds.NOTE_MIME, size = 300, addedAt = 50)
    private val all = listOf(photo, clip, pdf, png, note)

    @Test fun kindsComeFromTheMimeTypeOrElseTheExtension() {
        assertEquals(VaultKind.Image, VaultKinds.kindOf("image/heic", "x"))
        assertEquals(VaultKind.Video, VaultKinds.kindOf("video/mp4", "x"))
        assertEquals(VaultKind.Video, VaultKinds.kindOf(clip)) // vague MIME, told apart by ".MP4"
        assertEquals(VaultKind.Image, VaultKinds.kindOf("application/octet-stream", "scan.JPEG"))
        assertEquals(VaultKind.File, VaultKinds.kindOf(pdf))
        assertEquals(VaultKind.File, VaultKinds.kindOf("application/octet-stream", "README"))
        assertEquals(VaultKind.Note, VaultKinds.kindOf(note))
        assertEquals(VaultKind.File, VaultKinds.kindOf("text/plain", "imported.txt")) // only notes written in the vault
    }

    @Test fun extensionsAreLowerCaseAndOptional() {
        assertEquals("pdf", VaultKinds.extensionOf("Notes.PDF"))
        assertEquals("gz", VaultKinds.extensionOf("backup.tar.gz"))
        assertEquals("", VaultKinds.extensionOf("README"))
        assertEquals("", VaultKinds.extensionOf(".hidden"))
        assertEquals("", VaultKinds.extensionOf("trailing."))
    }

    @Test fun filtersShowOneKindAndCountsMatch() {
        assertEquals(listOf(png, photo), VaultKinds.arrange(all, VaultFilter.Images, VaultSort.Newest))
        assertEquals(listOf(clip), VaultKinds.arrange(all, VaultFilter.Videos, VaultSort.Newest))
        assertEquals(listOf(pdf), VaultKinds.arrange(all, VaultFilter.Files, VaultSort.Newest))
        assertEquals(listOf(note), VaultKinds.arrange(all, VaultFilter.Notes, VaultSort.Newest))
        assertEquals(
            mapOf(VaultFilter.All to 5, VaultFilter.Images to 2, VaultFilter.Videos to 1, VaultFilter.Notes to 1, VaultFilter.Files to 1),
            VaultKinds.counts(all),
        )
        assertEquals(0, VaultKinds.counts(emptyList())[VaultFilter.Images])
    }

    @Test fun sortOrders() {
        val four = listOf(photo, clip, pdf, png)
        assertEquals(listOf(png, photo, pdf, clip), VaultKinds.arrange(four, VaultFilter.All, VaultSort.Newest))
        assertEquals(listOf(clip, pdf, photo, png), VaultKinds.arrange(four, VaultFilter.All, VaultSort.Oldest))
        assertEquals(listOf(png, clip, pdf, photo), VaultKinds.arrange(four, VaultFilter.All, VaultSort.Name)) // case-insensitive
        assertEquals(listOf(clip, pdf, photo, png), VaultKinds.arrange(four, VaultFilter.All, VaultSort.Largest))
    }

    @Test fun namesCarryTheTimeButNeverANotesTitle() {
        val utc = java.time.ZoneOffset.UTC
        val at = java.time.Instant.parse("2026-11-22T14:03:12Z").toEpochMilli()
        assertEquals("Photo 2026-11-22 14.03.12.jpg", VaultFileStore.photoName(at, utc))
        assertEquals("Video 2026-11-22 14.03.12.mp4", VaultFileStore.videoName(at, utc))
        assertEquals("Note 2026-11-22 14.03.12.txt", VaultFileStore.noteName(at, utc))
        assertEquals("Intruder 2026-11-22 14.03.12.jpg", VaultFileStore.timedName("Intruder", at, "jpg", utc))
    }

    @Test fun aVideoMayUseAThirdOfFreeMemoryWithinBounds() {
        val mb = 1024L * 1024
        assertEquals(1000 * mb, VideoBuffer.limitFor(3000 * mb))
        assertEquals(64 * mb, VideoBuffer.limitFor(90 * mb)) // nearly out of memory: still a short clip
        assertEquals(1024 * mb, VideoBuffer.limitFor(12_000 * mb)) // never more than 1 GB
    }

    @Test fun thumbnailsShrinkToFitButNeverGrow() {
        assertEquals(320 to 240, VaultFileStore.fitSize(4032, 3024, 320))
        assertEquals(240 to 320, VaultFileStore.fitSize(3024, 4032, 320))
        assertEquals(64 to 48, VaultFileStore.fitSize(64, 48, 320))
        assertEquals(320 to 1, VaultFileStore.fitSize(10_000, 10, 320)) // a sliver still has a pixel
    }
}
