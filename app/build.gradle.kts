plugins { id("com.android.application") }

// Mosaic: music and video. Everything it does lives in :media; this module only makes the app out of it.
android {
    namespace = "com.grove.music.app"
    compileSdk { version = release(37) { minorApiLevel = 2 } }
    ndkVersion = "29.0.14206865"
    defaultConfig {
        applicationId = "com.grove.music" // never changes, so every build installs as an update
        minSdk = 35
        targetSdk = 36
        versionCode = 200 + (System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull() ?: 0)
        versionName = "2.1." + (System.getenv("GITHUB_RUN_NUMBER") ?: "0")
        ndk { abiFilters += "arm64-v8a" }
    }
    signingConfigs {
        create("grove") { storeFile = file("grove.jks"); storePassword = "grovemusic"; keyAlias = "grove"; keyPassword = "grovemusic" }
    }
    buildTypes {
        getByName("release") {
            isMinifyEnabled = true
            isShrinkResources = true
            signingConfig = signingConfigs.getByName("grove")
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
        }
    }
    androidResources { localeFilters += "en" }
    packaging {
        // packed inside the installer: about half the size to download
        dex { useLegacyPackaging = true }
        jniLibs { useLegacyPackaging = true; pickFirsts += "lib/*/libc++_shared.so" }
        resources { excludes += setOf("kotlin-tooling-metadata.json", "META-INF/**/*.properties", "META-INF/*.version", "META-INF/DEPENDENCIES", "META-INF/LICENSE*", "META-INF/NOTICE*") }
    }
    dependenciesInfo { includeInApk = false }
    compileOptions { isCoreLibraryDesugaringEnabled = true }
    lint { abortOnError = false; checkReleaseBuilds = false }
}

dependencies {
    implementation(project(":media"))
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs:2.1.5")
}
