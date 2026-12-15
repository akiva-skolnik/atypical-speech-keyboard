plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Personal settings live in .env at the project root (gitignored; see .env.example).
fun env(key: String, default: String = ""): String = rootProject.file(".env").takeIf { it.exists() }?.readLines()
    ?.firstOrNull { it.startsWith("$key=") }?.substringAfter("=")?.trim()?.trim('"', '\'')?.ifEmpty { null } ?: default

// Gemini TTS key (GOOGLE_KEY). It is baked into the APK: don't share an APK built with your key.
// Empty = always use the phone's own voice.
val geminiKey = env("GOOGLE_KEY")
// PIN for the hidden settings screen (3-second press on the top bar). Default 1234.
val settingsPin = env("SETTINGS_PIN")
// Application id and launcher name. Keep the id stable once installed: a new id is a new app (new permissions, data).
val appId = env("APP_ID", "org.atypicalspeech.voice")
val appName = env("APP_NAME", "מדברים")

android {
    namespace = "org.atypicalspeech.voice"
    compileSdk = 34

    defaultConfig {
        applicationId = appId
        minSdk = 26
        // 29 keeps legacy file access to WhatsApp's media folder on Android 10 (requestLegacyExternalStorage).
        // Sideloaded only, so the Play Store's target-SDK rule doesn't apply.
        targetSdk = 29
        versionCode = 1
        versionName = "0.1"
        ndk { abiFilters += listOf("arm64-v8a", "x86_64") }
        buildConfigField("String", "GEMINI_KEY", "\"$geminiKey\"")
        buildConfigField("String", "SETTINGS_PIN", "\"$settingsPin\"")
        resValue("string", "app_name", appName)
    }
    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("debug")
        }
    }
    // An optional WhatsApp companion executable (not part of this repo) would ship as
    // jniLibs/arm64-v8a/libwabridge.so and run as a process: native libs must be extracted to be executable.
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures { buildConfig = true }
    packaging { jniLibs { useLegacyPackaging = true } }
    lint { abortOnError = false; disable += "ExpiredTargetSdkVersion" }
}

dependencies {
    implementation(files("libs/sherpa-onnx-2.0.3.aar"))
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.7.3")
    implementation("androidx.core:core:1.12.0")
}
