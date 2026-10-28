pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "Stave"
include(":app")
// The notation editor's engine: pure Kotlin, no Android, so it's fast to test.
include(":notation:model")
include(":notation:engrave")
// Playback interpretation: repeats unrolled, tempo map, dynamics and articulations as timed notes.
include(":notation:playback")
// The note player: SoundFont synth in C++ (NDK) through Oboe.
include(":notation:synth")
// Files in and out: MusicXML (.musicxml, .mxl) and Standard MIDI Files.
include(":notation:io")
