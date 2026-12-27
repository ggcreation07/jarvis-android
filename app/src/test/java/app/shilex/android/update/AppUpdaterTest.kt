package app.shilex.android.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppUpdaterTest {
    @Test
    fun resolveEndpointsPrioritizesLatestJsonAndApiOverHttps() {
        assertEquals(
            "https://api.github.com/repos/h4harshill/jarvis-android/releases/latest",
            AppUpdater.resolveEndpoint("h4harshill/jarvis-android"),
        )
        assertEquals(
            listOf(
                "https://github.com/h4harshill/jarvis-android/releases/latest/download/latest.json",
                "https://api.github.com/repos/h4harshill/jarvis-android/releases/latest",
            ),
            AppUpdater.resolveEndpoints("h4harshill/jarvis-android"),
        )
        assertEquals(
            listOf(
                "https://github.com/h4harshill/jarvis-android/releases/latest/download/latest.json",
                "https://github.com/h4harshill/jarvis-android/releases/latest/download/version.json",
                "https://api.github.com/repos/h4harshill/jarvis-android/releases/latest",
            ),
            AppUpdater.resolveEndpoints("https://github.com/h4harshill/jarvis-android/releases/latest/download/latest.json"),
        )
        assertNull(AppUpdater.resolveEndpoint("http://example.com/latest.json"))
        assertTrue(AppUpdater.resolveEndpoints("http://example.com/latest.json").isEmpty())
        assertNull(AppUpdater.resolveEndpoint("   "))
    }

    @Test
    fun parsesLatestJsonManifestWithMandatoryAndCertFields() {
        val apkSha = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"
        val certSha = "fedcba9876543210fedcba9876543210fedcba9876543210fedcba9876543210"
        val validJson = """
            {
              "versionCode": 12,
              "versionName": "0.2.5",
              "apkUrl": "https://github.com/h4harshill/jarvis-android/releases/download/v0.2.5-b12/JARVIS-v0.2.5-release.apk",
              "releaseNotes": "Real GitHub OTA updater with PackageInstaller",
              "mandatoryUpdate": true,
              "sha256": "$apkSha",
              "signingCertSha256": "FE:DC:BA:98:76:54:32:10:FE:DC:BA:98:76:54:32:10:FE:DC:BA:98:76:54:32:10:FE:DC:BA:98:76:54:32:10"
            }
        """.trimIndent()
        val parsed = AppUpdater.parseRemoteManifest(validJson)
        assertNotNull(parsed)
        assertEquals(12L, parsed!!.versionCode)
        assertEquals("0.2.5", parsed.versionName)
        assertEquals("Real GitHub OTA updater with PackageInstaller", parsed.releaseNotes)
        assertTrue(parsed.mandatoryUpdate)
        assertEquals(apkSha, parsed.sha256)
        assertEquals(certSha, parsed.signingCertSha256)

        assertTrue(AppUpdater.isNewerVersion(parsed, currentCode = 11L, currentName = "0.2.4"))
        assertFalse(AppUpdater.isNewerVersion(parsed, currentCode = 12L, currentName = "0.2.5"))
        assertFalse(AppUpdater.isNewerVersion(parsed, currentCode = 15L, currentName = "0.3.0"))

        val insecureJson = """{"versionCode": 13, "versionName": "0.2.6", "apkUrl": "http://bad.example.com/app.apk"}"""
        assertNull(AppUpdater.parseRemoteManifest(insecureJson))
    }

    @Test
    fun parsesGitHubReleaseJsonAndSkipsDraftsAndPrereleases() {
        val sha = "a".repeat(64)
        val ghJson = """
            {
              "tag_name": "v0.2.5-b14",
              "name": "JARVIS (v0.2.5-b14)",
              "draft": false,
              "prerelease": false,
              "body": "Automated Android APK build (versionCode `14`)\n- SHA-256: `$sha`",
              "assets": [
                {
                  "name": "JARVIS-v0.2.5-release.apk",
                  "browser_download_url": "https://github.com/h4harshill/jarvis-android/releases/download/v0.2.5-b14/JARVIS-v0.2.5-release.apk"
                },
                {
                  "name": "latest.json",
                  "browser_download_url": "https://github.com/h4harshill/jarvis-android/releases/download/v0.2.5-b14/latest.json"
                },
                {
                  "name": "version.json",
                  "browser_download_url": "https://github.com/h4harshill/jarvis-android/releases/download/v0.2.5-b14/version.json"
                }
              ]
            }
        """.trimIndent()
        val parsed = AppUpdater.parseRemoteManifest(ghJson)
        assertNotNull(parsed)
        assertEquals(14L, parsed!!.versionCode)
        assertEquals("0.2.5", parsed.versionName)
        assertEquals(sha, parsed.sha256)
        assertEquals(
            listOf(
                "https://github.com/h4harshill/jarvis-android/releases/download/v0.2.5-b14/latest.json",
                "https://github.com/h4harshill/jarvis-android/releases/download/v0.2.5-b14/version.json",
            ),
            parsed.companionManifestUrls,
        )
        assertTrue(AppUpdater.isNewerVersion(parsed, currentCode = 6L, currentName = "0.2.4"))

        val draftJson = ghJson.replace("\"draft\": false", "\"draft\": true")
        assertNull(AppUpdater.parseRemoteManifest(draftJson))
    }

    @Test
    fun strictVersionCodeCheckIgnoresZeroCodeOrEqualBuilds() {
        val noCode = AppUpdater.RemoteRelease(
            versionCode = 0L,
            versionName = "9.9.9",
            apkUrl = "https://github.com/h4harshill/jarvis-android/releases/download/v9/app.apk",
        )
        assertFalse(AppUpdater.isNewerVersion(noCode, currentCode = 6L, currentName = "0.2.4"))
    }

    @Test
    fun compatibilityRulesRejectMismatchedPackageOrSigningCertificate() {
        val certA = "a".repeat(64)
        val certB = "b".repeat(64)

        assertNull(
            AppUpdater.checkCompatibilityRules(
                expectedPackage = "app.shilex.android",
                apkPackage = "app.shilex.android",
                installedVersionCode = 6L,
                apkVersionCode = 10L,
                installedCerts = setOf(certA),
                apkCerts = setOf(certA),
                expectedManifestCertSha256 = certA,
            ),
        )

        val certMismatch = AppUpdater.checkCompatibilityRules(
            expectedPackage = "app.shilex.android",
            apkPackage = "app.shilex.android",
            installedVersionCode = 6L,
            apkVersionCode = 10L,
            installedCerts = setOf(certA),
            apkCerts = setOf(certB),
        )
        assertNotNull(certMismatch)
        assertTrue(certMismatch!!.contains("signing key mismatch", ignoreCase = true))
        assertTrue(certMismatch.contains("AAAAAAAA"))
        assertTrue(certMismatch.contains("BBBBBBBB"))

        val pkgMismatch = AppUpdater.checkCompatibilityRules(
            expectedPackage = "app.shilex.android",
            apkPackage = "com.other.app",
            installedVersionCode = 6L,
            apkVersionCode = 10L,
            installedCerts = setOf(certA),
            apkCerts = setOf(certA),
        )
        assertNotNull(pkgMismatch)
        assertTrue(pkgMismatch!!.contains("packageName mismatch", ignoreCase = true))

        val downgradeErr = AppUpdater.checkCompatibilityRules(
            expectedPackage = "app.shilex.android",
            apkPackage = "app.shilex.android",
            installedVersionCode = 10L,
            apkVersionCode = 10L,
            installedCerts = setOf(certA),
            apkCerts = setOf(certA),
        )
        assertNotNull(downgradeErr)
        assertTrue(downgradeErr!!.contains("not newer", ignoreCase = true))

        val manifestCertErr = AppUpdater.checkCompatibilityRules(
            expectedPackage = "app.shilex.android",
            apkPackage = "app.shilex.android",
            installedVersionCode = 6L,
            apkVersionCode = 10L,
            installedCerts = setOf(certA),
            apkCerts = setOf(certA),
            expectedManifestCertSha256 = certB,
        )
        assertNotNull(manifestCertErr)
        assertTrue(manifestCertErr!!.contains("manifest", ignoreCase = true))
    }

    @Test
    fun updateSourceDefaultsToLockedGitHubRepository() {
        val defaultSource = UpdateConfig.defaultSource()
        assertTrue(defaultSource.isNotBlank())
        val endpoints = AppUpdater.resolveEndpoints(defaultSource)
        assertTrue(endpoints.isNotEmpty())
        assertTrue(endpoints.all { it.startsWith("https://") })
    }

    @Test
    fun dynamicVersionCodesAreValidAndStrictlyBeatStaticBuild100() {
        val nowCode = ((System.currentTimeMillis() / 60_000L) - 29_000_000L)
            .coerceIn(101L, 2_000_000_000L)
        assertTrue(nowCode > 100L)
        assertTrue(nowCode < Int.MAX_VALUE.toLong())
        val nextRelease = AppUpdater.RemoteRelease(
            versionCode = nowCode + 1L,
            versionName = "0.2.5",
            apkUrl = "https://github.com/h4harshill/jarvis-android/releases/download/v0.2.5-b${nowCode + 1L}/JARVIS-v0.2.5-b${nowCode + 1L}-release.apk",
        )
        assertTrue(AppUpdater.isNewerVersion(nextRelease, currentCode = 100L, currentName = "0.2.5"))
        assertTrue(AppUpdater.isNewerVersion(nextRelease, currentCode = nowCode, currentName = "0.2.5"))
        assertFalse(AppUpdater.isNewerVersion(nextRelease, currentCode = nowCode + 1L, currentName = "0.2.5"))
    }

    @Test
    fun cleanupUpdateFilesRemovesPartialAndDownloadedApks() {
        val dir = kotlin.io.path.createTempDirectory("jarvis_update_test").toFile()
        try {
            val part = dir.resolve("jarvis-update.apk.part").apply { writeText("partial") }
            val apk = dir.resolve("jarvis-update.apk").apply { writeText("apk") }
            assertTrue(part.exists() && apk.exists())
            AppUpdater.cleanupUpdateFiles(dir)
            assertFalse(part.exists())
            assertFalse(apk.exists())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun manifestCertCompatibilityAndReleaseUrlHelpers() {
        val certA = "0f1705ff" + "a".repeat(56)
        val certB = "deadbeef" + "b".repeat(56)

        assertNull(AppUpdater.checkManifestCertCompatibility(setOf(certA), certA))
        assertNull(AppUpdater.checkManifestCertCompatibility(setOf(certA), null))
        assertNull(AppUpdater.checkManifestCertCompatibility(emptySet(), certB))

        val mismatch = AppUpdater.checkManifestCertCompatibility(setOf(certA), certB)
        assertNotNull(mismatch)
        assertTrue(mismatch!!.contains("0F1705FF"))
        assertTrue(mismatch.contains("DEADBEEF"))

        assertEquals(
            "https://github.com/user/jarvis-android/releases/tag/v0.2.5-b971747",
            AppUpdater.releasePageUrlFromApkUrl(
                "https://github.com/user/jarvis-android/releases/download/v0.2.5-b971747/JARVIS-v0.2.5-b971747-release.apk",
            ),
        )
        assertNull(AppUpdater.releasePageUrlFromApkUrl("http://insecure.example.com/app.apk"))
    }
}
