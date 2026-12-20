plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.android)
}

android {
    namespace = "com.swissknife.engine.media"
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
    implementation(libs.media3.transformer)
    implementation(libs.media3.effect)
    implementation(libs.media3.common)
    implementation(libs.androidx.annotation)
    implementation(libs.kotlinx.coroutines.android)
    // TODO(roadmap 2): FFmpeg fallback engine — arthenica ffmpeg-kit is retired; use a maintained fork or custom build.
    //  LGPL-only FFmpeg build: no x264/x265 (GPL encoders); video encoding goes through Media3 hardware encoders.
}
