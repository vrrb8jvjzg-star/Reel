import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

val buildNumber = (System.getenv("GITHUB_RUN_NUMBER") ?: "1").toInt()

android {
    namespace = "com.reel.tv"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.reel.tv"
        minSdk = 25
        targetSdk = 34
        versionCode = buildNumber
        // Shown to you: a plain count of releases (1.1.1, 1.1.2, …). The hidden build number above keeps rising for updates.
        versionName = "1.1.${System.getenv("VERSION_SEQ") ?: "0"}"
        // owner/repo of the GitHub repo that builds this app, so it can check for updates.
        buildConfigField("String", "GITHUB_REPO", "\"${System.getenv("GITHUB_REPOSITORY") ?: ""}\"")
    }

    // Personal sideload app: one fixed key so every new build installs over the last one.
    signingConfigs {
        create("reel") {
            storeFile = file("reel.keystore")
            storePassword = "reelreel"
            keyAlias = "reel"
            keyPassword = "reelreel"
        }
    }

    buildTypes {
        release {
            // R8 optimises the code (Compose in particular runs far smoother optimised); names are kept
            // (no obfuscation) and the libraries that rely on reflection are kept whole, see proguard-rules.pro.
            isMinifyEnabled = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.getByName("reel")
        }
        debug {
            signingConfig = signingConfigs.getByName("reel")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
        isCoreLibraryDesugaringEnabled = true
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    lint {
        checkReleaseBuilds = false
        abortOnError = false
    }

    packaging {
        // TVs are ARM only: the text reader's other versions would just make the app bigger.
        jniLibs { excludes += setOf("lib/x86/libmlkit*", "lib/x86_64/libmlkit*") }
        resources {
            excludes += setOf("/META-INF/{AL2.0,LGPL2.1}", "META-INF/DEPENDENCIES", "META-INF/INDEX.LIST", "META-INF/versions/9/OSGI-INF/MANIFEST.MF", "META-INF/*.kotlin_module.bak")
        }
    }
}

kotlin {
    compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
}

dependencies {
    val media3 = "1.9.0"
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs_nio:2.1.5")

    implementation("androidx.core:core-ktx:1.16.0")
    // Lets Fire TV pre-compile the app on install, so scrolling is smooth from the first launch.
    implementation("androidx.profileinstaller:profileinstaller:1.4.1")
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.9.1")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.1")

    implementation(platform("androidx.compose:compose-bom:2025.06.00"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-core")

    implementation("androidx.media3:media3-exoplayer:$media3")
    implementation("androidx.media3:media3-exoplayer-hls:$media3")
    implementation("androidx.media3:media3-ui:$media3")
    implementation("androidx.media3:media3-datasource-okhttp:$media3")
    // FFmpeg audio decoders (TrueHD, DTS, DTS-HD, AC3/EAC3 fallback) when the TV can't pass them through
    implementation("org.jellyfin.media3:media3-ffmpeg-decoder:$media3+1")

    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("io.coil-kt:coil-compose:2.7.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")

    // Reads words drawn into the picture, on the TV itself, so foreign parts are never subtitled twice
    implementation("com.google.mlkit:text-recognition:16.0.1")

    // YouTube trailer stream extraction (no Google services on Fire TV)
    implementation("com.github.TeamNewPipe:NewPipeExtractor:v0.26.5")
}
