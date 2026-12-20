package app.shilex.android.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppBackStackTest {
    @Test
    fun tabStackStepsBackOnePageAtATimeBeforeExiting() {
        var stack = listOf(AppBackStack.ROOT_TAB)
        assertFalse(AppBackStack.canGoBack(stack))
        assertEquals(0, AppBackStack.current(stack))

        stack = AppBackStack.push(stack, 3) // Home -> Settings
        assertEquals(listOf(0, 3), stack)
        assertTrue(AppBackStack.canGoBack(stack))

        stack = AppBackStack.push(stack, 2) // Settings -> Activity
        assertEquals(listOf(0, 3, 2), stack)

        stack = AppBackStack.pop(stack) // Back -> Settings
        assertEquals(listOf(0, 3), stack)
        assertEquals(3, AppBackStack.current(stack))
        assertTrue(AppBackStack.canGoBack(stack))

        stack = AppBackStack.pop(stack) // Back -> Home
        assertEquals(listOf(0), stack)
        assertEquals(0, AppBackStack.current(stack))
        assertFalse(AppBackStack.canGoBack(stack))
    }

    @Test
    fun tabStackDeduplicatesAndResetsToRootOnHome() {
        var stack = listOf(0)
        stack = AppBackStack.push(stack, 3)
        stack = AppBackStack.push(stack, 2)
        stack = AppBackStack.push(stack, 3) // Revisiting Settings moves it to top without loop
        assertEquals(listOf(0, 2, 3), stack)

        stack = AppBackStack.push(stack, 0) // Tapping Home clears non-root history
        assertEquals(listOf(0), stack)
        assertFalse(AppBackStack.canGoBack(stack))
    }

    @Test
    fun encodeDecodeHandlesInvalidOrOutOfRangeTabsSafely() {
        assertEquals(listOf(0, 2, 3), AppBackStack.decode("0, 2, 99, -1, 3", maxTabIndex = 3))
        assertEquals(listOf(0), AppBackStack.decode("", maxTabIndex = 3))
        assertEquals("0,3,2", AppBackStack.encode(listOf(0, 3, 2)))
    }

    @Test
    fun folderBackControllerClosesMostRecentlyOpenedFolderFirst() {
        val controller = FolderBackController()
        var geminiOpen = true
        var busyOpen = true

        controller.register("folder_gemini", expanded = true) { geminiOpen = false }
        controller.register("folder_busy_call", expanded = true) { busyOpen = false }
        assertTrue(controller.hasOpen)

        assertTrue(controller.collapseLatest())
        assertFalse(busyOpen)
        assertTrue(geminiOpen)
        assertTrue(controller.hasOpen)

        assertTrue(controller.collapseLatest())
        assertFalse(geminiOpen)
        assertFalse(controller.hasOpen)

        assertFalse(controller.collapseLatest())
    }
}
