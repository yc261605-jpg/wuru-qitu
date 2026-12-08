import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

val localProperties = Properties().apply {
    val file = rootProject.file("local.properties")
    if (file.exists()) {
        file.inputStream().use { load(it) }
    }
}

val rawMapsApiKey: String = localProperties.getProperty("MAPS_API_KEY")?.trim().orEmpty()
val isMapsApiKeyConfigured: Boolean = rawMapsApiKey.isNotBlank() &&
    !rawMapsApiKey.startsWith("YOUR_", ignoreCase = true)

fun optionalLocalProperty(name: String): String {
    val value = localProperties.getProperty(name)?.trim().orEmpty()
    return if (value.startsWith("YOUR_", ignoreCase = true)) "" else value
}

fun asBuildConfigString(value: String): String =
    "\"${value.replace("\\", "\\\\").replace("\"", "\\\"")}\""

val publicEdition = true
// M2.2：個人固定簽章（選填；四欄齊全且金鑰檔存在才掛載到 release）
val signingStorePath: String = optionalLocalProperty("SIGNING_STORE_FILE")
val signingStorePassword: String = optionalLocalProperty("SIGNING_STORE_PASSWORD")
val signingKeyAlias: String = optionalLocalProperty("SIGNING_KEY_ALIAS")
val signingKeyPassword: String = optionalLocalProperty("SIGNING_KEY_PASSWORD")
val hasPersonalSigning: Boolean =
    listOf(signingStorePath, signingStorePassword, signingKeyAlias, signingKeyPassword).all { it.isNotBlank() } &&
        rootProject.file(signingStorePath).isFile

// M2.2：打包腳本以 -P 覆寫版本號，讓 APK 內版本與 Release 標籤一致
val versionCodeOverride: Int? = providers.gradleProperty("motonav.versionCode").orNull?.let { raw ->
    requireNotNull(raw.toIntOrNull()?.takeIf { it > 0 }) { "motonav.versionCode 必須為正整數" }
}
val versionNameOverride: String? = providers.gradleProperty("motonav.versionName").orNull
    ?.trim()
    ?.takeIf { it.isNotEmpty() }

android {
    namespace = "com.motonav.app"
    compileSdk {
        version = release(libs.versions.compileSdk.get().toInt()) {
            minorApiLevel = libs.versions.compileSdkMinor.get().toInt()
        }
    }

    defaultConfig {
        applicationId = "com.motonav.app"
        minSdk = libs.versions.minSdk.get().toInt()
        targetSdk = libs.versions.targetSdk.get().toInt()
        versionCode = versionCodeOverride ?: 20
        versionName = versionNameOverride ?: "1.9.3"

        buildConfigField("boolean", "IS_PUBLIC_EDITION", publicEdition.toString())
        buildConfigField("boolean", "IS_FEEDBACK_ENABLED", publicEdition.toString())

        manifestPlaceholders["MAPS_API_KEY"] = if (publicEdition) "" else rawMapsApiKey
        buildConfigField("String", "MAPS_API_KEY", asBuildConfigString(if (publicEdition) "" else rawMapsApiKey))
        buildConfigField("boolean", "IS_MAPS_API_KEY_CONFIGURED", (!publicEdition && isMapsApiKeyConfigured).toString())
    }

    signingConfigs {
        if (hasPersonalSigning) {
            create("release") {
                storeFile = rootProject.file(signingStorePath)
                storePassword = signingStorePassword
                keyAlias = signingKeyAlias
                keyPassword = signingKeyPassword
            }
        }
    }

    flavorDimensions += "engine"
    productFlavors {
        create("navsdk") {
            dimension = "engine"
            buildConfigField("String", "ENGINE_FLAVOR", "\"navsdk\"")
        }
        create("fallback") {
            dimension = "engine"
            if (publicEdition) {
                manifestPlaceholders["MAPS_API_KEY"] = optionalLocalProperty("PUBLIC_MAPS_DISPLAY_KEY")
            }
            buildConfigField("String", "ENGINE_FLAVOR", "\"fallback\"")
        }
    }

    buildTypes {
        release {
            if (hasPersonalSigning) {
                signingConfig = signingConfigs.getByName("release")
            }
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
        isCoreLibraryDesugaringEnabled = true
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }

    testOptions {
        unitTests.isIncludeAndroidResources = true
    }
}

configurations.configureEach {
    if (name.contains("navsdk", ignoreCase = true)) {
        exclude(group = "com.google.android.gms", module = "play-services-maps")
    }
}

dependencies {
    implementation(project(":core:model"))
    implementation(project(":core:nav-api"))
    implementation(project(":core:data"))
    implementation(project(":feature:speedcam"))
    implementation(project(":car"))

    "navsdkImplementation"(project(":engine:navsdk")) {
        exclude(group = "com.google.android.gms", module = "play-services-maps")
    }
    "fallbackImplementation"(project(":engine:fallback"))

    "navsdkImplementation"(libs.google.navigation.sdk) {
        exclude(group = "com.google.android.gms", module = "play-services-maps")
    }
    "fallbackImplementation"(libs.google.play.services.maps)

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.work.runtime.ktx)
    implementation(libs.androidx.car.app)
    implementation(libs.androidx.car.app.projected)
    implementation(libs.kotlinx.coroutines.android)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.extended)
    debugImplementation(libs.androidx.compose.ui.tooling)

    coreLibraryDesugaring(libs.desugar.jdk.libs.nio)

    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.androidx.datastore.preferences)
}

// v1.8.0：預覽截圖測試只在帶 -Pmotonav.previewDir=<資料夾> 時輸出圖檔，平常略過
tasks.withType<Test>().configureEach {
    providers.gradleProperty("motonav.previewDir").orNull?.let { systemProperty("motonav.previewDir", it) }
}
