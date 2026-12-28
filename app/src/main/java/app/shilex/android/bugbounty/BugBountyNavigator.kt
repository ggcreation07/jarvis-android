package app.shilex.android.bugbounty

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Target section inside the Bug Bounty dashboard so users can jump straight to Termux SSH setup. */
enum class BugBountySection {
    All,
    TermuxSsh,
    BugBaseScope,
    MemoryFindings,
}

/** Simple app-wide trigger so voice commands and tabs can open the Bug Bounty dashboard cleanly. */
object BugBountyNavigator {
    private val _dashboardOpen = MutableStateFlow(false)
    val dashboardOpen: StateFlow<Boolean> = _dashboardOpen.asStateFlow()

    private val _activeSection = MutableStateFlow(BugBountySection.All)
    val activeSection: StateFlow<BugBountySection> = _activeSection.asStateFlow()

    private val _browserUrl = MutableStateFlow<String?>(null)
    val browserUrl: StateFlow<String?> = _browserUrl.asStateFlow()

    fun openDashboard(section: BugBountySection = BugBountySection.All) {
        _activeSection.value = section
        _dashboardOpen.value = true
    }

    fun openTermuxSshSetup() {
        _browserUrl.value = null
        _activeSection.value = BugBountySection.TermuxSsh
        _dashboardOpen.value = true
    }

    fun selectSection(section: BugBountySection) {
        _activeSection.value = section
    }

    fun closeDashboard() {
        _browserUrl.value = null
        _dashboardOpen.value = false
    }

    fun openBugBaseBrowser(url: String = BugBaseWebSync.DEFAULT_BUGBASE_URL) {
        val safeUrl = BugBaseWebSync.normalizeAndValidateUrl(url).getOrDefault(BugBaseWebSync.DEFAULT_BUGBASE_URL)
        _activeSection.value = BugBountySection.BugBaseScope
        _dashboardOpen.value = true
        _browserUrl.value = safeUrl
    }

    fun closeBugBaseBrowser() {
        _browserUrl.value = null
    }
}
