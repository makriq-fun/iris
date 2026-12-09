package com.makriq.iris.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.core.content.FileProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream

data class ReleaseInfo(
    val tag: String,
    val version: String,
    val notes: String,
    val htmlUrl: String,
    val apkName: String,
    val apkSizeBytes: Long,
    val browserDownloadUrl: String,
    val apiAssetUrl: String,
)

sealed interface UpdateState {
    data object Idle : UpdateState
    data object Checking : UpdateState
    data class UpToDate(val currentVersion: String) : UpdateState
    data class Available(val release: ReleaseInfo) : UpdateState
    data class Downloading(
        val release: ReleaseInfo,
        val progress: Float,
        val downloadedBytes: Long,
        val totalBytes: Long,
    ) : UpdateState
    data class ReadyToInstall(val release: ReleaseInfo, val apkFile: File) : UpdateState
    data class NeedsInstallPermission(val release: ReleaseInfo, val apkFile: File) : UpdateState
    data class Error(val message: String, val authRequired: Boolean = false) : UpdateState
}

/**
 * In-app GitHub Releases updater for `makriq-fun/iris`.
 *
 * Works out of the box on public repos and also supports an optional Keystore-encrypted
 * GitHub PAT for private repositories (downloading via the GitHub Assets API with
 * `Accept: application/octet-stream`).
 */
