plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "org.strophe.spike2"
    compileSdk = 35

    defaultConfig {
        applicationId = "org.strophe.spike2"
        minSdk = 29
        targetSdk = 35
        versionCode = 1
        versionName = "0.1.0"
    }

    buildTypes {
        debug {
            isDebuggable = true
        }
        release {
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    sourceSets {
        getByName("main") {
            // Compile the patched NSH Android Java runtime (including WebBox,
            // WebDownloads, ProfileBinding and ProfilePermissions) from the fork.
            java.srcDirs("src/main/java", "../../vendor/nsh/crates/nsh-platform-android/java")
        }
    }
}

dependencies {
    implementation("androidx.webkit:webkit:1.12.1")
}
