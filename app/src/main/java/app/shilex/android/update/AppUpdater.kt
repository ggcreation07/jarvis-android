package app.shilex.android.update

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import androidx.core.content.pm.PackageInfoCompat
import app.shilex.android.BuildConfig
import app.shilex.android.Diag
import app.shilex.android.data.Network
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject

/**
 * Checks a GitHub Releases `latest.json` (or `version.json`) manifest / GitHub Releases API,
 * downloads signed APKs over HTTPS, verifies SHA-256, packageName, versionCode, and signing
 * certificate compatibility against the installed app, and installs via Android's official
 * [PackageInstaller] with [FileProvider] fallback.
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
        val signingCertSha256: String? = null,
        val notes: String = "",
        val mandatoryUpdate: Boolean = false,
        val companionVersionJsonUrl: String? = null,
        val companionManifestUrls: List<String> = emptyList(),
    ) {
        val releaseNotes: String get() = notes
    }

    sealed class CheckResult {
        data object MissingSource : CheckResult()
        data class UpToDate(val currentCode: Long, val currentName: String) : CheckResult()
        data class Available(val release: RemoteRelease, val currentCode: Long, val currentName: String) : CheckResult()
        data class Error(val message: String, val offline: Boolean = false) : CheckResult()
    }

    sealed class InstallResult {
        /** PackageInstaller session committed; waiting for system confirmation / result broadcast. */
        data object AwaitingConfirmation : InstallResult()
        /** Fallback ACTION_VIEW package installer prompt launched. */
        data object Launched : InstallResult()
        data object NeedsUnknownSourcesPermission : InstallResult()
        data class Error(
            val message: String,
            val incompatible: Boolean = false,
            val certMismatch: Boolean = false,
        ) : InstallResult()
    }

    /** Raised when an update cannot install over the currently installed app (e.g. different signing key). */
    class UpdateIncompatibleException(
        message: String,
        val certMismatch: Boolean = false,
    ) : IllegalStateException(message)

    private val http: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .followRedirects(true)
            .build()
    }

    private val activeDownloadCall = AtomicReference<Call?>(null)
    private val downloadCancelled = AtomicBoolean(false)
    private val downloadGeneration = AtomicLong(0L)

    /** Returns the active download generation token so cancellation only targets that download. */
    fun currentDownloadGeneration(): Long = downloadGeneration.get()

    /** Cancels the active APK download (if matching [expectedGeneration]) and removes partial files. */
    fun cancelActiveDownload(context: Context? = null, expectedGeneration: Long? = null) {
        if (expectedGeneration != null && downloadGeneration.get() != expectedGeneration) return
        downloadCancelled.set(true)
        activeDownloadCall.getAndSet(null)?.let { call ->
            runCatching { call.cancel() }
        }
        if (context != null && (expectedGeneration == null || downloadGeneration.get() == expectedGeneration)) {
            cleanupUpdateFiles(File(context.cacheDir, UPDATES_SUBDIR))
        }
    }

    internal fun cleanupUpdateFiles(dir: File) {
        if (!dir.exists()) return
        dir.listFiles()?.forEach { file ->
            runCatching { file.delete() }
        }
    }

    fun currentVersionCode(context: Context): Long =
        runCatching {
            val info = getPackageInfoCompat(context, 0)
            info?.let(PackageInfoCompat::getLongVersionCode) ?: BuildConfig.VERSION_CODE.toLong()
        }.getOrDefault(BuildConfig.VERSION_CODE.toLong())

    fun currentVersionName(context: Context): String =
        runCatching {
            getPackageInfoCompat(context, 0)?.versionName ?: BuildConfig.VERSION_NAME
        }.getOrDefault(BuildConfig.VERSION_NAME)

    /** Update source is locked at build time so users cannot alter or spoof the OTA endpoint. */
    fun savedSource(context: Context): String {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        if (prefs.contains(KEY_SOURCE)) {
            prefs.edit().remove(KEY_SOURCE).apply()
        }
        return UpdateConfig.defaultSource()
    }

    /** Primary endpoint for UI display / tests. */
    internal fun resolveEndpoint(rawInput: String): String? {
        val trimmed = rawInput.trim()
        if (trimmed.isEmpty()) return null
        if (!trimmed.contains("://")) {
            val slug = trimmed.trim('/').removeSuffix(".git")
            val parts = slug.split('/').filter { it.isNotBlank() }
            if (parts.size == 2 && !parts[0].contains('.')) {
                return UpdateConfig.latestReleaseApiUrl("${parts[0]}/${parts[1]}")
            }
            return null
        }
        if (!trimmed.startsWith("https://", ignoreCase = true)) return null
        val githubPrefix = "https://github.com/"
        if (trimmed.startsWith(githubPrefix, ignoreCase = true) && !trimmed.endsWith(".json", ignoreCase = true)) {
            val tail = trimmed.substring(githubPrefix.length).trim('/')
            val segments = tail.split('/').filter { it.isNotBlank() }
            if (segments.size >= 2) {
                return UpdateConfig.latestReleaseApiUrl("${segments[0]}/${segments[1]}")
            }
        }
        return trimmed
    }

    /**
     * Ordered candidate URLs so `latest.json`, `version.json`, and GitHub Releases API seamlessly
     * back each other up if a release asset isn't published yet.
     */
    internal fun resolveEndpoints(rawInput: String): List<String> {
        val trimmed = rawInput.trim()
        if (trimmed.isEmpty()) return emptyList()
        if (!trimmed.contains("://")) {
            val slug = trimmed.trim('/').removeSuffix(".git")
            val parts = slug.split('/').filter { it.isNotBlank() }
            if (parts.size == 2 && !parts[0].contains('.')) {
                val repo = "${parts[0]}/${parts[1]}"
                return listOf(
                    UpdateConfig.latestManifestUrl(repo),
                    UpdateConfig.latestReleaseApiUrl(repo),
                )
            }
            return emptyList()
        }
        if (!trimmed.startsWith("https://", ignoreCase = true)) return emptyList()
        val githubPrefix = "https://github.com/"
        if (trimmed.startsWith(githubPrefix, ignoreCase = true)) {
            val tail = trimmed.substring(githubPrefix.length).trim('/')
            val segments = tail.split('/').filter { it.isNotBlank() }
            if (segments.size >= 2) {
                val repo = "${segments[0]}/${segments[1]}"
                if (trimmed.endsWith(".json", ignoreCase = true)) {
                    val sibling = if (trimmed.endsWith("/${UpdateConfig.MANIFEST_FILENAME}", ignoreCase = true)) {
                        "https://github.com/$repo/releases/latest/download/${UpdateConfig.LEGACY_MANIFEST_FILENAME}"
                    } else {
                        UpdateConfig.latestManifestUrl(repo)
                    }
                    return listOf(trimmed, sibling, UpdateConfig.latestReleaseApiUrl(repo)).distinct()
                }
                return listOf(
                    UpdateConfig.latestManifestUrl(repo),
                    UpdateConfig.latestReleaseApiUrl(repo),
                )
            }
        }
        return listOf(trimmed)
    }

    /** Parses either a flat `latest.json` / `version.json` object or a GitHub Releases API JSON response. */
    internal fun parseRemoteManifest(jsonText: String): RemoteRelease? {
        val root = runCatching { JSONObject(jsonText) }.getOrNull() ?: return null
        // Case 1: Flat latest.json / version.json manifest
        if (root.has("versionCode") || root.has("apkUrl") || root.has("downloadUrl") || root.has("url")) {
            val code = root.optLong("versionCode", 0L)
            val name = root.optString("versionName", "").ifBlank { root.optString("version", "") }.trim()
            val apkUrl = listOf("apkUrl", "downloadUrl", "url", "browser_download_url")
                .firstNotNullOfOrNull { key -> root.optString(key, "").trim().takeIf { it.isNotEmpty() } }
                ?: return null
            if (!apkUrl.startsWith("https://", ignoreCase = true)) return null
            val sha = root.optString("sha256", "").trim().takeIf { SHA256_REGEX.matches(it) }
            val certSha = root.optString("signingCertSha256", "").trim()
                .ifBlank { root.optString("certSha256", "").trim() }
                .replace(":", "")
                .takeIf { SHA256_REGEX.matches(it) }
            val notes = root.optString("releaseNotes", "")
                .ifBlank { root.optString("notes", "") }
                .trim()
            val mandatory = root.optBoolean("mandatoryUpdate", false)
            return RemoteRelease(
                versionCode = code,
                versionName = name.ifEmpty { if (code > 0) "build $code" else "new" },
                apkUrl = apkUrl,
                sha256 = sha?.lowercase(),
                signingCertSha256 = certSha?.lowercase(),
                notes = notes,
                mandatoryUpdate = mandatory,
            )
        }

        // Case 2: GitHub Releases API JSON
        if (root.optBoolean("draft", false) || root.optBoolean("prerelease", false)) return null
        val tagName = root.optString("tag_name", "").trim()
        val releaseName = root.optString("name", "").trim()
        val body = root.optString("body", "").trim()
        val assets = root.optJSONArray("assets") ?: return null
        var apkUrl: String? = null
        var latestJsonUrl: String? = null
        var versionJsonUrl: String? = null
        for (i in 0 until assets.length()) {
            val asset = assets.optJSONObject(i) ?: continue
            val name = asset.optString("name", "").trim()
            val url = asset.optString("browser_download_url", "").trim()
            if (!url.startsWith("https://", ignoreCase = true)) continue
            when {
                name.equals(UpdateConfig.MANIFEST_FILENAME, ignoreCase = true) && latestJsonUrl == null ->
                    latestJsonUrl = url
                name.equals(UpdateConfig.LEGACY_MANIFEST_FILENAME, ignoreCase = true) && versionJsonUrl == null ->
                    versionJsonUrl = url
                name.endsWith(".apk", ignoreCase = true) && apkUrl == null ->
                    apkUrl = url
            }
        }
        val finalApkUrl = apkUrl ?: return null
        val companionUrls = listOfNotNull(latestJsonUrl, versionJsonUrl)
        val versionName = extractVersionName(tagName).ifEmpty { extractVersionName(releaseName) }
        val inferredCode = extractVersionCode(body).takeIf { it > 0 }
            ?: extractVersionCode(tagName).takeIf { it > 0 }
            ?: 0L
        val shaMatch = SHA256_FIND_REGEX.find(body)?.groupValues?.getOrNull(1)?.lowercase()
        val mandatoryFromBody = body.contains("[mandatory]", ignoreCase = true) ||
            body.contains("\"mandatoryUpdate\": true", ignoreCase = true)
        return RemoteRelease(
            versionCode = inferredCode,
            versionName = versionName.ifEmpty { tagName.removePrefix("v").ifEmpty { "latest" } },
            apkUrl = finalApkUrl,
            sha256 = shaMatch,
            notes = body.lineSequence().take(4).joinToString(" ").trim(),
            mandatoryUpdate = mandatoryFromBody,
            companionVersionJsonUrl = companionUrls.firstOrNull(),
            companionManifestUrls = companionUrls,
        )
    }

    /** Only report an update when GitHub's versionCode is strictly greater than installed versionCode. */
    internal fun isNewerVersion(
        remote: RemoteRelease,
        currentCode: Long,
        currentName: String,
    ): Boolean {
        return remote.versionCode > 0L && remote.versionCode > currentCode
    }

    internal fun shortCert(sha256: String): String =
        sha256.replace(":", "").trim().uppercase().take(8)

    /** Checks the manifest's `signingCertSha256` against the installed app before downloading a huge APK. */
    internal fun checkManifestCertCompatibility(
        installedCerts: Set<String>,
        manifestCertSha256: String?,
    ): String? {
        val cleanExpected = manifestCertSha256?.replace(":", "")?.lowercase()?.takeIf { it.length == 64 }
            ?: return null
        if (installedCerts.isEmpty() || cleanExpected in installedCerts) return null
        val installedShort = installedCerts.joinToString("/") { shortCert(it) }
        val updateShort = shortCert(cleanExpected)
        return "Signing key mismatch (installed: $installedShort, update: $updateShort). " +
            "Android only allows in-place updates from the same key. " +
            "Uninstall this old build once and install the new release APK; all future updates will work automatically."
    }

    /** Converts a GitHub Releases asset download URL into its release page URL. */
    internal fun releasePageUrlFromApkUrl(apkUrl: String): String? {
        val trimmed = apkUrl.trim()
        if (!trimmed.startsWith("https://", ignoreCase = true)) return null
        val match = GITHUB_DOWNLOAD_URL_REGEX.find(trimmed)
        if (match != null) {
            val repo = match.groupValues[1]
            val tag = match.groupValues[2]
            return "https://github.com/$repo/releases/tag/$tag"
        }
        return trimmed.takeIf { it.startsWith("https://github.com/", ignoreCase = true) }
    }

    /**
     * Pure certificate compatibility validation used both in production verification and JVM unit tests.
     * Returns null when compatible, or a user-facing compatibility error message when mismatched.
     */
    internal fun checkCompatibilityRules(
        expectedPackage: String,
        apkPackage: String?,
        installedVersionCode: Long,
        apkVersionCode: Long,
        installedCerts: Set<String>,
        apkCerts: Set<String>,
        expectedManifestCertSha256: String? = null,
    ): String? {
        if (apkPackage.isNullOrBlank() || apkPackage != expectedPackage) {
            return "Update compatibility error: packageName mismatch (expected $expectedPackage, found ${apkPackage ?: "unknown"})."
        }
        if (apkVersionCode <= 0L) {
            return "Update compatibility error: invalid APK versionCode ($apkVersionCode)."
        }
        if (apkVersionCode <= installedVersionCode) {
            return "Downloaded APK (build $apkVersionCode) is not newer than installed build ($installedVersionCode)."
        }
        val cleanExpected = expectedManifestCertSha256?.replace(":", "")?.lowercase()?.takeIf { it.length == 64 }
        if (cleanExpected != null && apkCerts.isNotEmpty() && cleanExpected !in apkCerts) {
            val apkShort = apkCerts.joinToString("/") { shortCert(it) }
            return "Update compatibility error: APK signing certificate ($apkShort) does not match release manifest (${shortCert(cleanExpected)})."
        }
        if (installedCerts.isNotEmpty() && apkCerts.isNotEmpty() && installedCerts.intersect(apkCerts).isEmpty()) {
            val installedShort = installedCerts.joinToString("/") { shortCert(it) }
            val apkShort = apkCerts.joinToString("/") { shortCert(it) }
            return "Signing key mismatch (installed: $installedShort, update: $apkShort). " +
                "Android only allows in-place updates from the same key. " +
                "Uninstall this old build once and install the new release APK; all future updates will work automatically."
        }
        return null
    }

    fun installedCertSha256Set(context: Context): Set<String> =
        getPackageInfoCompat(context, signingPackageFlags())?.let(::extractCertSha256Set).orEmpty()

    fun installedCertShortLabel(context: Context): String? =
        installedCertSha256Set(context).firstOrNull()?.let(::shortCert)

    suspend fun checkForUpdate(
        context: Context,
    ): CheckResult = withContext(Dispatchers.IO) {
        if (!Network.online(context)) {
            return@withContext CheckResult.Error("No internet connection.", offline = true)
        }
        val rawSource = savedSource(context)
        val endpoints = resolveEndpoints(rawSource)
        if (endpoints.isEmpty()) {
            return@withContext CheckResult.MissingSource
        }

        val currentCode = currentVersionCode(context)
        val currentName = currentVersionName(context)
        Diag.i("updater: checking for updates (current=$currentName/$currentCode)")

        var parsedRelease: RemoteRelease? = null
        var lastError: String? = null
        for (url in endpoints) {
            val fetched = fetchText(url)
            if (fetched.isFailure) {
                lastError = fetched.exceptionOrNull()?.message ?: "Update check failed"
                continue
            }
            val parsed = parseRemoteManifest(fetched.getOrThrow())
            if (parsed != null) {
                parsedRelease = parsed
                break
            } else {
                lastError = "No compatible APK or version info found at update URL."
            }
        }

        var release = parsedRelease
            ?: return@withContext CheckResult.Error(lastError ?: "Update check failed")

        // If GitHub Releases API returned companion latest.json/version.json, merge exact metadata.
        for (metaUrl in release.companionManifestUrls) {
            val metaBody = fetchText(metaUrl).getOrNull() ?: continue
            val metaParsed = parseRemoteManifest(metaBody) ?: continue
            release = metaParsed
            break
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
        val dir = File(context.cacheDir, UPDATES_SUBDIR).apply { mkdirs() }
        val tempFile = File(dir, "$APK_FILENAME.part")
        val finalFile = File(dir, APK_FILENAME)
        val generation = downloadGeneration.incrementAndGet()
        downloadCancelled.set(false)
        var call: Call? = null
        val completionHandle = coroutineContext[Job]?.invokeOnCompletion { cause ->
            if (cause is CancellationException && downloadGeneration.get() == generation) {
                downloadCancelled.set(true)
                activeDownloadCall.getAndSet(null)?.let { active ->
                    runCatching { active.cancel() }
                }
            }
        }
        try {
            coroutineContext.ensureActive()
            // Fail fast before wasting data downloading an APK signed with a different key.
            checkManifestCertCompatibility(installedCertSha256Set(context), release.signingCertSha256)?.let { mismatch ->
                throw UpdateIncompatibleException(mismatch, certMismatch = true)
            }
            require(Network.online(context)) { "No internet connection." }
            require(release.apkUrl.startsWith("https://", ignoreCase = true)) {
                "APK download URL must use HTTPS"
            }
            cleanupUpdateFiles(dir)

            val request = Request.Builder()
                .url(release.apkUrl)
                .header("Accept", "application/vnd.android.package-archive, application/octet-stream")
                .header("User-Agent", "JARVIS-Android/${BuildConfig.VERSION_NAME}")
                .build()

            call = http.newCall(request)
            activeDownloadCall.set(call)
            if (downloadCancelled.get()) {
                call.cancel()
                throw CancellationException("Download cancelled")
            }

            call.execute().use { response ->
                coroutineContext.ensureActive()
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
                            coroutineContext.ensureActive()
                            if (downloadCancelled.get()) throw CancellationException("Download cancelled")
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

                coroutineContext.ensureActive()
                if (downloadCancelled.get()) throw CancellationException("Download cancelled")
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

            verifyDownloadedApkCompatibility(context, finalFile, release)?.let { compatErr ->
                finalFile.delete()
                throw UpdateIncompatibleException(
                    compatErr,
                    certMismatch = compatErr.contains("signing key mismatch", ignoreCase = true) ||
                        compatErr.contains("certificate", ignoreCase = true),
                )
            }

            coroutineContext.ensureActive()
            if (downloadCancelled.get()) {
                finalFile.delete()
                throw CancellationException("Download cancelled")
            }

            onProgress(100)
            Diag.i("updater: downloaded & verified APK bytes=${finalFile.length()}")
            Result.success(finalFile)
        } catch (ce: CancellationException) {
            tempFile.delete()
            finalFile.delete()
            Diag.i("updater: download cancelled by user")
            throw ce
        } catch (err: Throwable) {
            tempFile.delete()
            if (downloadCancelled.get()) {
                finalFile.delete()
                Diag.i("updater: download cancelled by user")
                throw CancellationException("Download cancelled")
            }
            Diag.w("updater: download/verify failed: ${err.message}")
            Result.failure(err)
        } finally {
            completionHandle?.dispose()
            if (call != null) {
                activeDownloadCall.compareAndSet(call, null)
            }
        }
    }

    /** Verifies packageName, versionCode, and signing certificate compatibility before installing. */
    fun verifyDownloadedApkCompatibility(
        context: Context,
        apkFile: File,
        release: RemoteRelease? = null,
    ): String? {
        if (!apkFile.exists() || apkFile.length() <= 0L) return "Downloaded APK file missing."
        val flags = signingPackageFlags()
        val archiveInfo = getPackageArchiveInfoCompat(context.packageManager, apkFile.absolutePath, flags)
            ?.takeIf { it.applicationInfo != null }
            ?: return "Downloaded APK could not be parsed as a valid Android package."
        val installedInfo = getPackageInfoCompat(context, flags)
        val installedCerts = installedInfo?.let(::extractCertSha256Set).orEmpty()
        val apkCerts = extractCertSha256Set(archiveInfo)
        val installedCode = installedInfo?.let(PackageInfoCompat::getLongVersionCode)
            ?: currentVersionCode(context)
        val apkCode = PackageInfoCompat.getLongVersionCode(archiveInfo)

        return checkCompatibilityRules(
            expectedPackage = context.packageName,
            apkPackage = archiveInfo.packageName,
            installedVersionCode = installedCode,
            apkVersionCode = apkCode,
            installedCerts = installedCerts,
            apkCerts = apkCerts,
            expectedManifestCertSha256 = release?.signingCertSha256,
        )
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

    fun openAppInfoSettings(context: Context): Boolean = runCatching {
        val intent = Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.parse("package:${context.packageName}"),
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
        true
    }.getOrDefault(false)

    fun openReleasePage(context: Context, apkUrl: String): Boolean {
        val targetUrl = releasePageUrlFromApkUrl(apkUrl) ?: return false
        return runCatching {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(targetUrl))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
            true
        }.getOrDefault(false)
    }

    /**
     * Verifies compatibility, checks install permission, and commits an official Android
     * [PackageInstaller] session (falling back to [FileProvider] ACTION_VIEW only if session setup fails).
     */
    fun launchApkInstall(
        context: Context,
        apkFile: File,
        release: RemoteRelease? = null,
    ): InstallResult {
        if (!apkFile.exists() || apkFile.length() <= 0L) {
            return InstallResult.Error("Downloaded APK file missing.")
        }
        verifyDownloadedApkCompatibility(context, apkFile, release)?.let { compatErr ->
            return InstallResult.Error(
                message = compatErr,
                incompatible = true,
                certMismatch = compatErr.contains("signing key mismatch", ignoreCase = true) ||
                    compatErr.contains("certificate", ignoreCase = true),
            )
        }
        if (!canInstallPackages(context)) {
            return InstallResult.NeedsUnknownSourcesPermission
        }

        val sessionResult = runCatching {
            val installer = context.packageManager.packageInstaller
            val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
                setAppPackageName(context.packageName)
                setSize(apkFile.length())
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_REQUIRED)
                }
            }
            val sessionId = installer.createSession(params)
            installer.openSession(sessionId).use { session ->
                apkFile.inputStream().use { input ->
                    session.openWrite("jarvis_update.apk", 0, apkFile.length()).use { out ->
                        input.copyTo(out)
                        session.fsync(out)
                    }
                }
                val callbackIntent = Intent(context, UpdateInstallReceiver::class.java)
                    .setPackage(context.packageName)
                val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
                val pending = PendingIntent.getBroadcast(context, sessionId, callbackIntent, flags)
                session.commit(pending.intentSender)
            }
            Diag.i("updater: PackageInstaller session committed for ${apkFile.name}")
            InstallResult.AwaitingConfirmation
        }
        if (sessionResult.isSuccess) return sessionResult.getOrThrow()

        Diag.w("updater: PackageInstaller failed, falling back to FileProvider (${sessionResult.exceptionOrNull()?.message})")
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
            Diag.i("updater: launched ACTION_VIEW installer for ${apkFile.name}")
            InstallResult.Launched
        }.getOrElse { e ->
            Diag.w("updater: install prompt failed: ${e.message}")
            InstallResult.Error(e.message ?: "Unable to open Android package installer.")
        }
    }

    @Suppress("DEPRECATION")
    private fun signingPackageFlags(): Int = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        PackageManager.GET_SIGNING_CERTIFICATES
    } else {
        PackageManager.GET_SIGNATURES
    }

    private fun getPackageInfoCompat(context: Context, flags: Int): PackageInfo? = runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.packageManager.getPackageInfo(
                context.packageName,
                PackageManager.PackageInfoFlags.of(flags.toLong()),
            )
        } else {
            @Suppress("DEPRECATION")
            context.packageManager.getPackageInfo(context.packageName, flags)
        }
    }.getOrNull()

    private fun getPackageArchiveInfoCompat(
        pm: PackageManager,
        apkPath: String,
        flags: Int,
    ): PackageInfo? = runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.getPackageArchiveInfo(apkPath, PackageManager.PackageInfoFlags.of(flags.toLong()))
        } else {
            @Suppress("DEPRECATION")
            pm.getPackageArchiveInfo(apkPath, flags)
        }
    }.getOrNull()

    @Suppress("DEPRECATION")
    private fun extractCertSha256Set(info: PackageInfo): Set<String> {
        val signatures: Array<Signature> = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val signingInfo = info.signingInfo
            signingInfo?.apkContentsSigners
                ?: signingInfo?.signingCertificateHistory
                ?: emptyArray()
        } else {
            info.signatures ?: emptyArray()
        }
        val md = MessageDigest.getInstance("SHA-256")
        return signatures.map { sig ->
            md.digest(sig.toByteArray()).joinToString("") { "%02x".format(it) }.lowercase()
        }.toSet()
    }

    private fun fetchText(url: String): Result<String> = runCatching {
        val request = Request.Builder()
            .url(url)
            .header("Accept", "application/vnd.github+json, application/json")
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
    private val GITHUB_DOWNLOAD_URL_REGEX = Regex("""^https://github\.com/([^/]+/[^/]+)/releases/download/([^/]+)/""", RegexOption.IGNORE_CASE)
    private val SHA256_REGEX = Regex("""[0-9a-fA-F]{64}""")
    private val SHA256_FIND_REGEX = Regex("""([0-9a-fA-F]{64})""")
}
