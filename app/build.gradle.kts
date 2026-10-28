import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
    alias(libs.plugins.hilt)
    alias(libs.plugins.room)
    alias(libs.plugins.roborazzi)
}

android {
    namespace = "com.stave"
    compileSdk {
        version = release(37)
    }
    // The NDK that built :notation:synth; also strips its debug symbols from the app.
    ndkVersion = "29.0.14206865"

    defaultConfig {
        applicationId = "com.stave"
        minSdk = 26
        targetSdk = 37
        versionCode = 1
        versionName = "0.1"
    }

    // Signing: every app's key lives in ~/.android/keys/ on this PC. Stave.properties there names
    // this app's keystore and passwords. It replaces the default debug key, and release builds use
    // it too, so debug and release builds install over each other on the phone.
    val appKey = File(System.getProperty("user.home"), ".android/keys/Stave.properties")
    if (appKey.exists()) {
        val key = Properties().apply { appKey.inputStream().use { load(it) } }
        signingConfigs.getByName("debug") {
            storeFile = File(key.getProperty("storeFile"))
            storePassword = key.getProperty("storePassword")
            keyAlias = key.getProperty("keyAlias")
            keyPassword = key.getProperty("keyPassword")
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.getByName("debug") // this app's key, see above
        }
        // Release code with the debug key and its own id: installs beside the real app to measure speed.
        create("bench") {
            initWith(getByName("release"))
            applicationIdSuffix = ".bench"
            signingConfig = signingConfigs.getByName("debug")
            matchingFallbacks += "release"
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
    }

    testOptions {
        unitTests.isIncludeAndroidResources = true
        unitTests.all {
            if (project.hasProperty("screenshots")) {
                it.systemProperty("screenshots", "true")
                it.systemProperty("screenshotDir", layout.buildDirectory.dir("screenshots").get().asFile.path)
            }
            // -PrealImages=<folder>: check auto-crop on real pages by eye (MusicBoundsTest).
            project.findProperty("realImages")?.let { dir -> it.systemProperty("stave.realImages", dir.toString()) }
        }
    }
}

// Room migration tests (Robolectric reads the debug app's assets) need the exported schemas.
// Debug builds only: a few KB of JSON, never shipped in release.
android {
    sourceSets.getByName("debug").assets.srcDir("$projectDir/schemas")
}

room {
    schemaDirectory("$projectDir/schemas")
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.service)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.compose.animation)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.icons.extended)

    implementation(libs.androidx.navigation.compose)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.kotlinx.serialization.json)

    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    ksp(libs.androidx.room.compiler)

    implementation(libs.hilt.android)
    ksp(libs.hilt.compiler)
    implementation(libs.androidx.hilt.navigation.compose)

    implementation(libs.coil.compose)
    implementation(libs.reorderable)

    implementation(libs.androidx.work.runtime)
    // The notation editor's engine (pure Kotlin modules).
    implementation(project(":notation:engrave"))
    implementation(project(":notation:synth"))
    implementation(project(":notation:io"))
    implementation(libs.androidx.glance.appwidget)
    // Installs the baseline profile (src/main/baseline-prof.txt) on devices without Play Store compilation.
    implementation(libs.androidx.profileinstaller)
    implementation(libs.androidx.hilt.work)
    ksp(libs.androidx.hilt.compiler)

    implementation(libs.mlkit.document.scanner)
    implementation(libs.mlkit.text.recognition)
    implementation(libs.kotlinx.coroutines.play.services)

    // Hands-free page turns (front camera + face detection).
    implementation(libs.camerax.camera2)
    implementation(libs.camerax.lifecycle)
    implementation(libs.mlkit.face.detection)

    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.androidx.work.testing)
    testImplementation(libs.androidx.room.testing)
    testImplementation(platform(libs.androidx.compose.bom))
    testImplementation(libs.androidx.compose.ui.test.junit4)
    // Golden screenshots (engraving, Input Deck): ./gradlew recordRoborazziDebug / verifyRoborazziDebug
    testImplementation(libs.roborazzi)
    testImplementation(libs.roborazzi.compose)
    testImplementation(libs.roborazzi.junit)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
}

// Golden images live with the tests so they're reviewed and committed like code.
roborazzi {
    outputDir.set(file("src/test/goldens"))
}
