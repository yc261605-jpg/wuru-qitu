plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "com.motonav.app.engine.navsdk"
    compileSdk {
        version = release(libs.versions.compileSdk.get().toInt()) {
            minorApiLevel = libs.versions.compileSdkMinor.get().toInt()
        }
    }

    defaultConfig {
        minSdk = libs.versions.minSdk.get().toInt()
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
        isCoreLibraryDesugaringEnabled = true
    }
}

configurations.configureEach {
    exclude(group = "com.google.android.gms", module = "play-services-maps")
}

dependencies {
    api(project(":core:model"))
    api(project(":core:nav-api"))
    implementation(project(":core:data"))
    implementation(project(":feature:speedcam"))

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.androidx.car.app)
    implementation(libs.google.navigation.sdk) {
        exclude(group = "com.google.android.gms", module = "play-services-maps")
    }
    implementation(libs.google.play.services.location) {
        exclude(group = "com.google.android.gms", module = "play-services-maps")
    }

    coreLibraryDesugaring(libs.desugar.jdk.libs.nio)

    testImplementation(libs.junit)
}
