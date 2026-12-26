package app.shilex.android.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateCoordinatorTest {

    @Test
    fun badgeAndBusyFlagsMatchUpdatePhase() {
        assertFalse(UpdateUiState(phase = UpdatePhase.Idle).hasUpdateBadge)
        assertFalse(UpdateUiState(phase = UpdatePhase.UpToDate).hasUpdateBadge)
        assertFalse(UpdateUiState(phase = UpdatePhase.Error).hasUpdateBadge)
        assertFalse(UpdateUiState(phase = UpdatePhase.MissingSource).hasUpdateBadge)

        assertTrue(UpdateUiState(phase = UpdatePhase.Available).hasUpdateBadge)
        assertTrue(UpdateUiState(phase = UpdatePhase.Downloading).hasUpdateBadge)
        assertTrue(UpdateUiState(phase = UpdatePhase.ReadyToInstall).hasUpdateBadge)
        assertTrue(UpdateUiState(phase = UpdatePhase.Installing).hasUpdateBadge)
        assertTrue(UpdateUiState(phase = UpdatePhase.NeedsInstallPermission).hasUpdateBadge)

        assertTrue(UpdateUiState(phase = UpdatePhase.Checking).isBusy)
        assertTrue(UpdateUiState(phase = UpdatePhase.Downloading).isBusy)
        assertTrue(UpdateUiState(phase = UpdatePhase.Installing).isBusy)
        assertFalse(UpdateUiState(phase = UpdatePhase.Available).isBusy)
    }

    @Test
    fun actionLabelMatchesInteractiveStates() {
        assertEquals("Update", UpdateUiState(phase = UpdatePhase.Available).actionLabel)
        assertEquals("Install", UpdateUiState(phase = UpdatePhase.ReadyToInstall).actionLabel)
        assertEquals("Allow & Install", UpdateUiState(phase = UpdatePhase.NeedsInstallPermission).actionLabel)

        assertNull(UpdateUiState(phase = UpdatePhase.Checking).actionLabel)
        assertNull(UpdateUiState(phase = UpdatePhase.Downloading).actionLabel)
        assertNull(UpdateUiState(phase = UpdatePhase.Installing).actionLabel)
        assertNull(UpdateUiState(phase = UpdatePhase.UpToDate).actionLabel)
        assertNull(UpdateUiState(phase = UpdatePhase.Error).actionLabel)
    }

    @Test
    fun foregroundCheckThrottlesWithinInterval() {
        val interval = UpdateConfig.FOREGROUND_CHECK_INTERVAL_MS
        assertTrue(UpdateSchedule.shouldCheckForeground(lastCheckedElapsedMs = 0L, nowElapsedMs = 1_000L, intervalMs = interval))
        assertFalse(UpdateSchedule.shouldCheckForeground(lastCheckedElapsedMs = 10_000L, nowElapsedMs = 10_000L + interval - 1L, intervalMs = interval))
        assertTrue(UpdateSchedule.shouldCheckForeground(lastCheckedElapsedMs = 10_000L, nowElapsedMs = 10_000L + interval, intervalMs = interval))
    }

    @Test
    fun canCancelDownloadIsOnlyTrueWhileDownloading() {
        for (phase in UpdatePhase.entries) {
            assertEquals(phase == UpdatePhase.Downloading, UpdateUiState(phase = phase).canCancelDownload)
        }
    }

    @Test
    fun cancelDownloadResetsToAvailableAndKeepsReleaseForRetry() {
        val rel = AppUpdater.RemoteRelease(
            versionCode = 971_635L,
            versionName = "0.2.5",
            apkUrl = "https://github.com/h4harshill/jarvis-android/releases/download/v0.2.5-b971635/JARVIS-v0.2.5-b971635-release.apk",
        )
        val downloading = UpdateUiState(
            phase = UpdatePhase.Downloading,
            release = rel,
            progressPct = 42,
            message = "Downloading v0.2.5… 42%",
            popupVisible = true,
        )
        val cancelled = UpdateCoordinator.reduceOnDownloadCancelled(downloading)
        assertEquals(UpdatePhase.Available, cancelled.phase)
        assertEquals(0, cancelled.progressPct)
        assertNull(cancelled.downloadedApk)
        assertEquals(rel, cancelled.release)
        assertTrue(cancelled.popupVisible)
        assertEquals("Update", cancelled.actionLabel)
        assertFalse(cancelled.isBusy)
        assertTrue(cancelled.message.contains("cancelled", ignoreCase = true))

        val alreadyInstalling = UpdateUiState(phase = UpdatePhase.Installing, release = rel, progressPct = 100)
        assertEquals(alreadyInstalling, UpdateCoordinator.reduceOnDownloadCancelled(alreadyInstalling))
    }
}
