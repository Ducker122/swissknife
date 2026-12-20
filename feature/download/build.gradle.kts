plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.android)
}

android {
    namespace = "com.swissknife.feature.download"
    compileSdk = 35
    defaultConfig { minSdk = 29 }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin { jvmToolchain(17) }

dependencies {
    api(project(":core:pipeline"))
    implementation(libs.kotlinx.coroutines.android)
    // TODO(roadmap 5): youtubedl-android (yt-dlp + Python + FFmpeg) with its self-updater.
    //  This module is only linked into the `full` flavor — never add it to `store`.
}
