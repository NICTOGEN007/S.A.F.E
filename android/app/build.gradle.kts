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
        versionCode = 6
        versionName = "0.4.0"
    }

    buildTypes {
        release {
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
}
