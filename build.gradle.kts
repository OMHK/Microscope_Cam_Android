plugins {
    id("com.android.application") version "8.13.2" apply false
    id("org.jetbrains.kotlin.android") version "2.2.10" apply false
    // Kotlin 2.0+ moved the Compose compiler out of AGP's
    // composeOptions.kotlinCompilerExtensionVersion into this separate
    // plugin — required once Kotlin is bumped past 1.9.x.
    id("org.jetbrains.kotlin.plugin.compose") version "2.2.10" apply false
}
