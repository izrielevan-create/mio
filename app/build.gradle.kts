import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.projectmio.app"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.projectmio.app"
        minSdk = 29
        targetSdk = 36
        versionCode = 35
        versionName = "0.9.10"
        // Build-time config (config/store.properties). No secrets live here: the app never bakes a provider key.
        val cfg = Properties().also { p -> rootProject.file("config/store.properties").takeIf { it.isFile }?.inputStream()?.use { p.load(it) } }
        fun conf(k: String, d: String = "") = (cfg.getProperty(k) ?: d).trim().replace("\\", "").replace("\"", "")
        buildConfigField("String", "REPORT_EMAIL", "\"${conf("reportEmail")}\"")
        buildConfigField("String", "REPORT_URL", "\"${conf("reportUrl")}\"")
        buildConfigField("String", "PROXY_URL", "\"${conf("proxyUrl")}\"")
        buildConfigField("boolean", "STORE", "true")
        buildConfigField("boolean", "PRIVATE_BUILD", "false")
        buildConfigField("boolean", "DEV_TOOLS", "false")
        // Provider keys are never compiled in. Chat goes through your own proxy (server/proxy) or a key typed at runtime.
        buildConfigField("String", "XAI_KEY", "\"\"")
        buildConfigField("String", "FAL_KEY", "\"\"")
    }
    buildTypes {
        release {
            isMinifyEnabled = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures { buildConfig = true }
    testOptions { unitTests { isReturnDefaultValues = true; isIncludeAndroidResources = true } }
}

dependencies {
    implementation("androidx.core:core-ktx:1.12.0")
    implementation("androidx.appcompat:appcompat:1.6.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.7.3")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20231013")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.7.3")
}
