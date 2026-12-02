plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp)
}

android {
    namespace = "com.studyplanner.app"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.studyplanner.app"
        minSdk = 29
        targetSdk = 36
        versionCode = 9
        versionName = "0.5.1"
    }

    buildTypes {
        // LiteRT-LM ships native code for these two only. Release is a phone-only build, so it keeps arm64 and
        // drops the ~22 MB x86_64 copy; debug keeps x86_64 so the emulator can still run the app.
        debug {
            ndk { abiFilters += listOf("arm64-v8a", "x86_64") }
        }
        release {
            ndk { abiFilters += "arm64-v8a" }
            // Signed with Gradle's own debug key, the same one the installed 0.1.0 APK was signed with,
            // so it installs over it as an update. Use a private key before publishing the app anywhere.
            signingConfig = signingConfigs.getByName("debug")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlin {
        compilerOptions {
            jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
        }
    }
    buildFeatures {
        compose = true
    }
}

dependencies {
    implementation(libs.core.ktx)
    implementation(libs.activity.compose)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.graphics)
    implementation(libs.compose.ui.tooling.preview)
    implementation(libs.compose.material3)
    implementation(libs.compose.material.icons)
    debugImplementation(libs.compose.ui.tooling)

    implementation(libs.lifecycle.runtime.compose)
    implementation(libs.lifecycle.viewmodel.compose)
    implementation(libs.lifecycle.service)
    implementation(libs.navigation.compose)

    implementation(libs.room.runtime)
    implementation(libs.room.ktx)
    ksp(libs.room.compiler)

    implementation(libs.media3.exoplayer)
    implementation(libs.media3.session)
    implementation(libs.work.runtime.ktx)
    implementation(libs.biometric)
    // biometric 1.1.0 brings Fragment 1.2.5, which mishandles registerForActivityResult; use a current one.
    implementation(libs.fragment.ktx)
    implementation(libs.tink.android)
    implementation(libs.datastore.preferences)
    implementation(libs.coroutines.android)
    implementation(libs.okhttp)
    implementation(libs.jsoup)
    // The on-phone models, Qwen3.5 and FunctionGemma (Settings > On-phone AI). Its native libraries are the bulk of the larger APK.
    implementation(libs.litertlm)

    // The in-app camera: photos are taken into memory and encrypted straight into the vault.
    implementation(libs.camera.camera2)
    implementation(libs.camera.lifecycle)
    implementation(libs.camera.view)
    // Vault videos: recorded into memory (a memfd), then encrypted into the vault.
    implementation(libs.camera.video)
    // Reads the rotation stored in imported photos, so the vault shows them the right way up.
    implementation(libs.exifinterface)

    testImplementation(libs.junit)
    testImplementation(libs.json.test)
    // A real SQLite on the desktop JVM, so the database migration can be run against actual tables in a unit test.
    testImplementation(libs.sqlite.jdbc)
}
