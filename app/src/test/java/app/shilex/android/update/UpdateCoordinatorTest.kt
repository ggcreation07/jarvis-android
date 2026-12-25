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
}
