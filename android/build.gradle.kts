plugins {
    id("com.android.application") version "9.5.3" apply false
    // Has to be the Kotlin version the app is built with; kept below 2.4.30
    // until CodeQL's Kotlin extractor supports 2.5.
    id("org.jetbrains.kotlin.plugin.compose") version "2.4.21" apply false
}
