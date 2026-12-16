import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// Cle de signature locale (creee par build.ps1, jamais partagee).
val keystoreProps = Properties().apply {
    val f = rootProject.file("keystore/keystore.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}

android {
    namespace = "com.focus.guard"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.focus.guard"
        minSdk = 30
        targetSdk = 35
        versionCode = 9
        versionName = "1.8"
        ndk {
            // Telephones 64 bits seulement (tous ceux sortis depuis 2017 environ, dont le S23+). La version 32 bits
            // de l'IA pesait 13 Mo dans l'APK sans jamais servir.
            abiFilters += listOf("arm64-v8a")
            // Version pour l'emulateur du PC (processeur x86) : gradle assembleRelease -Pemulator
            if (project.hasProperty("emulator")) abiFilters += "x86_64"
        }
    }

    signingConfigs {
        create("release") {
            if (keystoreProps.isNotEmpty()) {
                storeFile = rootProject.file(keystoreProps.getProperty("storeFile"))
                storePassword = keystoreProps.getProperty("storePassword")
                keyAlias = keystoreProps.getProperty("keyAlias")
                keyPassword = keystoreProps.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            // R8 : retire le code jamais appele (surtout dans les bibliotheques de l'interface) et optimise le reste.
            // Les noms sont gardes (proguard-rules.pro) : journaux et erreurs notees restent lisibles.
            // (Pour comparer avec une version non reduite : gradle assembleRelease -PnoShrink)
            val shrink = !project.hasProperty("noShrink")
            isMinifyEnabled = shrink
            isShrinkResources = shrink
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.getByName("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }

    buildFeatures {
        compose = true
        buildConfig = true
    }
    androidResources { noCompress += "onnx" }
    packaging { resources { excludes += "/META-INF/{AL2.0,LGPL2.1}" } }
    lint {
        abortOnError = false
        checkReleaseBuilds = false
    }
}

dependencies {
    implementation(project(":core"))

    val composeBom = platform("androidx.compose:compose-bom:2024.10.01")
    implementation(composeBom)
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-core")

    // IA de detection, executee sur le telephone.
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.20.0")
}
