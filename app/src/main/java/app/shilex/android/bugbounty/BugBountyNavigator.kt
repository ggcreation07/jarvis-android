package app.shilex.android.bugbounty

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Simple app-wide trigger so voice commands and tabs can open the Bug Bounty dashboard cleanly. */
object BugBountyNavigator {
    private val _dashboardOpen = MutableStateFlow(false)
    val dashboardOpen: StateFlow<Boolean> = _dashboardOpen.asStateFlow()

    fun openDashboard() {
        _dashboardOpen.value = true
    }

    fun closeDashboard() {
        _dashboardOpen.value = false
    }
}
