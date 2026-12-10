package dev.hearth.casaos.baselineprofile

import androidx.benchmark.macro.junit4.BaselineProfileRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Records the code Hearth runs at startup and on its main screens. Run with
 * `./gradlew :app:generateBaselineProfile` while the stand-in server is up (see README.md).
 */
@RunWith(AndroidJUnit4::class)
class BaselineProfileGenerator {
    @get:Rule
    val rule = BaselineProfileRule()

    @Before
    fun signOut() = clearHearth()

    /** Opening Hearth to Home. Also goes into the startup profile, which lays out the dex files. */
    @Test
    fun startup() = rule.collect(TARGET, includeInStartupProfile = true) {
        pressHome()
        startAndSignIn()
    }

    @Test
    fun mainScreens() = rule.collect(TARGET) {
        pressHome()
        startAndSignIn()
        visitMainScreens()
    }
}
