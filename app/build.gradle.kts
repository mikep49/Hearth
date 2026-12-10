import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.baselineprofile)
}

android {
    namespace = "dev.hearth.casaos"
    compileSdk = 37

    defaultConfig {
        applicationId = "dev.hearth.casaos"
        minSdk = 29
        targetSdk = 36
        versionCode = 22
        versionName = "2.3.0"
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
        jniLibs { excludes += "**/libtermux.so" }
    }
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
