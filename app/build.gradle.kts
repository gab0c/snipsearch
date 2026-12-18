plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "com.snipsearch"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.snipsearch"
        minSdk = 36
        targetSdk = 37
        versionCode = 1
        versionName = "0.1.0"
        testInstrumentationRunner = "com.snipsearch.textsuite.TextSuiteInstrumentation"
    }

    sourceSets {
        getByName("test").kotlin.directories.add("src/textSuiteShared/kotlin")
        getByName("androidTest").kotlin.directories.add("src/textSuiteShared/kotlin")
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
    }

    // ONNX models stay uncompressed so the app can load them through local asset descriptors.
    // Translation packs (.bin, .spm) are memory-mapped in place, so they stay uncompressed too.
    androidResources {
        noCompress += listOf("onnx", "txt", "bin", "spm")
    }

    // The Play-encrypted dependency block breaks F-Droid / Obtainium / apksigcopier reproducibility.
    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }

    splits {
        abi {
            isEnable = true
            reset()
            include("arm64-v8a", "x86_64")
            isUniversalApk = true
        }
    }

    packaging {
        jniLibs {
            // Uncompressed, page-aligned .so packaging is required for 16KB page sizes.
            useLegacyPackaging = false
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            // AGP would embed the git revision, or an error marker when built from a git worktree
            // or source archive, so the APK bytes would depend on how the source was checked out.
            vcsInfo.include = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
        }
        // Release code for phone testing. GrapheneOS disables the JIT and ART only verifies a
        // debuggable app, so a debug build runs interpreted and stutters. The debug key lets this
        // build install over a debug build; it is never a release.
        create("dogfood") {
            initWith(getByName("release"))
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    // On-device translation for phone testing: the generated graphs, plus any language packs fetched with
    // scripts/fetch-translation-packs.py into the git-ignored translation-packs/. Release builds get neither.
    for (buildType in listOf("debug", "dogfood")) {
        sourceSets.getByName(buildType).assets.directories.addAll(listOf("src/translation/assets", "translation-packs"))
    }

    lint {
        abortOnError = true
        warningsAsErrors = false
        error += setOf(
            "ExportedService",
            "UnsafeImplicitIntentLaunch",
            "TrustAllX509TrustManager",
            "BadHostnameVerifier",
            "SetJavaScriptEnabled",
            "HardcodedDebugMode",
        )
    }

    testOptions {
        unitTests.isIncludeAndroidResources = true
    }
}

tasks.withType<org.gradle.api.tasks.testing.Test>().configureEach {
    maxHeapSize = "2g"
    // Robolectric reflects through JDK internals while initializing Android classes on newer JDKs.
    jvmArgs("--add-exports=java.base/jdk.internal.access=ALL-UNNAMED")
}

tasks.withType<AbstractArchiveTask>().configureEach {
    isPreserveFileTimestamps = false
    isReproducibleFileOrder = true
}

dependencies {
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.material3)

    implementation(libs.zxing.core)
    implementation(libs.onnxruntime.android)
    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
    testImplementation(libs.robolectric.android.all.instrumented)
}
