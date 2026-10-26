package com.studyplanner.app.cloud

import android.util.Base64
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * Minimal WebDAV client over HTTP(S) using basic auth — enough to PUT, GET and
 * DELETE encrypted recordings. Works against Nextcloud, many NAS boxes, and any
 * plain WebDAV server. No external HTTP library needed.
 */
class WebDavBackend(private val config: CloudConfig) : CloudBackend {

    private val base = config.baseUrl.trimEnd('/')

    private fun open(remoteName: String, method: String): HttpURLConnection {
        val url = URL("$base/$remoteName")
        return (url.openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 15_000
            readTimeout = 30_000
            val creds = "${config.username}:${config.password}"
            val token = Base64.encodeToString(creds.toByteArray(), Base64.NO_WRAP)
            setRequestProperty("Authorization", "Basic $token")
        }
    }

    override fun upload(remoteName: String, file: File): String {
        val conn = open(remoteName, "PUT").apply {
            doOutput = true
            setFixedLengthStreamingMode(file.length())
            setRequestProperty("Content-Type", "application/octet-stream")
        }
        conn.outputStream.use { out -> file.inputStream().use { it.copyTo(out) } }
        checkOk(conn.responseCode, "upload", setOf(200, 201, 204))
        conn.disconnect()
        return remoteName
    }

    override fun download(remoteName: String, out: File) {
        val conn = open(remoteName, "GET")
        checkOk(conn.responseCode, "download", setOf(200))
        conn.inputStream.use { input -> out.outputStream().use { input.copyTo(it) } }
        conn.disconnect()
    }

    override fun delete(remoteName: String) {
        val conn = open(remoteName, "DELETE")
        val code = conn.responseCode
        conn.disconnect()
        // 404/410 mean it's already gone, which is fine.
        if (code !in setOf(200, 204, 404, 410)) {
            throw IllegalStateException("WebDAV delete failed: HTTP $code")
        }
    }

    override fun test(): Boolean = try {
        // PROPFIND with depth 0 on the base folder checks URL + auth without writing.
        val conn = (URL("$base/").openConnection() as HttpURLConnection).apply {
            requestMethod = "PROPFIND"
            setRequestProperty("Depth", "0")
            connectTimeout = 15_000
            readTimeout = 15_000
            val token = Base64.encodeToString("${config.username}:${config.password}".toByteArray(), Base64.NO_WRAP)
            setRequestProperty("Authorization", "Basic $token")
        }
        val code = conn.responseCode
        conn.disconnect()
        code in 200..299 || code == 207 // 207 Multi-Status is the normal WebDAV success
    } catch (e: Exception) {
        false
    }

    private fun checkOk(code: Int, what: String, ok: Set<Int>) {
        if (code !in ok) throw IllegalStateException("WebDAV $what failed: HTTP $code")
    }
}
