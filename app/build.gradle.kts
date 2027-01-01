plugins {
    id("com.android.application")
}

android {
    namespace = "com.portalmuse.gadget"
    compileSdk = 35
    ndkVersion = "28.2.13676358"

    defaultConfig {
        applicationId = "com.portalmuse.gadget"
        minSdk = 29
        // Meta's "portal" skill recommends 29, the version of the Portal 10".
        targetSdk = 29
        // Raise it for each release: it is how the app knows a newer one. See tools/release.sh.
        versionCode = 34
        versionName = "1.0.0"
        // Where the app looks for its updates. A fork builds with -PupdateRepository=owner/name.
        val updates = providers.gradleProperty("updateRepository").getOrElse("ThatMuch/Muse_portal")
        require(Regex("[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+").matches(updates)) { "updateRepository: owner/name" }
        buildConfigField("String", "UPDATE_REPOSITORY", "\"$updates\"")

        ndk {
            abiFilters += "arm64-v8a"
        }
    }

    // The "Hey Muse" detector; run tools/prepare-wakeword.sh first.
    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    buildFeatures {
        buildConfig = true
    }

    buildTypes {
        release {
            // The same key as the development build: updating keeps the pairing and settings. The app is never
            // published; what changes is that it is no longer debuggable.
            signingConfig = signingConfigs.getByName("debug")
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    lint {
        // App installed by hand, never published on a store.
        disable += "ExpiredTargetSdkVersion"
    }

    // The optional speech model for a wake phrase of one's own; see tools/prepare-wake-phrase.sh.
    sourceSets.getByName("main").assets.srcDir(rootProject.file("third_party/vosk/assets"))
    // Optional personal wake-verify model. Absent unless tools/prepare-wake-verify.sh copied one in.
    // third_party/ is gitignored, so the model is not part of the repository.
    val verifyAssets = rootProject.file("third_party/wake-verify/assets")
    if (verifyAssets.isDirectory) {
        sourceSets.getByName("main").assets.srcDir(verifyAssets)
    }

    packaging {
        resources.excludes += "META-INF/versions/9/OSGI-INF/MANIFEST.MF"
    }
}

dependencies {
    implementation(project(":core"))
    // The wake phrase of one's own: offline speech recognition (Apache 2.0) and the library it calls through.
    implementation("com.alphacephei:vosk-android:0.3.75@aar")
    implementation("net.java.dev.jna:jna:5.18.1@aar")
    // Second-stage wake check, only after Vosk accepts and only when that setting is on.
    // Apache 2.0. The model file itself is not shipped; see docs/wake-verify.md.
    implementation("org.tensorflow:tensorflow-lite:2.16.1")
}
