package com.tftass.app.vision

import android.content.Context
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * Installs a classifier sent by Claude Code: downloads the model and labels over HTTPS, checks both
 * SHA-256 hashes (they arrive inside the HMAC-signed command, so a tampered file is rejected), then
 * swaps the files in atomically.
 */
object ModelInstaller {
    private const val MAX_BYTES = 40L shl 20

    fun install(ctx: Context, modelUrl: String, modelSha: String, labelsUrl: String, labelsSha: String, version: String) {
        require(modelUrl.startsWith("https://") && labelsUrl.startsWith("https://")) { "only https URLs are accepted" }
        val dir = UnitClassifier.dir(ctx)
        val tmpModel = File(dir, "unit.tflite.part")
        val tmpLabels = File(dir, "labels.txt.part")
        try {
            download(modelUrl, tmpModel, modelSha)
            download(labelsUrl, tmpLabels, labelsSha)
            check(tmpModel.renameTo(UnitClassifier.modelFile(ctx))) { "cannot move model into place" }
            check(tmpLabels.renameTo(UnitClassifier.labelsFile(ctx))) { "cannot move labels into place" }
            UnitClassifier.versionFile(ctx).writeText(version)
        } finally {
            tmpModel.delete(); tmpLabels.delete()
        }
    }

    private fun download(url: String, out: File, expectedSha: String) {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 20_000; c.readTimeout = 60_000
            c.instanceFollowRedirects = true
            c.setRequestProperty("User-Agent", "tft-assistant")
            check(c.responseCode == 200) { "HTTP ${c.responseCode} for $url" }
            val md = MessageDigest.getInstance("SHA-256")
            var total = 0L
            c.inputStream.use { input ->
                out.outputStream().use { o ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        total += n
                        check(total <= MAX_BYTES) { "file larger than ${MAX_BYTES shr 20} MB" }
                        md.update(buf, 0, n)
                        o.write(buf, 0, n)
                    }
                }
            }
            val sha = md.digest().joinToString("") { "%02x".format(it) }
            check(sha.equals(expectedSha.trim(), ignoreCase = true)) { "SHA-256 mismatch for $url" }
        } finally {
            c.disconnect()
        }
    }
}
