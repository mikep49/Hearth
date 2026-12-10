package dev.hearth.casaos.baselineprofile

import androidx.benchmark.macro.BaselineProfileMode
import androidx.benchmark.macro.CompilationMode
import androidx.benchmark.macro.StartupMode
import androidx.benchmark.macro.StartupTimingMetric
import androidx.benchmark.macro.junit4.MacrobenchmarkRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Cold start to Home, signed in to one server, without and with the Baseline Profile. Run with
 * `./gradlew :baselineprofile:connectedBenchmarkReleaseAndroidTest` (see README.md); use a real phone for
 * numbers worth comparing.
 */
@RunWith(AndroidJUnit4::class)
class StartupBenchmark {
    @get:Rule
    val rule = MacrobenchmarkRule()

    @Before
    fun signOut() = clearHearth()

    @Test
    fun withoutProfile() = startup(CompilationMode.None())

    @Test
    fun withProfile() = startup(CompilationMode.Partial(BaselineProfileMode.Require))

    private fun startup(mode: CompilationMode) = rule.measureRepeated(
        packageName = TARGET,
        metrics = listOf(StartupTimingMetric()),
        compilationMode = mode,
        startupMode = StartupMode.COLD,
        iterations = 10,
        setupBlock = {
            // Signs in on the first run; the measured starts then open straight to Home.
            startAndSignIn()
            pressHome()
        },
    ) {
        startAndSignIn()
    }
}
