import java.util.Properties
import javax.inject.Inject

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.baselineprofile)
}

android {
    namespace = "dev.hearth.casaos"
    compileSdk = 37
    ndkVersion = "29.0.14206865" // compiles the C that comes with the Go code in tailnet/

    defaultConfig {
        applicationId = "dev.hearth.casaos"
        minSdk = 29
        targetSdk = 36
        versionCode = 23
        versionName = "2.4.0"
    }

    // The release key lives outside the repo. Point the "hearth.signing" Gradle property
    // (e.g. in ~/.gradle/gradle.properties) or the HEARTH_SIGNING env var at its keystore.properties.
    // Without it, release builds are left unsigned, which is what F-Droid's build server expects.
    val signingFile = (findProperty("hearth.signing") as String? ?: System.getenv("HEARTH_SIGNING"))
        ?.let { file(it) }
        ?.takeIf { it.isFile }
    val releaseSigning = signingFile?.let { f ->
        val props = Properties().apply { f.inputStream().use { load(it) } }
        signingConfigs.create("release") {
            storeFile = file(props.getProperty("storeFile"))
            storePassword = props.getProperty("storePassword")
            keyAlias = props.getProperty("keyAlias")
            keyPassword = props.getProperty("keyPassword")
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            signingConfig = releaseSigning
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    // Leave out the Google-signed dependency list AGP adds to APKs; F-Droid doesn't allow it.
    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }

    packaging {
        // The emulator library ships a JNI helper for spawning local processes; the app only talks to remote shells.
        jniLibs {
            excludes += "**/libtermux.so"
            // Keeps the library of Hearth's own Tailscale compressed in the APK, which makes the download a lot smaller.
            useLegacyPackaging = true
        }
    }
}

/**
 * Builds Hearth's own Tailscale device, the Go code in tailnet/, into libtailnet.so for each kind of processor. Needs
 * Go (https://go.dev/dl) on the PATH, or where the "hearth.go" Gradle property or the HEARTH_GO env var says it is.
 */
@CacheableTask
abstract class BuildTailnet @Inject constructor(private val exec: ExecOperations) : DefaultTask() {
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val sources: ConfigurableFileCollection

    @get:Internal
    abstract val moduleDir: DirectoryProperty

    @get:Input
    abstract val minSdk: Property<Int>

    /** The version stands for the whole NDK, which is too big to check for changes. */
    @get:Input
    abstract val ndkVersion: Property<String>

    @get:Internal
    abstract val ndkDir: DirectoryProperty

    @get:Internal
    abstract val go: Property<String>

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    private class Abi(val dir: String, val goArch: String, val target: String)

    @TaskAction
    fun build() {
        val os = System.getProperty("os.name").lowercase()
        val windows = "windows" in os
        val host = if (windows) "windows-x86_64" else if ("mac" in os) "darwin-x86_64" else "linux-x86_64"
        val clang = ndkDir.file("toolchains/llvm/prebuilt/$host/bin/clang${if (windows) ".exe" else ""}").get().asFile
        val tags = moduleDir.file("tags.txt").get().asFile.readLines().map { it.trim() }.filter { it.isNotEmpty() }.joinToString(",")
        // Without it, the device tells Tailscale it's an unknown version.
        val version = Regex("""tailscale\.com v(\S+)""").find(moduleDir.file("go.mod").get().asFile.readText())!!.groupValues[1]
        val stamp = "-X tailscale.com/version.longStamp=$version -X tailscale.com/version.shortStamp=$version"
        outputDir.get().asFile.deleteRecursively()
        for (abi in listOf(
            Abi("arm64-v8a", "arm64", "aarch64-linux-android"),
            Abi("armeabi-v7a", "arm", "armv7a-linux-androideabi"),
            Abi("x86_64", "amd64", "x86_64-linux-android"),
        )) {
            val out = outputDir.file("${abi.dir}/libtailnet.so").get().asFile
            out.parentFile.mkdirs()
            try {
                exec.exec {
                    workingDir(moduleDir.get().asFile)
                    environment(
                        mapOf(
                            "GOOS" to "android", "GOARCH" to abi.goArch, "GOARM" to "7", "CGO_ENABLED" to "1",
                            "CC" to "\"${clang.path}\" --target=${abi.target}${minSdk.get()}",
                        ),
                    )
                    commandLine(
                        go.get(), "build", "-buildmode=c-shared", "-trimpath", "-buildvcs=false", "-tags", tags,
                        // Android 15 and later can run with memory pages of 16 KB, which the library has to be laid out for.
                        "-ldflags", "-s -w -buildid= $stamp -extldflags=-Wl,-z,max-page-size=16384",
                        "-o", out.path, ".",
                    )
                }
            } catch (e: Exception) {
                throw GradleException(
                    "Couldn't build tailnet/ with \"${go.get()}\". It needs Go 1.21 or later: see \"Building\" in docs/how-it-works.md.", e,
                )
            }
            File(out.path.removeSuffix(".so") + ".h").delete() // the C header Go writes next to it
        }
    }
}

val buildTailnet = tasks.register<BuildTailnet>("buildTailnet") {
    val module = rootProject.layout.projectDirectory.dir("tailnet")
    sources.from(
        fileTree(module) {
            include("*.go", "*.c", "go.mod", "go.sum", "tags.txt")
            exclude("*_test.go")
        },
    )
    moduleDir.set(module)
    minSdk.set(android.defaultConfig.minSdk)
    ndkVersion.set(android.ndkVersion)
    ndkDir.set(androidComponents.sdkComponents.ndkDirectory)
    go.set(providers.gradleProperty("hearth.go").orElse(providers.environmentVariable("HEARTH_GO")).orElse("go"))
}

androidComponents {
    onVariants { it.sources.jniLibs?.addGeneratedSourceDirectory(buildTailnet, BuildTailnet::outputDir) }
}

// The Baseline Profile (src/release/generated/baselineProfiles) is checked in. Builds only read it, so F-Droid
// builds the same APK without a device; see baselineprofile/README.md for making a new one.
baselineProfile {
    automaticGenerationDuringBuild = false
    // Also lays out the dex files so the classes needed at startup sit together.
    dexLayoutOptimization = true
}

// Compile for Java 21 with whatever JDK runs Gradle (21 or newer), so the build never downloads one.
kotlin {
    compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_21) }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.process) // tells the app lock when Hearth goes to the background
    implementation(libs.androidx.biometric) // fingerprint / screen lock prompt for the app lock
    implementation(libs.androidx.fragment)
    implementation(libs.androidx.webkit) // a separate cookie jar per web app, for saved logins
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.icons.extended)
    implementation(libs.okhttp)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.coil.compose)
    implementation(libs.coil.network.okhttp)
    implementation(libs.jsch)
    implementation(libs.bouncycastle) // Ed25519 SSH keys
    implementation(libs.termux.terminal.emulator)
    implementation(libs.snakeyaml.engine) // reads and writes the compose YAML behind an app's settings
    implementation(libs.glance.appwidget) // home screen widgets
    implementation(libs.glance.material3)
    implementation(libs.work.runtime) // newer than the one Glance brings, see libs.versions.toml
    implementation(libs.androidx.profileinstaller)
    baselineProfile(project(":baselineprofile"))
    debugImplementation(libs.androidx.compose.ui.tooling)

    testImplementation(libs.junit)
    testImplementation(libs.okhttp.mockwebserver)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.sshd.core) // in-process SSH server for the shell tests
}
