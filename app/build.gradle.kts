plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.lev.expressive"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.lev.expressive"
        minSdk = 29
        targetSdk = 34
        versionCode = 1
        versionName = "1.0"
    }
    signingConfigs {
        getByName("debug") {
            storeFile = file("debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}


// Build the native Rust text-ranking core for supported Android ABIs.
val buildRustCore by tasks.registering(Exec::class) {
    workingDir(rootProject.projectDir)
    commandLine(
        "cargo", "ndk",
        "-t", "arm64-v8a",
        "-t", "armeabi-v7a",
        "--platform", "29",
        "-o", "app/src/main/jniLibs",
        "build", "--release",
        "--manifest-path", "rust-core/Cargo.toml"
    )
}

tasks.named("preBuild").configure {
    dependsOn(buildRustCore)
}
