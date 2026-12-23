package com.ozel.geminiasistan

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.ZipInputStream

object ModelDownloader {
    const val MODEL_URL = "https://alphacephei.com/vosk/models/vosk-model-small-tr-0.3.zip"
    const val MODEL_DIR_NAME = "vosk-model-small-tr-0.3"

    fun getModelDir(context: Context): File = File(context.filesDir, MODEL_DIR_NAME)

    fun isModelReady(context: Context): Boolean {
        val dir = getModelDir(context)
        return isModelRoot(dir)
    }

    // Vosk modelleri iki düzende gelir: am/ + conf/ klasörlü ya da düz (final.mdl kökte)
    private fun isModelRoot(dir: File): Boolean =
        (File(dir, "am/final.mdl").isFile && File(dir, "conf").isDirectory) ||
            (File(dir, "final.mdl").isFile && File(dir, "mfcc.conf").isFile)

    suspend fun downloadAndExtract(
        context: Context,
        onProgress: (percent: Int, message: String) -> Unit
    ): Result<File> = withContext(Dispatchers.IO) {
        val zipFile = File(context.cacheDir, "vosk_tr_download.zip")
        val tmpDir = File(context.filesDir, "vosk_tr_tmp")
        val targetDir = getModelDir(context)

        try {
            if (tmpDir.exists()) tmpDir.deleteRecursively()
            if (zipFile.exists()) zipFile.delete()

            withContext(Dispatchers.Main) {
                onProgress(0, "Sunucuya bağlanılıyor...")
            }

            val conn = openWithRedirects(MODEL_URL)
            val totalBytes = conn.contentLengthLong
            var downloaded = 0L
            var lastReported = -1

            conn.inputStream.use { rawIn ->
                BufferedInputStream(rawIn).use { input ->
                    FileOutputStream(zipFile).use { output ->
                        val buffer = ByteArray(16 * 1024)
                        while (true) {
                            val read = input.read(buffer)
                            if (read <= 0) break
                            output.write(buffer, 0, read)
                            downloaded += read
                            val pct = if (totalBytes > 0) {
                                ((downloaded * 80L) / totalBytes).toInt().coerceIn(0, 80)
                            } else {
                                ((downloaded / (1024 * 512)).toInt()).coerceIn(0, 75)
                            }
                            if (pct != lastReported) {
                                lastReported = pct
                                val mb = downloaded / (1024f * 1024f)
                                val msg = if (totalBytes > 0) {
                                    "İndiriliyor: %.1f / %.1f MB".format(mb, totalBytes / (1024f * 1024f))
                                } else {
                                    "İndiriliyor: %.1f MB".format(mb)
                                }
                                withContext(Dispatchers.Main) {
                                    onProgress(pct, msg)
                                }
                            }
                        }
                    }
                }
            }
            conn.disconnect()

            withContext(Dispatchers.Main) {
                onProgress(85, "Model dosyaları çıkarılıyor...")
            }

            tmpDir.mkdirs()
            val tmpCanonical = tmpDir.canonicalPath + File.separator

            ZipInputStream(BufferedInputStream(FileInputStream(zipFile))).use { zis ->
                val buffer = ByteArray(16 * 1024)
                while (true) {
                    val entry = zis.nextEntry ?: break
                    val outFile = File(tmpDir, entry.name)
                    val outCanonical = outFile.canonicalPath
                    if (!outCanonical.startsWith(tmpCanonical)) {
                        throw IOException("Güvenli olmayan arşiv yolu: ${entry.name}")
                    }
                    if (entry.isDirectory) {
                        outFile.mkdirs()
                    } else {
                        outFile.parentFile?.mkdirs()
                        BufferedOutputStream(FileOutputStream(outFile)).use { bos ->
                            while (true) {
                                val count = zis.read(buffer)
                                if (count <= 0) break
                                bos.write(buffer, 0, count)
                            }
                        }
                    }
                    zis.closeEntry()
                }
            }

            val extractedRoot = tmpDir.walkTopDown().maxDepth(2)
                .firstOrNull { it.isDirectory && isModelRoot(it) }
                ?: throw IOException("Arşiv içinde geçerli Vosk Türkçe model klasörü bulunamadı.")

            if (targetDir.exists()) targetDir.deleteRecursively()
            if (!extractedRoot.renameTo(targetDir)) {
                extractedRoot.copyRecursively(targetDir, overwrite = true)
            }

            zipFile.delete()
            if (tmpDir.exists()) tmpDir.deleteRecursively()

            if (!isModelReady(context)) {
                throw IOException("Model çıkarıldı ancak beklenen dosyalar eksik.")
            }

            withContext(Dispatchers.Main) {
                onProgress(100, "Model hazır (Çevrimdışı).")
            }
            Result.success(targetDir)
        } catch (e: Exception) {
            zipFile.delete()
            if (tmpDir.exists()) tmpDir.deleteRecursively()
            Result.failure(e)
        }
    }

    private fun openWithRedirects(startUrl: String, maxRedirects: Int = 5): HttpURLConnection {
        var currentUrl = startUrl
        repeat(maxRedirects) {
            val conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                connectTimeout = 20_000
                readTimeout = 30_000
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", "OzelGeminiAsistan/2.0")
            }
            val code = conn.responseCode
            if (code in 300..399) {
                val loc = conn.getHeaderField("Location")
                conn.disconnect()
                if (loc.isNullOrBlank()) throw IOException("Geçersiz yönlendirme (HTTP $code)")
                currentUrl = URL(URL(currentUrl), loc).toString()
            } else if (code in 200..299) {
                return conn
            } else {
                conn.disconnect()
                throw IOException("İndirme hatası: HTTP $code")
            }
        }
        throw IOException("Çok fazla yönlendirme.")
    }
}
