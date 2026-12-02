plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.tigerworkshop.sms2telegramreader"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.tigerworkshop.sms2telegramreader"
        minSdk = 26 // TDLib prebuilt AAR (io.github.tdlib-android:core) requires API 26+
        targetSdk = 36
        versionCode = 4
        versionName = "3.1.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        // Ship only the architectures real phones use. TDLib's .so is
        // ~25 MB per ABI; including x86/x86_64 (emulators/Chromebooks)
        // would bloat the APK from ~45 MB to ~94 MB for no benefit here.
        ndk {
            abiFilters += listOf("arm64-v8a", "armeabi-v7a")
        }
    }

    buildTypes {
        release {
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

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        viewBinding = true
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.constraintlayout:constraintlayout:2.1.4")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")

    // TDLib (Telegram client library) — prebuilt AARs in app/libs/, from
    // the tdlib-android v0.1.1 GitHub release (TDLib 1.8.64). Local files
    // are used because Gradle cannot fetch from Maven Central through
    // this workspace's egress proxy (HTTP 403), while curl can; the
    // AARs' SHA-256 matches the release's checksums.txt, and the four
    // libtdjni.so files inside are byte-identical to the Maven Central
    // core 0.1.1 AAR. Prefer the Maven Central coordinates below when
    // building on a machine with normal Maven access:
    //   implementation("io.github.tdlib-android:core:0.1.1")
    //   implementation("io.github.tdlib-android:ktx:0.1.1")
    implementation(files("libs/core-release.aar"))
    implementation(files("libs/ktx-release.aar"))

    testImplementation("junit:junit:4.13.2")
}
