plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "com.elvyn.core.security"
    compileSdk = 36

    defaultConfig {
        minSdk = 28
        consumerProguardFiles("consumer-rules.pro")
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    api(project(":core:common"))
    implementation(libs.androidx.core.ktx)

    testImplementation(libs.junit)
}
