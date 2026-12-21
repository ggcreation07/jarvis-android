package app.shilex.android.update

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import androidx.core.content.pm.PackageInfoCompat
import app.shilex.android.BuildConfig
import app.shilex.android.Diag
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject

/**
 * Checks a remote `version.json` manifest or GitHub Releases endpoint, downloads signed APKs
 * over HTTPS, verifies integrity (optional SHA-256 + ZIP/APK header), and hands off installation
 * to Android's package installer via [FileProvider].
 */
object AppUpdater {
    private const val PREFS_NAME = "jarvis_updates"
    private const val KEY_SOURCE = "update_source"
    private const val UPDATES_SUBDIR = "updates"
    private const val APK_FILENAME = "jarvis-update.apk"

    data class RemoteRelease(
        val versionCode: Long,
        val versionName: String,
        val apkUrl: String,
        val sha256: String? = null,
        val notes: String = "",
        val companionVersionJsonUrl: String? = null,
    )

    sealed class CheckResult {
        data object MissingSource : CheckResult()
        data class UpToDate(val currentCode: Long, val currentName: String) : CheckResult()
        data class Available(val release: RemoteRelease, val currentCode: Long, val currentName: String) : CheckResult()
        data class Error(val message: String) : CheckResult()
    }

    sealed class InstallResult {
        data object Launched : InstallResult()
        data object NeedsUnknownSourcesPermission : InstallResult()
        data class Error(val message: String) : InstallResult()
    }

