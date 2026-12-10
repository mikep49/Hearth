package dev.hearth.casaos.baselineprofile

import androidx.benchmark.macro.MacrobenchmarkScope
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Direction
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until

const val TARGET = "dev.hearth.casaos"

/** Where the stand-in CasaOS server is. 10.0.2.2 is the computer running the emulator. */
private val server: String =
    InstrumentationRegistry.getArguments().getString("server") ?: "10.0.2.2:8765"

private const val WAIT_MS = 15_000L

/** Forgets any server Hearth was signed in to on this device, so the next start signs in to the stand-in. */
fun clearHearth() {
    InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand("pm clear $TARGET").close()
}

/** Starts Hearth and waits until Home is up, signing in to the stand-in server first if it isn't yet. */
fun MacrobenchmarkScope.startAndSignIn() {
    startActivityAndWait()
    device.waitForIdle()
    if (device.hasObject(By.text("Connect"))) device.signIn()
    device.waitFor("CPU") // Home, with the server's numbers in
}

private fun UiDevice.signIn() {
    val fields = findObjects(By.clazz("android.widget.EditText"))
    check(fields.size >= 3) { "Expected the sign-in form, found ${fields.size} text fields" }
    fields[0].text = server
    fields[1].text = "alex"
    fields[2].text = "password" // typed without the keyboard, so nothing covers Connect
    waitFor("Connect").click()
}

/** Home, Apps and Files with some scrolling: the screens people use most. */
fun MacrobenchmarkScope.visitMainScreens() {
    device.waitFor("CPU")
    device.scrollMain()

    device.waitFor("Apps").click()
    device.waitFor("AdGuard Home") // first in A-Z order
    device.scrollMain()

    device.waitFor("Files").click()
    device.waitFor("Documents").click()
    device.waitFor("file-000.txt")
    device.scrollMain()
    device.pressBack() // up to the top folder
    device.waitFor("DATA") // its name in the path bar; the list may be scrolled past Documents
    device.scrollMain()

    device.waitFor("Home").click()
    device.waitFor("CPU")
}

private fun UiDevice.waitFor(text: String) =
    checkNotNull(wait(Until.findObject(By.text(text)), WAIT_MS)) { "\"$text\" didn't show up" }

/** Flings the screen's list down and back up, if it has one. The tallest, so not the path bar in Files. */
private fun UiDevice.scrollMain() {
    val list = findObjects(By.scrollable(true)).maxByOrNull { it.visibleBounds.height() } ?: return
    list.setGestureMargin(displayWidth / 5)
    repeat(2) { list.fling(Direction.DOWN); waitForIdle() }
    repeat(2) { list.fling(Direction.UP); waitForIdle() }
}
