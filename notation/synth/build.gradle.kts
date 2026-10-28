plugins {
    alias(libs.plugins.android.library)
}

// The note player: TinySoundFont + stb_vorbis (C, vendored in src/main/cpp/third_party) played
// through Oboe, with the FluidR3Mono General MIDI sounds in assets.
android {
    namespace = "com.stave.notation.synth"
    compileSdk {
        version = release(37)
    }
    ndkVersion = "29.0.14206865"

    defaultConfig {
        minSdk = 26
        externalNativeBuild { cmake { arguments += "-DANDROID_STL=c++_shared" } }
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64") }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.31.6"
        }
    }

    buildFeatures { prefab = true }

    // The SoundFont is already compressed; stored as is, it can be read straight from the APK.
    androidResources { noCompress += "sf3" }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    api(project(":notation:playback"))
    implementation(libs.oboe)
}
