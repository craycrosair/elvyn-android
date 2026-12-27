plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

// Adds the end-to-end self-test to the release build. Only scripts/emulator_self_test.sh sets it.
val selfTest = (findProperty("elvyn.selfTest") as String?).toBoolean()

android {
    namespace = "com.elvyn.app"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.elvyn.app"
        minSdk = 28
        targetSdk = 36
        versionCode = 1
        versionName = "0.1.0-alpha1"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        val requestedAbis = (findProperty("elvyn.abis") as String?)
            ?.split(",")
            ?.map { it.trim() }
            ?.filter { it.isNotEmpty() }
            ?.takeIf { it.isNotEmpty() }
            ?: listOf("arm64-v8a", "x86_64")

        ndk {
            abiFilters += requestedAbis
        }
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
            isDebuggable = true
            isMinifyEnabled = false
        }
        release {
            // Note: unsigned / not production-signed without explicit owner approval.
            isMinifyEnabled = true
            isShrinkResources = true
            ndk {
                debugSymbolLevel = "SYMBOL_TABLE"
            }
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            if (selfTest) {
                // An emulator installs only signed packages. This is the machine's own throwaway debug key.
                signingConfig = signingConfigs.getByName("debug")
                applicationIdSuffix = ".selftest"
            }
        }
    }

    if (selfTest) {
        sourceSets.getByName("release") {
            manifest.srcFile("src/selftest/AndroidManifest.xml")
            kotlin.srcDir("src/selftest/kotlin")
            assets.srcDir("src/selftest/assets")
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    packaging {
        jniLibs {
            useLegacyPackaging = false
        }
        resources {
            excludes += listOf(
                "/META-INF/{AL2.0,LGPL2.1}",
                "META-INF/DEPENDENCIES",
                "META-INF/NOTICE*",
                "META-INF/LICENSE*",
                // Dead PQC lookup tables pulled transitively by pdfbox-android (4.15 MB compressed, unused for PDF text extraction)
                "org/bouncycastle/pqc/**",
            )
        }
    }
}

dependencies {
    implementation(project(":core:common"))
    implementation(project(":core:security"))
    implementation(project(":core:database"))
    implementation(project(":core:inference"))
    implementation(project(":core:models"))
    implementation(project(":core:memory"))
    implementation(project(":core:documents"))
    implementation(project(":core:agent"))
    implementation(project(":core:designsystem"))

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.navigation.compose)
    // work-runtime-ktx intentionally omitted until Tier 1 idle batch extraction (LIM-009) is scheduled;
    // removes unused WAKE_LOCK, RECEIVE_BOOT_COMPLETED, FOREGROUND_SERVICE permissions & boot receivers.
    implementation(libs.kotlinx.coroutines.android)

    debugImplementation(libs.androidx.compose.ui.tooling)
    testImplementation(libs.junit)
}
