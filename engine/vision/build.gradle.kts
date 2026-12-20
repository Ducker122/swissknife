plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.android)
}

android {
    namespace = "com.swissknife.engine.vision"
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
    // TODO(roadmap 3/4): ML Kit Subject Segmentation or U²-Net (Apache-2.0) via LiteRT; face/person tracking.
    //  Do NOT use BRIA RMBG-1.4/2.0 (non-commercial licence). Check every model licence before adding it.
}
