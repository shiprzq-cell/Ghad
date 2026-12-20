plugins {
    id("com.android.application")
}

android {
    namespace = "com.ghad.app"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.ghad.app"
        minSdk = 26
        targetSdk = 33
        versionCode = 1
        versionName = "1.0"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            isShrinkResources = false
        }
        debug {
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
        }
    }
}

// Deliberately zero third-party dependencies: the app uses only platform APIs.
// (Test-only libraries never ship in the APK.)
dependencies {
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.12.2")
}

// Keep the forked test worker lean: this machine has little RAM and
// Robolectric's framework jar is large.
tasks.withType<Test> {
    maxHeapSize = "512m"
}
