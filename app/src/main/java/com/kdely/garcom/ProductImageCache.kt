package com.kdely.garcom

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.Executors

// Cache de fotos dos produtos sem dependência nova (sem Coil/Glide):
// memória (LruCache) + disco persistente em filesDir/product-images.
// A foto original do Storage pode ser grande, então o decode é reduzido
// para no máximo 320px — é thumbnail de lista, não precisa de mais.
// load()/prefetch() são bloqueantes: chamar sempre em Dispatchers.IO.
object ProductImageCache {
    private const val MAX_DIM = 320
    private const val MAX_DISK_BYTES = 80L * 1024 * 1024

    private val memory = object : LruCache<String, Bitmap>(16 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }

    private fun dir(ctx: Context): File =
        File(ctx.filesDir, "product-images").apply { mkdirs() }

    private fun fileFor(ctx: Context, url: String): File {
        val hash = MessageDigest.getInstance("SHA-256")
            .digest(url.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
        return File(dir(ctx), "$hash.img")
    }

    fun cached(ctx: Context, url: String): Bitmap? = memory.get(url)

    fun load(ctx: Context, url: String): Bitmap? {
        memory.get(url)?.let { return it }
        val file = fileFor(ctx, url)
        if (!file.exists() || file.length() == 0L) {
            if (!download(url, file)) return null
            prune(ctx)
        }
        val bitmap = decodeSampled(file) ?: run {
            // Arquivo corrompido/não-imagem: apaga para tentar de novo depois.
            file.delete()
            return null
        }
        memory.put(url, bitmap)
        return bitmap
    }

    // Baixa em segundo plano as fotos que ainda não estão em disco, para a
    // lista da mesa já abrir com foto. Não decodifica nada aqui.
    fun prefetch(ctx: Context, urls: List<String>) {
        val missing = urls.distinct().filter { url ->
            val f = fileFor(ctx, url)
            !f.exists() || f.length() == 0L
        }
        if (missing.isEmpty()) return
        val pool = Executors.newFixedThreadPool(4)
        try {
            val futures = missing.map { url ->
                pool.submit<Boolean> { download(url, fileFor(ctx, url)) }
            }
            futures.forEach { try { it.get() } catch (e: Exception) { } }
        } finally {
            pool.shutdown()
        }
        prune(ctx)
    }

    private fun download(url: String, target: File): Boolean {
        val tmp = File(target.parentFile, target.name + ".tmp-${Thread.currentThread().id}")
        return try {
            val conn = URL(url).openConnection() as HttpURLConnection
            conn.connectTimeout = 8000
            conn.readTimeout = 12000
            conn.instanceFollowRedirects = true
            if (conn.responseCode !in 200..299) {
                conn.disconnect()
                return false
            }
            conn.inputStream.use { input ->
                tmp.outputStream().use { output -> input.copyTo(output) }
            }
            conn.disconnect()
            if (tmp.length() == 0L) {
                tmp.delete()
                return false
            }
            if (!tmp.renameTo(target)) {
                tmp.copyTo(target, overwrite = true)
                tmp.delete()
            }
            true
        } catch (e: Exception) {
            try { tmp.delete() } catch (ignored: Exception) { }
            false
        }
    }

    private fun decodeSampled(file: File): Bitmap? = try {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            null
        } else {
            var sample = 1
            while (bounds.outWidth / (sample * 2) >= MAX_DIM &&
                bounds.outHeight / (sample * 2) >= MAX_DIM
            ) {
                sample *= 2
            }
            BitmapFactory.decodeFile(
                file.absolutePath,
                BitmapFactory.Options().apply { inSampleSize = sample },
            )
        }
    } catch (e: Exception) {
        null
    }

    private fun prune(ctx: Context) {
        try {
            val files = dir(ctx).listFiles()?.filter { it.isFile } ?: return
            var total = files.sumOf { it.length() }
            if (total <= MAX_DISK_BYTES) return
            for (f in files.sortedBy { it.lastModified() }) {
                if (total <= MAX_DISK_BYTES) break
                total -= f.length()
                f.delete()
            }
        } catch (e: Exception) { }
    }
}
