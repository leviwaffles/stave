plugins {
    alias(libs.plugins.kotlin.jvm)
}

// Pure Kotlin (no Android): MusicXML and MIDI files in and out, tested on the plain JVM.
java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
}

dependencies {
    api(project(":notation:model"))
    // MIDI export plays the score through the interpreter (repeats unrolled, dynamics as velocity).
    api(project(":notation:playback"))
    testImplementation(libs.junit)
    // The corpus test also lays out and plays every file it reads.
    testImplementation(project(":notation:engrave"))
}
