plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}
android {
    namespace = "com.honorassistant.audiolab"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.honorassistant.audiolab.v41"
        minSdk = 31
        targetSdk = 33
        versionCode = 6
        versionName = "0.4.1"
        ndk { abiFilters += "arm64-v8a" }
    }
    androidResources { noCompress += listOf("onnx", "bin") }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}
dependencies {
    implementation(files("libs/sherpa-onnx-2.0.4.aar"))
    testImplementation("junit:junit:4.13.2")
}
