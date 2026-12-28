package app.shilex.android.bed

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Tabs inside the B.Ed. Lesson Planner & Smart Teaching Assistant screen. */
enum class BedTab(val label: String) {
    LessonPlan("Lesson Plan"),
    ActivityTable("Table"),
    Script("Script"),
    Images("Images"),
    Blackboard("Blackboard"),
    Saved("Saved");

    companion object {
        fun fromName(raw: String?): BedTab = when (raw?.trim()?.lowercase()) {
            "lesson_plan", "plan", "sections" -> LessonPlan
            "activity_table", "table", "activities" -> ActivityTable
            "script", "teaching_script" -> Script
            "images", "image_prompts", "diagrams" -> Images
            "blackboard", "blackboard_guide", "board" -> Blackboard
            "saved", "history", "list" -> Saved
            else -> LessonPlan
        }
    }
}

/** App-wide navigation state so voice tools and Automations open the B.Ed. Lesson Planner cleanly. */
object BedNavigator {
    private val _dashboardOpen = MutableStateFlow(false)
    val dashboardOpen: StateFlow<Boolean> = _dashboardOpen.asStateFlow()

    private val _activeTab = MutableStateFlow(BedTab.LessonPlan)
    val activeTab: StateFlow<BedTab> = _activeTab.asStateFlow()

    fun openDashboard(tab: BedTab = BedTab.LessonPlan) {
        _activeTab.value = tab
        _dashboardOpen.value = true
    }

    fun selectTab(tab: BedTab) {
        _activeTab.value = tab
    }

    fun closeDashboard() {
        _dashboardOpen.value = false
    }
}
