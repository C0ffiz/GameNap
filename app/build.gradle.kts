plugins {
    alias(libs.plugins.android.application)
}

val appVersion = providers.gradleProperty("app.version").get()
val (vMajor, vMinor, vPatch) = appVersion.split(".").map { it.toInt() }

android {
    namespace = "io.github.c0ffiz.gamenap"
    compileSdk = 36

    defaultConfig {
        applicationId = "io.github.c0ffiz.gamenap"
        minSdk = 24
        targetSdk = 35
        versionCode = 200_000_000 + vMajor * 10_000 + vMinor * 100 + vPatch
        versionName = appVersion
    }

    signingConfigs {
        create("release") {
            val store = System.getenv("ANDROID_KEYSTORE_FILE")
            if (!store.isNullOrEmpty()) {
                storeFile = file(store)
                storePassword = System.getenv("ANDROID_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("ANDROID_KEY_ALIAS")
                keyPassword = System.getenv("ANDROID_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".debug" // installs next to the release app
            versionNameSuffix = "-debug"
        }
        release {
            // No R8: JavaSteam and protobuf rely on reflection, and the APK is only ~12 MB without it.
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("release").takeIf { it.storeFile != null }
        }
    }

    // The UI lives in /ui (plain HTML/CSS/JS) and is shipped as assets.
    sourceSets.getByName("main").assets.srcDir(rootProject.file("ui"))

    buildFeatures { buildConfig = true }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
        isCoreLibraryDesugaringEnabled = true
    }
    packaging {
        resources.excludes += setOf(
            "META-INF/{AL2.0,LGPL2.1,INDEX.LIST,DEPENDENCIES,versions/**}", "META-INF/*.version",
            "**/*.proto", "**/*.kotlin_builtins", "META-INF/*.kotlin_module", "org/bouncycastle/**",
        )
    }
    lint { checkReleaseBuilds = false }
    testOptions.unitTests.isIncludeAndroidResources = true
}

dependencies {
    implementation(project(":core"))
    implementation(libs.bouncycastle)
    implementation(libs.webkit) // a browser profile per account
    implementation(libs.coroutines.android) // Dispatchers.Main
    coreLibraryDesugaring(libs.desugar)
    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
}
