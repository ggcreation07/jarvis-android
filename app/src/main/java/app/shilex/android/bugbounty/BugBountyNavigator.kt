package app.shilex.android.bugbounty

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Simple app-wide trigger so voice commands and tabs can open the Bug Bounty dashboard cleanly. */
object BugBountyNavigator {
    private val _dashboardOpen = MutableStateFlow(false)
    val dashboardOpen: StateFlow<Boolean> = _dashboardOpen.asStateFlow()

    private val _browserUrl = MutableStateFlow<String?>(null)
    val browserUrl: StateFlow<String?> = _browserUrl.asStateFlow()

    fun openDashboard() {
        _dashboardOpen.value = true
    }

    fun closeDashboard() {
        _browserUrl.value = null
        _dashboardOpen.value = false
    }

    fun openBugBaseBrowser(url: String = BugBaseWebSync.DEFAULT_BUGBASE_URL) {
        val safeUrl = BugBaseWebSync.normalizeAndValidateUrl(url).getOrDefault(BugBaseWebSync.DEFAULT_BUGBASE_URL)
        _dashboardOpen.value = true
        _browserUrl.value = safeUrl
    }

    fun closeBugBaseBrowser() {
        _browserUrl.value = null
    }
}
