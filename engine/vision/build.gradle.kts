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
    // .tflite models are downloaded at runtime (GitHub release models-v1), never bundled.
}

kotlin { jvmToolchain(17) }

dependencies {
    api(project(":core:pipeline"))
    implementation(libs.kotlinx.coroutines.android)
    // LiteRT (Apache-2.0): classic Interpreter API, CPU/XNNPACK, no Play Services. Both flavors.
    implementation(libs.litert)
    // Models: U²-Net / U²-Netp only. IS-Net, BRIA RMBG and anything trained on DIS5K are
    // excluded for licence reasons (see CLAUDE.md). Check every model licence before adding it.

    testImplementation(libs.junit)
}
