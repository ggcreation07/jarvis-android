package app.shilex.android.update

import app.shilex.android.BuildConfig

/**
 * Centralized configuration for GitHub Releases OTA updates.
 * CI overrides [BuildConfig.UPDATE_JSON_URL] with the active repository's `latest.json` URL;
 * local builds fall back to [DEFAULT_GITHUB_REPO]. No private GitHub token is ever embedded.
 */
object UpdateConfig {
    const val DEFAULT_GITHUB_REPO = "ggcreation07/jarvis-android"
    const val MANIFEST_FILENAME = "latest.json"
    const val LEGACY_MANIFEST_FILENAME = "version.json"
    const val FOREGROUND_CHECK_INTERVAL_MS = 30 * 60_000L

    fun defaultSource(): String {
        val fromBuild = BuildConfig.UPDATE_JSON_URL.trim()
        return fromBuild.ifEmpty { DEFAULT_GITHUB_REPO }
    }

    fun latestManifestUrl(ownerRepo: String): String =
        "https://github.com/$ownerRepo/releases/latest/download/$MANIFEST_FILENAME"

    fun latestReleaseApiUrl(ownerRepo: String): String =
        "https://api.github.com/repos/$ownerRepo/releases/latest"
}
