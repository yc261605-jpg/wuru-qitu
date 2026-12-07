plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "com.motonav.app.feature.speedcam"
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
    }

    testOptions {
        unitTests.isIncludeAndroidResources = true
    }
}

dependencies {
    api(project(":core:model"))
    api(project(":core:nav-api"))
    implementation(project(":core:data"))

    implementation(libs.androidx.core.ktx)
    implementation(libs.kotlinx.coroutines.android)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
}

// v1.8.0：預覽截圖測試只在帶 -Pmotonav.previewDir=<資料夾> 時輸出圖檔，平常略過
tasks.withType<Test>().configureEach {
    providers.gradleProperty("motonav.previewDir").orNull?.let { systemProperty("motonav.previewDir", it) }
}
