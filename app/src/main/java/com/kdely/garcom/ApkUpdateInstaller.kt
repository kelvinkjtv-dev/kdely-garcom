package com.kdely.garcom

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

object ApkUpdateInstaller {
    fun canInstallPackages(context: Context): Boolean =
        context.packageManager.canRequestPackageInstalls()

    fun openInstallPermissionSettings(context: Context) {
        val intent = Intent(
            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
            Uri.parse("package:${context.packageName}")
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
    }

    /** APK ja baixado e valido para esta versao, se existir. */
    fun cachedApk(context: Context, versionCode: Long): File? {
        val apk = File(File(context.cacheDir, "updates"), "kdely-garcom-$versionCode.apk")
        return apk.takeIf { it.isFile && it.length() > 0L && isValidUpdate(context, it, versionCode) }
    }

    /**
     * Baixa o APK reportando progresso (bytes baixados, total; total <= 0 se o
     * servidor nao informar o tamanho). Nao abre o instalador: quem chama decide
     * quando mostrar o prompt, para a tela nunca ficar branca/sem retorno.
     */
    suspend fun download(
        context: Context,
        update: AppUpdate,
        onProgress: (downloaded: Long, total: Long) -> Unit = { _, _ -> }
    ): File = withContext(Dispatchers.IO) {
        cachedApk(context, update.versionCode)?.let { cached ->
            withContext(Dispatchers.Main) { onProgress(cached.length(), cached.length()) }
            return@withContext cached
        }

        val updateDir = File(context.cacheDir, "updates").apply { mkdirs() }
        val apk = File(updateDir, "kdely-garcom-${update.versionCode}.apk")
        val partial = File(updateDir, "${apk.name}.part")
        runCatching { partial.delete() }

        val connection = (URL(update.downloadUrl).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 20_000
            readTimeout = 60_000
            instanceFollowRedirects = true
        }

        try {
            val code = connection.responseCode
            check(code in 200..299) { "Não foi possível baixar a atualização ($code)." }
            val total = connection.contentLengthLong
            var downloaded = 0L
            var lastReported = -1L
            connection.inputStream.use { input ->
                partial.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        output.write(buffer, 0, read)
                        downloaded += read
                        if (downloaded - lastReported >= 128 * 1024 || downloaded == total) {
                            lastReported = downloaded
                            val snapshot = downloaded
                            withContext(Dispatchers.Main) { onProgress(snapshot, total) }
                        }
                    }
                }
            }
            check(partial.length() > 0L) { "O arquivo de atualização recebido está vazio." }
            check(isValidUpdate(context, partial, update.versionCode)) {
                "O arquivo baixado não é uma atualização válida do Kdely Garçom."
            }
            if (apk.exists()) apk.delete()
            check(partial.renameTo(apk)) { "Não foi possível preparar o APK para instalação." }
            withContext(Dispatchers.Main) { onProgress(apk.length(), apk.length()) }
            apk
        } finally {
            connection.disconnect()
            runCatching { if (partial.exists()) partial.delete() }
        }
    }

    /** Abre o instalador do Android para o APK ja baixado. */
    fun install(context: Context, apk: File) {
        val apkUri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            apk
        )
        val installIntent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(apkUri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(installIntent)
    }

    suspend fun downloadAndInstall(context: Context, update: AppUpdate) {
        install(context, download(context, update))
    }

    @Suppress("DEPRECATION")
    private fun isValidUpdate(context: Context, file: File, expectedVersionCode: Long): Boolean {
        val info = runCatching {
            context.packageManager.getPackageArchiveInfo(file.absolutePath, 0)
        }.getOrNull() ?: return false
        if (info.packageName != context.packageName) return false
        val archiveVersion = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            info.longVersionCode
        } else {
            info.versionCode.toLong()
        }
        return archiveVersion >= expectedVersionCode
    }
}
