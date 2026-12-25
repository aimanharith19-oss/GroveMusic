plugins {
    alias(mihonx.plugins.android.library)
    alias(mihonx.plugins.compose)
}

// GroveMedia: music & video (the original Grove Music app), included in the Grove Book app
android {
    namespace = "com.grove.music"
    defaultConfig { consumerProguardFiles("consumer-rules.pro") }
    // Chromaprint (audio fingerprint) for recognising songs by their sound
    externalNativeBuild { cmake { path = file("src/main/cpp/CMakeLists.txt") } }
}

dependencies {
    implementation("org.videolan.android:libvlc-all:3.7.7")
    // VLC's real video player (VideoLAN source, unchanged)
    api("org.videolan.grove:vlc-android:3.7.2") // api: the app's data binding must see VLC's layouts
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.animation)
    api("androidx.compose.material:material-icons-extended:1.7.8") // the comics pages use the same icons
    implementation(libs.androidx.activity.compose)
    implementation("androidx.lifecycle:lifecycle-viewmodel-ktx:2.9.4")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.4")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.9.4")
    implementation("androidx.core:core-ktx:1.17.0")
    implementation("androidx.media3:media3-exoplayer:1.8.0")
    implementation("androidx.media3:media3-session:1.8.0")
    implementation("androidx.media3:media3-ui:1.8.0")
    implementation("net.jthink:jaudiotagger:3.0.1")
    implementation("androidx.documentfile:documentfile:1.1.0")
    implementation("io.coil-kt:coil-compose:2.7.0")
    implementation(libs.androidx.work)
    implementation(libs.androidx.webkit)
    implementation("org.apache.commons:commons-compress:1.28.0") // unpacks the reading voice
}
