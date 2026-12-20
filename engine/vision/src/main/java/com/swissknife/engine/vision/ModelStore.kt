package com.swissknife.engine.vision

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import kotlin.coroutines.coroutineContext

/** A model file published on a GitHub release. Size and SHA-256 come from tools/convert_model.py. */
data class ModelFile(val name: String, val url: String, val bytes: Long, val sha256: String)

class ChecksumMismatchException(val file: String, expected: String, actual: String) :
    IOException("$file failed its checksum check (expected $expected, got $actual)")

/**
 * Downloads model files on first use and keeps them in [dir]. A file counts as installed only
 * once its SHA-256 matched, which is recorded next to it as `<name>.sha256`.
 * Models are data (weights), not executable code, so this is allowed in the Play build.
 */
class ModelStore(
    private val dir: File,
    private val open: (String) -> InputStream = ::openUrl,
) {
    fun file(model: ModelFile) = File(dir, model.name)

    private fun marker(model: ModelFile) = File(dir, model.name + ".sha256")

    fun isInstalled(model: ModelFile): Boolean =
        file(model).length() == model.bytes &&
            marker(model).takeIf { it.exists() }?.readText()?.trim() == model.sha256

    fun allInstalled(models: List<ModelFile>) = models.all(::isInstalled)

    /** Bytes still to download for [models]. */
    fun missingBytes(models: List<ModelFile>) = models.filterNot(::isInstalled).sumOf { it.bytes }

    fun installedBytes(models: List<ModelFile>) = models.filter(::isInstalled).sumOf { it.bytes }

    fun delete(models: List<ModelFile>) {
        for (m in models) { marker(m).delete(); file(m).delete(); File(dir, m.name + ".part").delete() }
    }

    /**
     * Downloads every missing file, reporting overall progress (bytes done, bytes total).
     * Verifies size and SHA-256 before the file is moved into place; a bad file is discarded.
     */
    suspend fun download(models: List<ModelFile>, onProgress: (done: Long, total: Long) -> Unit = { _, _ -> }) =
        withContext(Dispatchers.IO) {
            dir.mkdirs()
            val todo = models.filterNot(::isInstalled)
            val total = todo.sumOf { it.bytes }
            var done = 0L
            onProgress(0, total)
            for (m in todo) {
                val part = File(dir, m.name + ".part")
                val digest = MessageDigest.getInstance("SHA-256")
                var got = 0L
                try {
                    open(m.url).use { input ->
                        part.outputStream().use { out ->
                            val buf = ByteArray(64 * 1024)
                            while (true) {
                                coroutineContext.ensureActive()
                                val n = input.read(buf)
                                if (n < 0) break
                                out.write(buf, 0, n)
                                digest.update(buf, 0, n)
                                got += n
                                if (got > m.bytes) throw IOException("${m.name} is larger than expected (${m.bytes} bytes)")
                                onProgress(done + got, total)
                            }
                        }
                    }
                    val sha = digest.digest().toHex()
                    if (got != m.bytes) throw IOException("${m.name} download ended early ($got of ${m.bytes} bytes)")
                    if (sha != m.sha256) throw ChecksumMismatchException(m.name, m.sha256, sha)
                    val target = file(m)
                    target.delete()
                    if (!part.renameTo(target)) throw IOException("Couldn't move ${m.name} into place")
                    marker(m).writeText(sha)
                    done += m.bytes
                } finally {
                    part.delete()
                }
            }
            onProgress(total, total)
        }

    companion object {
        fun openUrl(url: String): InputStream {
            val conn = URL(url).openConnection()
            if (conn is HttpURLConnection) {
                conn.instanceFollowRedirects = true // GitHub release assets redirect to their CDN
                conn.connectTimeout = 15_000
                conn.readTimeout = 30_000
                val code = conn.responseCode
                if (code !in 200..299) throw IOException("HTTP $code for $url")
            }
            return conn.getInputStream()
        }

        fun ByteArray.toHex() = joinToString("") { "%02x".format(it) }
    }
}
