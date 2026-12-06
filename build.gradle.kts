plugins {
    // v0.9.1 launch fixes: AGP 8.13 + Kotlin 2.1 so the app can compile and target Android 16 (API 36), which Google Play
    // requires for new apps since Aug 31, 2026.
    id("com.android.application") version "8.13.2" apply false
    id("org.jetbrains.kotlin.android") version "2.1.21" apply false
}
