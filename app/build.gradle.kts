plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp)
    alias(libs.plugins.hilt)
}

android {
    namespace = "com.swissknife.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.swissknife.app" // working name TBD
        minSdk = 29 // scoped storage / MediaStore RELATIVE_PATH without storage permissions
        targetSdk = 35
        versionCode = 1
        versionName = "0.1.0"
    }

    flavorDimensions += "distribution"
    productFlavors {
        create("store") {
            dimension = "distribution"
            // Play build: no downloader module, no executable-code updates.
        }
        create("full") {
            dimension = "distribution"
            applicationIdSuffix = ".full"
            versionNameSuffix = "-full"
            // Off-store build (site / GitHub Releases / F-Droid). Per-ABI splits are enabled
            // with -Pabisplits once native libs (FFmpeg, yt-dlp) land, see below.
        }
    }

    // ABI splits are global in AGP, so they're opt-in for release builds of `full`:
    //   ./gradlew :app:assembleFullRelease -Pabisplits
    if (project.hasProperty("abisplits")) {
        splits {
            abi {
                isEnable = true
                reset()
                include("arm64-v8a", "armeabi-v7a", "x86_64")
                isUniversalApk = false
            }
        }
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
    buildFeatures { compose = true }
}

kotlin { jvmToolchain(17) }

dependencies {
    implementation(project(":core:pipeline"))
    implementation(project(":engine:media"))
    // Smart-crop preview player (Apache-2.0, same Media3 release as the Transformer).
    implementation(libs.media3.exoplayer)
    implementation(project(":engine:vision"))
    implementation(project(":engine:speech"))
    "fullImplementation"(project(":feature:download"))
    // Store build only: ML Kit Subject Segmentation (Google Play services, proprietary ML Kit terms)
    // as an alternative cutout engine to compare with U²-Net. Never in `full` (F-Droid / no GMS).
    "storeImplementation"(libs.mlkit.subject.segmentation)

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.tooling.preview)
    implementation(libs.compose.material3)
    debugImplementation(libs.compose.ui.tooling)

    implementation(libs.hilt.android)
    ksp(libs.hilt.compiler)
    implementation(libs.hilt.navigation.compose)

    testImplementation(libs.junit)
}
