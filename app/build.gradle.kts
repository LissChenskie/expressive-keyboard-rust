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
    // cargo-ndk discovers Cargo.toml from its working directory.
    workingDir(rootProject.file("rust-core"))
    commandLine(
        "cargo", "ndk",
        "-t", "arm64-v8a",
        "-t", "armeabi-v7a",
        "--platform", "29",
        "-o", rootProject.file("app/src/main/jniLibs").absolutePath,
        "build", "--release"
    )
}

tasks.named("preBuild").configure {
    dependsOn(buildRustCore)
}

dependencies {
    implementation("com.google.mlkit:translate:17.0.3")
}