    private val http: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .followRedirects(true)
            .build()
    }

    fun currentVersionCode(context: Context): Long =
        runCatching {
            val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.packageManager.getPackageInfo(
                    context.packageName,
                    android.content.pm.PackageManager.PackageInfoFlags.of(0),
                )
            } else {
                @Suppress("DEPRECATION")
                context.packageManager.getPackageInfo(context.packageName, 0)
            }
            PackageInfoCompat.getLongVersionCode(info)
        }.getOrDefault(BuildConfig.VERSION_CODE.toLong())

    fun currentVersionName(context: Context): String =
        runCatching {
            val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.packageManager.getPackageInfo(
                    context.packageName,
                    android.content.pm.PackageManager.PackageInfoFlags.of(0),
                )
            } else {
                @Suppress("DEPRECATION")
                context.packageManager.getPackageInfo(context.packageName, 0)
            }
            info.versionName ?: BuildConfig.VERSION_NAME
        }.getOrDefault(BuildConfig.VERSION_NAME)

    fun savedSource(context: Context): String {
        val stored = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_SOURCE, null)
            ?.trim()
            .orEmpty()
        return stored.ifEmpty { BuildConfig.UPDATE_JSON_URL.trim() }
    }

    fun saveSource(context: Context, source: String) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_SOURCE, source.trim())
            .apply()
    }

    /**
     * Normalizes user input (`owner/repo`, GitHub Releases URL, or direct `https://.../version.json`)
     * into an HTTPS endpoint. Rejects non-HTTPS URLs for update safety.
     */
    internal fun resolveEndpoint(rawInput: String): String? {
        val trimmed = rawInput.trim()
        if (trimmed.isEmpty()) return null
        if (!trimmed.contains("://")) {
            val slug = trimmed.trim('/').removeSuffix(".git")
            val parts = slug.split('/').filter { it.isNotBlank() }
            if (parts.size == 2 && !parts[0].contains('.')) {
                return "https://api.github.com/repos/${parts[0]}/${parts[1]}/releases/latest"
            }
            return null
        }
        if (!trimmed.startsWith("https://", ignoreCase = true)) return null
        val githubPrefix = "https://github.com/"
        if (trimmed.startsWith(githubPrefix, ignoreCase = true) && !trimmed.endsWith(".json", ignoreCase = true)) {
            val tail = trimmed.substring(githubPrefix.length).trim('/')
            val segments = tail.split('/').filter { it.isNotBlank() }
            if (segments.size >= 2) {
                return "https://api.github.com/repos/${segments[0]}/${segments[1]}/releases/latest"
            }
        }
        return trimmed
    }

    /** Parses either a flat `version.json` object or a GitHub Releases API JSON response. */
    internal fun parseRemoteManifest(jsonText: String): RemoteRelease? {
        val root = runCatching { JSONObject(jsonText) }.getOrNull() ?: return null
        // Case 1: Flat version.json manifest
        if (root.has("versionCode") || root.has("apkUrl") || root.has("downloadUrl") || root.has("url")) {
            val code = root.optLong("versionCode", 0L)
            val name = root.optString("versionName", "").ifBlank { root.optString("version", "") }.trim()
            val apkUrl = listOf("apkUrl", "downloadUrl", "url", "browser_download_url")
                .firstNotNullOfOrNull { key -> root.optString(key, "").trim().takeIf { it.isNotEmpty() } }
                ?: return null
            if (!apkUrl.startsWith("https://", ignoreCase = true)) return null
            val sha = root.optString("sha256", "").trim().takeIf { SHA256_REGEX.matches(it) }
            val notes = root.optString("notes", "").ifBlank { root.optString("releaseNotes", "") }.trim()
            return RemoteRelease(
                versionCode = code,
                versionName = name.ifEmpty { if (code > 0) "build $code" else "new" },
                apkUrl = apkUrl,
                sha256 = sha?.lowercase(),
                notes = notes,
            )
        }

        // Case 2: GitHub Releases API JSON
        val tagName = root.optString("tag_name", "").trim()
        val releaseName = root.optString("name", "").trim()
        val body = root.optString("body", "").trim()
        val assets = root.optJSONArray("assets") ?: return null
        var apkUrl: String? = null
        var versionJsonAssetUrl: String? = null
        for (i in 0 until assets.length()) {
            val asset = assets.optJSONObject(i) ?: continue
            val name = asset.optString("name", "").trim()
            val url = asset.optString("browser_download_url", "").trim()
            if (!url.startsWith("https://", ignoreCase = true)) continue
            if (name.equals("version.json", ignoreCase = true) && versionJsonAssetUrl == null) {
                versionJsonAssetUrl = url
            } else if (name.endsWith(".apk", ignoreCase = true) && apkUrl == null) {
                apkUrl = url
            }
        }
        val finalApkUrl = apkUrl ?: return null
        val versionName = extractVersionName(tagName).ifEmpty { extractVersionName(releaseName) }
        val inferredCode = extractVersionCode(body).takeIf { it > 0 }
            ?: extractVersionCode(tagName).takeIf { it > 0 }
            ?: 0L
        val shaMatch = SHA256_FIND_REGEX.find(body)?.groupValues?.getOrNull(1)?.lowercase()
        return RemoteRelease(
            versionCode = inferredCode,
            versionName = versionName.ifEmpty { tagName.removePrefix("v").ifEmpty { "latest" } },
            apkUrl = finalApkUrl,
            sha256 = shaMatch,
            notes = body.lineSequence().take(3).joinToString(" ").trim(),
            companionVersionJsonUrl = versionJsonAssetUrl,
        )
    }

    internal fun isNewerVersion(
        remote: RemoteRelease,
        currentCode: Long,
        currentName: String,
    ): Boolean {
        if (remote.versionCode > 0L) return remote.versionCode > currentCode
        return compareSemver(remote.versionName, currentName) > 0
    }

    internal fun compareSemver(a: String, b: String): Int {
        val partsA = extractVersionName(a).split('.').mapNotNull { it.toIntOrNull() }
        val partsB = extractVersionName(b).split('.').mapNotNull { it.toIntOrNull() }
        if (partsA.isEmpty() || partsB.isEmpty()) return 0
        val len = maxOf(partsA.size, partsB.size)
        for (i in 0 until len) {
            val va = partsA.getOrElse(i) { 0 }
            val vb = partsB.getOrElse(i) { 0 }
            if (va != vb) return va.compareTo(vb)
        }
        return 0
    }

    suspend fun checkForUpdate(
        context: Context,
        sourceOverride: String? = null,
    ): CheckResult = withContext(Dispatchers.IO) {
        val rawSource = sourceOverride?.trim()?.ifEmpty { null } ?: savedSource(context)
        val endpoint = resolveEndpoint(rawSource)
            ?: return@withContext if (rawSource.isBlank()) {
                CheckResult.MissingSource
            } else {
                CheckResult.Error("Enter an https:// version.json URL or GitHub owner/repo.")
            }

        val currentCode = currentVersionCode(context)
        val currentName = currentVersionName(context)
        Diag.i("updater: checking $endpoint (current=$currentName/$currentCode)")

        val initialBody = fetchText(endpoint)
            .getOrElse { err -> return@withContext CheckResult.Error(err.message ?: "Update check failed") }
        var release = parseRemoteManifest(initialBody)
            ?: return@withContext CheckResult.Error("No compatible APK or version info found at update URL.")

        // If GitHub release also ships version.json, fetch it for exact versionCode & sha256.
        release.companionVersionJsonUrl?.let { metaUrl ->
            fetchText(metaUrl).getOrNull()?.let { metaBody ->
                parseRemoteManifest(metaBody)?.let { release = it }
            }
        }

        if (isNewerVersion(release, currentCode, currentName)) {
            CheckResult.Available(release, currentCode, currentName)
        } else {
            CheckResult.UpToDate(currentCode, currentName)
        }
    }

    suspend fun downloadApk(
        context: Context,
        release: RemoteRelease,
        onProgress: (Int) -> Unit = {},
    ): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            require(release.apkUrl.startsWith("https://", ignoreCase = true)) {
                "APK download URL must use HTTPS"
            }
            val dir = File(context.cacheDir, UPDATES_SUBDIR).apply { mkdirs() }
            dir.listFiles()?.forEach { existing -> existing.delete() }
            val tempFile = File(dir, "$APK_FILENAME.part")
            val finalFile = File(dir, APK_FILENAME)

            val request = Request.Builder()
                .url(release.apkUrl)
                .header("Accept", "application/vnd.android.package-archive, application/octet-stream")
                .header("User-Agent", "JARVIS-Android/${BuildConfig.VERSION_NAME}")
                .build()

            http.newCall(request).execute().use { response ->
                check(response.isSuccessful) { "Download failed (HTTP ${response.code})" }
                val body = response.body ?: error("Empty APK response")
                val total = body.contentLength()
                val digest = MessageDigest.getInstance("SHA-256")
                var downloaded = 0L
                var lastPct = -1

                body.byteStream().use { input ->
                    tempFile.outputStream().use { output ->
                        val buffer = ByteArray(16 * 1024)
                        while (true) {
                            val read = input.read(buffer)
                            if (read <= 0) break
                            output.write(buffer, 0, read)
                            digest.update(buffer, 0, read)
                            downloaded += read
                            if (total > 0) {
                                val pct = ((downloaded * 100L) / total).toInt().coerceIn(0, 100)
                                if (pct != lastPct) {
                                    lastPct = pct
                                    onProgress(pct)
                                }
                            }
                        }
                    }
                }

                check(downloaded > 1024L && isZipMagic(tempFile)) { "Downloaded file is not a valid APK." }
                val actualSha = digest.digest().joinToString("") { "%02x".format(it) }
                release.sha256?.let { expected ->
                    check(actualSha.equals(expected, ignoreCase = true)) {
                        "APK checksum mismatch (download may be corrupted)."
                    }
                }
            }

            if (!tempFile.renameTo(finalFile)) {
                tempFile.copyTo(finalFile, overwrite = true)
                tempFile.delete()
            }
            onProgress(100)
            Diag.i("updater: downloaded APK bytes=${finalFile.length()}")
            finalFile
        }.onFailure {
            Diag.w("updater: download failed: ${it.message}")
        }
    }

    fun canInstallPackages(context: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.O || context.packageManager.canRequestPackageInstalls()

    fun openUnknownAppSourcesSettings(context: Context): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            runCatching {
                val intent = Intent(
                    Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:${context.packageName}"),
                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(intent)
                true
            }.getOrDefault(false)
        } else {
            true
        }

    fun launchApkInstall(context: Context, apkFile: File): InstallResult {
        if (!apkFile.exists() || apkFile.length() <= 0L) {
            return InstallResult.Error("Downloaded APK file missing.")
        }
        if (!canInstallPackages(context)) {
            return InstallResult.NeedsUnknownSourcesPermission
        }
        return runCatching {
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
            context.startActivity(installIntent)
            Diag.i("updater: launched installer for ${apkFile.name}")
            InstallResult.Launched
        }.getOrElse { e ->
            Diag.w("updater: install prompt failed: ${e.message}")
            InstallResult.Error(e.message ?: "Unable to open Android package installer.")
        }
    }

    private fun fetchText(url: String): Result<String> = runCatching {
        val request = Request.Builder()
            .url(url)
            .header("Accept", "application/json")
            .header("User-Agent", "JARVIS-Android/${BuildConfig.VERSION_NAME}")
            .build()
        http.newCall(request).execute().use { response ->
            check(response.isSuccessful) { "HTTP ${response.code} from update server" }
            response.body?.string() ?: error("Empty response")
        }
    }

    private fun isZipMagic(file: File): Boolean = runCatching {
        file.inputStream().use { input ->
            val header = ByteArray(2)
            input.read(header) == 2 && header[0] == 'P'.code.toByte() && header[1] == 'K'.code.toByte()
        }
    }.getOrDefault(false)

    private fun extractVersionName(raw: String): String =
        VERSION_NAME_REGEX.find(raw)?.groupValues?.getOrNull(1).orEmpty()

    private fun extractVersionCode(raw: String): Long {
        val match = VERSION_CODE_REGEX.find(raw) ?: return 0L
        return (match.groupValues.drop(1).firstOrNull { it.isNotEmpty() })?.toLongOrNull() ?: 0L
    }

    private val VERSION_NAME_REGEX = Regex("""(\d+\.\d+(?:\.\d+)?)""")
    private val VERSION_CODE_REGEX = Regex("""(?:versionCode\s*[`":=]?\s*(\d+)|[+-]b(\d+)|\+(\d+))""", RegexOption.IGNORE_CASE)
    private val SHA256_REGEX = Regex("""[0-9a-fA-F]{64}""")
    private val SHA256_FIND_REGEX = Regex("""([0-9a-fA-F]{64})""")
}
