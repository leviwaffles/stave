plugins {
    alias(libs.plugins.kotlin.jvm)
}

// Pure Kotlin (no Android): playback interpretation runs and is tested on the plain JVM.
java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
}

dependencies {
    api(project(":notation:model"))
    testImplementation(libs.junit)
}
