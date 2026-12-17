plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.ali.callcaptions"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.ali.callcaptions"
        minSdk = 26
        targetSdk = 35
        versionCode = 4
        versionName = "0.4-sherpa"
        ndk { abiFilters += listOf("arm64-v8a") }
    }
    signingConfigs {
        getByName("debug") {
            // Old-style (v1) signature too, so every installer finds one
            enableV1Signing = true
            enableV2Signing = true
        }
    }
    buildTypes {
        release { isMinifyEnabled = false }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    androidResources { noCompress += listOf("onnx") }
}

dependencies {
    implementation("com.google.mlkit:translate:17.0.3")
    // sherpa-onnx speech engine (downloaded into app/libs by the build workflow)
    implementation(files("libs/sherpa-onnx.aar"))
}
