package dev.hearth.casaos

import dev.hearth.casaos.ui.lock.LockedWindows
import dev.hearth.casaos.ui.lock.OpenWindow
import dev.hearth.casaos.ui.lock.windowsOver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

private class FakeWindow(override val parentToken: Any?, override var token: Any? = Any(), override var visible: Boolean = true) : OpenWindow

class LockedWindowsTest {
    private val activity = Any()
    private val main = FakeWindow(activity)
    private val open = mutableListOf<OpenWindow>(main)
    private val watching = mutableListOf<Boolean>()
    private val windows = LockedWindows(main, { open.toList() }, { watching += it })
    private val hearth = Any()
    private val part = Any()

    private fun open(parentToken: Any?, visible: Boolean = true) = FakeWindow(parentToken, visible = visible).also { open += it }

    @Test fun hidesOpenWindowsAndShowsThemAgain() {
        val sheet = open(activity)
        windows.lock(hearth)
        assertFalse(sheet.visible)
        assertTrue(main.visible)

        windows.unlock(hearth)
        assertTrue(sheet.visible)
    }

    @Test fun hidesWindowsOpenedWhileLocked() {
        windows.lock(hearth)
        val dialog = open(activity)
        windows.check()
        assertFalse(dialog.visible)

        windows.unlock(hearth)
        assertTrue(dialog.visible)
    }

    @Test fun hidesMenusOfTheScreenAndOfItsDialogs() {
        val menu = open(main.token)
        val dialog = open(activity)
        val menuInDialog = open(dialog.token)
        val popupInMenu = open(menuInDialog.token)
        assertEquals(listOf(menu, dialog, menuInDialog, popupInMenu), windowsOver(main, open))
    }

    @Test fun leavesOtherWindowsAlone() {
        val otherActivity = open(Any())
        val itsMenu = open(otherActivity.token)
        val toast = open(null)
        windows.lock(hearth)
        assertTrue(otherActivity.visible && itsMenu.visible && toast.visible)
    }

    @Test fun nothingBelongsToAScreenThatIsNotUpYet() {
        val early = FakeWindow(parentToken = null, token = null)
        assertEquals(emptyList<OpenWindow>(), windowsOver(early, listOf(early, open(null), open(activity))))
    }

    @Test fun staysHiddenUntilEveryLockIsOpen() {
        val sheet = open(activity)
        windows.lock(hearth)
        windows.lock(part)
        windows.unlock(hearth)
        assertFalse(sheet.visible)

        windows.unlock(part)
        assertTrue(sheet.visible)
    }

    @Test fun hidesAWindowShownAgainWhileLocked() {
        val dialog = open(activity)
        windows.lock(hearth)
        dialog.visible = true
        windows.check()
        assertFalse(dialog.visible)
    }

    @Test fun doesNotShowWhatWasHiddenAlready() {
        val dialog = open(activity, visible = false)
        windows.lock(hearth)
        windows.unlock(hearth)
        assertFalse(dialog.visible)
    }

    @Test fun leavesWindowsAloneOnceUnlocked() {
        windows.lock(hearth)
        windows.unlock(hearth)
        val dialog = open(activity)
        windows.check()
        assertTrue(dialog.visible)
    }

    @Test fun watchesOnlyWhileLocked() {
        windows.unlock(hearth)
        assertEquals(emptyList<Boolean>(), watching)
        windows.lock(hearth)
        windows.lock(hearth)
        windows.lock(part)
        windows.unlock(part)
        assertEquals(listOf(true), watching)
        windows.unlock(hearth)
        windows.unlock(hearth)
        assertEquals(listOf(true, false), watching)
    }
}
