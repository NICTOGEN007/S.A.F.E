package com.studyplanner.app.cloud

import java.io.File

/**
 * A place to store already-encrypted recording files. Implementations never see
 * plaintext — the files handed to them are ciphertext.
 */
interface CloudBackend {
    /** Uploads [file] under [remoteName] (may include folders); returns the cloud id. */
    fun upload(remoteName: String, file: File): String

    /** Downloads [remoteName] into [out]. */
    fun download(remoteName: String, out: File)

    /** Deletes [remoteName]; ignores "already gone". */
    fun delete(remoteName: String)

    /** Removes [folder] if it no longer holds anything. Best effort. */
    fun deleteFolderIfEmpty(folder: String)

    /** Quick reachability/auth check for the settings screen. */
    fun test(): Boolean

    companion object {
        fun from(config: CloudConfig): CloudBackend? = when (config.type) {
            CloudType.NONE -> null
            CloudType.WEBDAV -> WebDavBackend(config)
        }
    }
}
