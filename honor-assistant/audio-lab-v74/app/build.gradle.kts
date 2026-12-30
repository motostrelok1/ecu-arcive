plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}
android {
    namespace = "com.honorassistant.audiolab"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.honorassistant.audiolab.v74"
        minSdk = 31
        targetSdk = 33
        versionCode = 20
        versionName = "0.7.4"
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
    implementation("com.alphacephei:vosk-android:0.3.47@aar")
    implementation("net.java.dev.jna:jna:5.13.0@aar")
    testImplementation("junit:junit:4.13.2")
}
