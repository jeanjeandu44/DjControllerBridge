plugins {
    alias(libs.plugins.android.application)
}

android {
    namespace = "com.example.djcontrollerbridge"
    compileSdk = 34 // STABLE Android 14 //
        // }

        defaultConfig {
            applicationId = "com.example.djcontrollerbridge"
            minSdk = 26
            targetSdk = 34 // STABLE Android 14 (Crucial for metadata)
            versionCode = 1
            versionName = "1.0"

            testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        }

        buildTypes {
            release {
                isMinifyEnabled = false
                proguardFiles(
                    getDefaultProguardFile("proguard-android-optimize.txt"),
                    "proguard-rules.pro"
                )
            }
        }
        compileOptions {
            sourceCompatibility = JavaVersion.VERSION_11
            targetCompatibility = JavaVersion.VERSION_11
        }
    }

dependencies {
// This is the core library that contains it
    implementation("androidx.activity:activity-ktx:1.9.0") // Check for latest version

    // OR simply having this (which most apps do) is enough:
    implementation("androidx.appcompat:appcompat:1.6.1")

    // If using it inside a Fragment, you need this:
    implementation("androidx.fragment:fragment-ktx:1.7.0")

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.appcompat)
    implementation(libs.material)
    implementation(libs.androidx.activity)
    implementation(libs.androidx.constraintlayout)
    testImplementation(libs.junit)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.espresso.core)
// The Magic Library that bypasses Samsung's Driver
// THE FIX:
    implementation("com.github.kshoji:USB-MIDI-Driver:v0.1.12") {
        exclude(group = "jp.kshoji", module = "javax-sound-midi")
    }
    // This empty dependency tricks Gradle into thinking the missing library is present
    implementation(files())
}