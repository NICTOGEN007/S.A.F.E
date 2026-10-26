package com.studyplanner.app.cloud

import okhttp3.Credentials
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.MediaType.Companion.toMediaType
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Minimal WebDAV client over HTTP(S) with basic auth: PUT/GET/DELETE files and
 * MKCOL day folders. Works against Nextcloud, many NAS boxes and any plain
 * WebDAV server. Uses OkHttp because Android's built-in HttpURLConnection
 * rejects the WebDAV verbs (PROPFIND, MKCOL).
 *
 * Remote names may contain `/` (e.g. `2026-10-27/090000.enc`); the folders on
 * the way are created on demand.
 */
class WebDavBackend(private val config: CloudConfig) : CloudBackend {

    private val base = config.baseUrl.trimEnd('/')
    private val auth = Credentials.basic(config.username, config.password)
    private val octet = "application/octet-stream".toMediaType()

    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .build()

    private fun request(path: String) =
        Request.Builder().url(if (path.isEmpty()) "$base/" else "$base/$path").header("Authorization", auth)

    override fun upload(remoteName: String, file: File): String {
        val folder = remoteName.substringBeforeLast('/', "")
        if (folder.isNotEmpty()) ensureFolder(folder)
        val req = request(remoteName).put(file.asRequestBody(octet)).build()
        client.newCall(req).execute().use { check(it.code in setOf(200, 201, 204)) { "WebDAV upload failed: HTTP ${it.code}" } }
        return remoteName
    }

    override fun download(remoteName: String, out: File) {
        client.newCall(request(remoteName).get().build()).execute().use { resp ->
            check(resp.isSuccessful) { "WebDAV download failed: HTTP ${resp.code}" }
            resp.body!!.byteStream().use { input -> out.outputStream().use { input.copyTo(it) } }
        }
    }

    override fun delete(remoteName: String) {
        client.newCall(request(remoteName).delete().build()).execute().use {
            // 404/410 mean it's already gone, which is fine.
            check(it.code in setOf(200, 204, 404, 410)) { "WebDAV delete failed: HTTP ${it.code}" }
        }
    }

    override fun deleteFolderIfEmpty(folder: String) {
        val propfind = request("$folder/").method("PROPFIND", "".toRequestBody()).header("Depth", "1").build()
        val empty = client.newCall(propfind).execute().use { resp ->
            if (resp.code == 404) return
            if (resp.code != 207) return
            // One <response> for the folder itself; any more means it still holds something.
            Regex("<[^>]*response[ >]", RegexOption.IGNORE_CASE).findAll(resp.body!!.string()).count() <= 1
        }
        if (empty) client.newCall(request("$folder/").delete().build()).execute().close()
    }

    override fun test(): Boolean = try {
        // PROPFIND depth 0 on the base folder checks URL + auth without writing.
        val req = request("").method("PROPFIND", "".toRequestBody()).header("Depth", "0").build()
        client.newCall(req).execute().use { it.code in 200..299 || it.code == 207 }
    } catch (e: Exception) {
        false
    }

    /** Creates each missing folder along [folder] (MKCOL; 405 means it exists). */
    private fun ensureFolder(folder: String) {
        var path = ""
        for (part in folder.split('/').filter { it.isNotEmpty() }) {
            path = if (path.isEmpty()) part else "$path/$part"
            val req = request("$path/").method("MKCOL", null).build()
            client.newCall(req).execute().use {
                check(it.code in setOf(200, 201, 204, 301, 405)) { "WebDAV folder create failed: HTTP ${it.code}" }
            }
        }
    }
}
