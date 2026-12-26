plugins {
    id("com.android.application")
}

// "GroveMedia Car": plays your phone's videos in Android Auto (picture only while parked).
// A separate small app, because Android Auto shows only one entry per app and GroveMedia's is the music player.
android {
    namespace = "com.grove.mediacar"
    compileSdk { version = release(37) { minorApiLevel = 2 } }
    defaultConfig {
        minSdk = 26
        targetSdk = 36
        applicationId = "com.grove.mediacar"
        versionCode = 1 + (System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull() ?: 0)
        versionName = "1.0." + (System.getenv("GITHUB_RUN_NUMBER") ?: "0")
    }
    signingConfigs {
        create("grove") {
            storeFile = file("../app/grove.jks")
            storePassword = "grovemusic"
            keyAlias = "grove"
            keyPassword = "grovemusic"
        }
    }
    buildTypes {
        getByName("release") { signingConfig = signingConfigs.getByName("grove"); isMinifyEnabled = false }
    }
    lint { abortOnError = false; checkReleaseBuilds = false }
}

dependencies {
    implementation("androidx.car.app:app:1.4.0")
    implementation("androidx.media3:media3-exoplayer:1.8.0")
    implementation("androidx.core:core-ktx:1.17.0")
}
