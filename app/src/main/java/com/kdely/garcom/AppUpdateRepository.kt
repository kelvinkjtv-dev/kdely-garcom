package com.kdely.garcom

import android.content.Context
import android.net.Uri
import android.os.Build
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import java.io.BufferedReader
import java.net.HttpURLConnection
import java.net.URL

data class AppUpdate(
    val versionCode: Long,
    val versionName: String,
    val downloadUrl: String,
    val mandatory: Boolean,
    val notes: String?
)

sealed interface UpdateCheckState {
    data object Idle : UpdateCheckState
    data object Checking : UpdateCheckState
    data object Latest : UpdateCheckState
    data class Available(val update: AppUpdate) : UpdateCheckState
    data class Error(val message: String) : UpdateCheckState
}

/** Consulta somente a versão publicada para o aplicativo garçom. */
class AppUpdateRepository {
    private val baseUrl get() = BuildConfig.SUPABASE_URL
        .trim()
        .trimEnd('/')
        .removeSuffix("/rest/v1")
        .removeSuffix("/auth/v1")
    private val apiKey get() = BuildConfig.SUPABASE_PUBLISHABLE_KEY

    suspend fun checkForUpdate(context: Context): AppUpdate? = withContext(Dispatchers.IO) {
        check(baseUrl.isNotBlank() && apiKey.isNotBlank()) {
            "A conexão do Kdely ainda não foi configurada."
        }
        val endpoint = "$baseUrl/rest/v1/application_releases?app_id=eq.kdely-garcom&select=version_code,version_name,apk_url,mandatory,notes&limit=1"
        val connection = (URL(endpoint).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            setRequestProperty("apikey", apiKey)
            setRequestProperty("Authorization", "Bearer $apiKey")
            setRequestProperty("Accept", "application/json")
            connectTimeout = 15_000
            readTimeout = 20_000
        }
        val code = connection.responseCode
        val stream = if (code in 200..299) connection.inputStream else connection.errorStream
        val response = stream?.bufferedReader()?.use(BufferedReader::readText).orEmpty()
        check(code in 200..299) {
            if (code == 404) "O serviço de atualizações ainda não foi publicado."
            else "Não foi possível verificar atualizações ($code)."
        }

        val release = JSONArray(response).optJSONObject(0) ?: return@withContext null
        val versionCode = release.optLong("version_code")
        val rawApkUrl = release.optString("apk_url")
        if (rawApkUrl.isBlank() || versionCode <= installedVersionCode(context)) return@withContext null

        AppUpdate(
            versionCode = versionCode,
            versionName = release.optString("version_name"),
            downloadUrl = "kdely-garcom-update://install?version_code=$versionCode&apk=${Uri.encode(rawApkUrl)}",
            mandatory = release.optBoolean("mandatory", false),
            notes = release.optString("notes").takeUnless { it.isBlank() || it == "null" }
        )
    }

    @Suppress("DEPRECATION")
    private fun installedVersionCode(context: Context): Long {
        val packageInfo = context.packageManager.getPackageInfo(context.packageName, 0)
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) packageInfo.longVersionCode else packageInfo.versionCode.toLong()
    }
}