class AppUpdater(
    private val context: Context,
    private val http: OkHttpClient,
    private val currentVersion: String,
    private val repoSlug: String = DEFAULT_REPO,
) {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val tokenStore = SecureStore(context, fileName = "github_token.bin")
    private val prefs = context.getSharedPreferences("iris_updater", Context.MODE_PRIVATE)
    private val updateDir = File(context.cacheDir, "updates").apply { mkdirs() }

    private val _state = MutableStateFlow<UpdateState>(UpdateState.Idle)
    val state: StateFlow<UpdateState> = _state.asStateFlow()

    private val _hasToken = MutableStateFlow(false)
    val hasToken: StateFlow<Boolean> = _hasToken.asStateFlow()

    suspend fun init() = withContext(Dispatchers.IO) {
        _hasToken.value = !tokenStore.read().isNullOrBlank()
    }

    suspend fun setGitHubToken(token: String?) = withContext(Dispatchers.IO) {
        val clean = token?.trim().orEmpty()
        if (clean.isEmpty()) {
            tokenStore.clear()
            _hasToken.value = false
        } else {
            tokenStore.write(clean)
            _hasToken.value = true
        }
    }

    suspend fun checkIfDue() {
        val last = prefs.getLong(KEY_LAST_CHECK, 0L)
        if (System.currentTimeMillis() - last < AUTO_CHECK_INTERVAL_MS) return
        checkForUpdates(silent = true)
    }

    suspend fun checkForUpdates(silent: Boolean = false) = withContext(Dispatchers.IO) {
        if (!silent) _state.value = UpdateState.Checking
        val token = tokenStore.read()?.takeIf { it.isNotBlank() }
        val request = Request.Builder()
            .url("https://api.github.com/repos/$repoSlug/releases/latest")
            .header("Accept", "application/vnd.github+json")
            .header("User-Agent", "Iris/$currentVersion (Android)")
            .apply { if (token != null) header("Authorization", "Bearer $token") }
            .build()

        val outcome = runCatching {
            http.newCall(request).execute().use { response ->
                when (response.code) {
                    200 -> parseRelease(response.body?.string().orEmpty())
                    401, 403, 404 -> throw AuthOrMissingReleaseException(response.code)
                    else -> throw IllegalStateException("GitHub HTTP ${response.code}")
                }
            }
        }

        prefs.edit().putLong(KEY_LAST_CHECK, System.currentTimeMillis()).apply()

        outcome.fold(
            onSuccess = { release ->
                if (release == null) {
                    if (!silent) _state.value = UpdateState.UpToDate(currentVersion)
                } else if (SemVer.isNewer(candidate = release.version, current = currentVersion)) {
                    _state.value = UpdateState.Available(release)
                } else {
                    if (!silent) _state.value = UpdateState.UpToDate(currentVersion)
                }
            },
            onFailure = { err ->
                if (err is CancellationException) throw err
                if (silent) return@fold
                when (err) {
                    is AuthOrMissingReleaseException -> _state.value = UpdateState.Error(
                        message = if (err.code == 404 && token == null) {
                            "Релиз не найден или репозиторий приватный — сделайте его публичным либо добавьте GitHub-токен."
                        } else if (err.code == 404) {
                            "Опубликованных релизов пока нет."
                        } else {
                            "Нет доступа к GitHub API (HTTP ${err.code}). Проверьте токен."
                        },
                        authRequired = err.code in setOf(401, 403, 404),
                    )

                    else -> _state.value = UpdateState.Error(
                        message = "Не удалось проверить обновления. Проверьте подключение к интернету.",
                    )
                }
            },
        )
    }

    suspend fun downloadAndInstall(release: ReleaseInfo) = withContext(Dispatchers.IO) {
        val target = File(updateDir, sanitizeFileName(release.apkName.ifBlank { "iris-${release.version}.apk" }))
        val part = File(updateDir, "${target.name}.part")
        // Clean up older APKs
        updateDir.listFiles()?.forEach { old ->
            if (old.name != target.name && old.name != part.name) runCatching { old.delete() }
        }

        val token = tokenStore.read()?.takeIf { it.isNotBlank() }
        val url = if (token != null && release.apiAssetUrl.isNotBlank()) {
            release.apiAssetUrl
        } else {
            release.browserDownloadUrl
        }
        if (url.isBlank()) {
            _state.value = UpdateState.Error("В релизе не найден APK-файл.")
            return@withContext
        }

        _state.value = UpdateState.Downloading(release, 0f, 0L, release.apkSizeBytes)

        val request = Request.Builder()
            .url(url)
            .header("User-Agent", "Iris/$currentVersion (Android)")
            .apply {
                if (token != null) {
                    header("Authorization", "Bearer $token")
                    header("Accept", "application/octet-stream")
                }
            }
            .build()

        val result = runCatching {
            http.newCall(request).execute().use { response ->
                if (!response.isSuccessful) error("HTTP ${response.code}")
                val body = response.body ?: error("Пустой ответ")
                val total = body.contentLength().takeIf { it > 0L } ?: release.apkSizeBytes
                var downloaded = 0L
                val buffer = ByteArray(16 * 1024)
                var lastEmitAt = 0L

                body.byteStream().use { input ->
                    FileOutputStream(part).use { output ->
                        while (true) {
                            val read = input.read(buffer)
                            if (read < 0) break
                            output.write(buffer, 0, read)
                            downloaded += read
                            val now = System.currentTimeMillis()
                            if (now - lastEmitAt >= 80L) {
                                lastEmitAt = now
                                val progress = if (total > 0L) {
                                    (downloaded.toFloat() / total.toFloat()).coerceIn(0f, 1f)
                                } else {
                                    0f
                                }
                                _state.value = UpdateState.Downloading(release, progress, downloaded, total)
                            }
                        }
                        output.flush()
                    }
                }
                if (target.exists()) target.delete()
                if (!part.renameTo(target)) {
                    target.writeBytes(part.readBytes())
                    part.delete()
                }
                target
            }
        }

        result.fold(
            onSuccess = { apk ->
                _state.value = UpdateState.ReadyToInstall(release, apk)
                launchInstaller(release, apk)
            },
            onFailure = { err ->
                runCatching { part.delete() }
                if (err is CancellationException) throw err
                _state.value = UpdateState.Error("Ошибка скачивания обновления: ${err.message ?: "сбой сети"}")
            },
        )
    }

    fun launchInstaller(release: ReleaseInfo, apkFile: File) {
        if (!apkFile.exists()) {
            _state.value = UpdateState.Available(release)
            return
        }
        if (!context.packageManager.canRequestPackageInstalls()) {
            _state.value = UpdateState.NeedsInstallPermission(release, apkFile)
            val permIntent = Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${context.packageName}"),
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            runCatching { context.startActivity(permIntent) }
            return
        }

        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            apkFile,
        )
        val installIntent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { context.startActivity(installIntent) }
            .onFailure {
                _state.value = UpdateState.Error("Не удалось открыть установщик Android.")
            }
    }

    /** Called on Activity resume after returning from "Install unknown apps" permission screen. */
    fun resumePendingInstallIfPermitted() {
        val current = _state.value as? UpdateState.NeedsInstallPermission ?: return
        if (context.packageManager.canRequestPackageInstalls()) {
            _state.value = UpdateState.ReadyToInstall(current.release, current.apkFile)
            launchInstaller(current.release, current.apkFile)
        }
    }

    fun dismissBanner() {
        if (_state.value is UpdateState.Available || _state.value is UpdateState.Error) {
            _state.value = UpdateState.Idle
        }
    }

    private fun parseRelease(raw: String): ReleaseInfo? {
        if (raw.isBlank()) return null
        val root = json.parseToJsonElement(raw).jsonObject
        val tag = root["tag_name"]?.jsonPrimitive?.content.orEmpty().trim()
        if (tag.isBlank()) return null
        val version = tag.removePrefix("v").removePrefix("V")
        val notes = root["body"]?.jsonPrimitive?.content.orEmpty().trim()
        val htmlUrl = root["html_url"]?.jsonPrimitive?.content.orEmpty()
        val assets = root["assets"]?.jsonArray.orEmpty().mapNotNull { runCatching { it.jsonObject }.getOrNull() }
        val apkAsset = assets.firstOrNull {
            it["name"]?.jsonPrimitive?.content.orEmpty().endsWith(".apk", ignoreCase = true)
        } ?: return null

        return ReleaseInfo(
            tag = tag,
            version = version,
            notes = notes,
            htmlUrl = htmlUrl,
            apkName = apkAsset["name"]?.jsonPrimitive?.content.orEmpty(),
            apkSizeBytes = apkAsset["size"]?.jsonPrimitive?.content?.toLongOrNull() ?: 0L,
            browserDownloadUrl = apkAsset["browser_download_url"]?.jsonPrimitive?.content.orEmpty(),
            apiAssetUrl = apkAsset["url"]?.jsonPrimitive?.content.orEmpty(),
        )
    }

    private fun sanitizeFileName(name: String): String =
        name.replace(Regex("[^a-zA-Z0-9._-]"), "_")

    private class AuthOrMissingReleaseException(val code: Int) : Exception("HTTP $code")

    private companion object {
        const val DEFAULT_REPO = "makriq-fun/iris"
        const val KEY_LAST_CHECK = "last_check_ms"
        const val AUTO_CHECK_INTERVAL_MS = 6L * 60 * 60 * 1_000
    }
}

object SemVer {
    fun isNewer(candidate: String, current: String): Boolean {
        val cParts = parse(candidate)
        val curParts = parse(current)
        val maxLen = maxOf(cParts.size, curParts.size)
        for (i in 0 until maxLen) {
            val a = cParts.getOrElse(i) { 0 }
            val b = curParts.getOrElse(i) { 0 }
            if (a != b) return a > b
        }
        return false
    }

    private fun parse(raw: String): List<Int> =
        raw.trim()
            .removePrefix("v")
            .removePrefix("V")
            .substringBefore('-')
            .substringBefore('+')
            .split('.')
            .map { it.toIntOrNull() ?: 0 }
}
