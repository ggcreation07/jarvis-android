package app.shilex.android.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppUpdaterTest {
    @Test
    fun resolveEndpointSupportsOwnerRepoGithubUrlsAndDirectJsonOnlyOverHttps() {
        assertEquals(
            "https://api.github.com/repos/ghansham/jarvis/releases/latest",
            AppUpdater.resolveEndpoint("ghansham/jarvis"),
        )
        assertEquals(
            "https://api.github.com/repos/ghansham/jarvis/releases/latest",
            AppUpdater.resolveEndpoint("https://github.com/ghansham/jarvis/releases"),
        )
        assertEquals(
            "https://github.com/ghansham/jarvis/releases/latest/download/version.json",
            AppUpdater.resolveEndpoint("https://github.com/ghansham/jarvis/releases/latest/download/version.json"),
        )
        assertNull(AppUpdater.resolveEndpoint("http://example.com/version.json"))
        assertNull(AppUpdater.resolveEndpoint("   "))
    }

    @Test
    fun parsesFlatVersionJsonAndRejectsInsecureHttpApkUrl() {
        val validJson = """
            {
              "versionCode": 6,
              "versionName": "0.2.4",
              "apkUrl": "https://github.com/ghansham/jarvis/releases/download/v0.2.4/JARVIS-v0.2.4-release.apk",
              "sha256": "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef",
              "notes": "Consistent signing & update fixes"
            }
        """.trimIndent()
        val parsed = AppUpdater.parseRemoteManifest(validJson)
        assertNotNull(parsed)
        assertEquals(6L, parsed!!.versionCode)
        assertEquals("0.2.4", parsed.versionName)
        assertEquals("0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef", parsed.sha256)
        assertTrue(AppUpdater.isNewerVersion(parsed, currentCode = 5L, currentName = "0.2.3"))
        assertFalse(AppUpdater.isNewerVersion(parsed, currentCode = 6L, currentName = "0.2.4"))

        val insecureJson = """{"versionCode": 7, "versionName": "0.2.5", "apkUrl": "http://bad.example.com/app.apk"}"""
        assertNull(AppUpdater.parseRemoteManifest(insecureJson))
    }

    @Test
    fun parsesGitHubReleaseJsonWithCompanionVersionJsonAndApkAsset() {
        val sha = "a".repeat(64)
        val ghJson = """
            {
              "tag_name": "v0.2.4-b7",
              "name": "JARVIS (v0.2.4-b7)",
              "body": "Automated Android APK build (versionCode `7`)\n- SHA-256: `$sha`",
              "assets": [
                {
                  "name": "JARVIS-v0.2.4-release.apk",
                  "browser_download_url": "https://github.com/ghansham/jarvis/releases/download/v0.2.4-b7/JARVIS-v0.2.4-release.apk"
                },
                {
                  "name": "version.json",
                  "browser_download_url": "https://github.com/ghansham/jarvis/releases/download/v0.2.4-b7/version.json"
                }
              ]
            }
        """.trimIndent()
        val parsed = AppUpdater.parseRemoteManifest(ghJson)
        assertNotNull(parsed)
        assertEquals(7L, parsed!!.versionCode)
        assertEquals("0.2.4", parsed.versionName)
        assertEquals(sha, parsed.sha256)
        assertEquals(
            "https://github.com/ghansham/jarvis/releases/download/v0.2.4-b7/version.json",
            parsed.companionVersionJsonUrl,
        )
        assertTrue(AppUpdater.isNewerVersion(parsed, currentCode = 5L, currentName = "0.2.3"))
    }
}
