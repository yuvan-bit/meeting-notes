import java.io.FileInputStream
import java.util.Properties
import java.net.URI

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
}

val keystorePropertiesFile = rootProject.file("keystore.properties")
val emulatorTestBuild = providers.gradleProperty("emulatorTest").orNull == "true"
val publicBaseUrl = providers.gradleProperty("publicBaseUrl")
    .orElse(providers.environmentVariable("MEETING_PUBLIC_BASE_URL")).orNull.orEmpty().trim().trimEnd('/')
if (publicBaseUrl.isNotBlank()) {
    val endpoint = runCatching { URI(publicBaseUrl) }.getOrNull()
    require(endpoint != null && endpoint.scheme == "https" && !endpoint.host.isNullOrBlank() &&
        endpoint.rawUserInfo == null && endpoint.rawQuery == null && endpoint.rawFragment == null &&
        (endpoint.port == -1 || endpoint.port in 1..65535) &&
        Regex("(?:/[A-Za-z0-9_-]+)*").matches(endpoint.rawPath.orEmpty())) {
        "publicBaseUrl must use HTTPS and optional plain path segments without credentials, query, fragment, dot segments or escapes."
    }
}
if (emulatorTestBuild && gradle.startParameter.taskNames.any { it.contains("release", ignoreCase = true) }) {
    throw GradleException("-PemulatorTest=true is only for debug emulator builds; release ABI must stay arm64-v8a.")
}
val keystoreProperties = Properties().apply {
    if (keystorePropertiesFile.exists()) {
        FileInputStream(keystorePropertiesFile).use { load(it) }
    }
}

android {
    namespace = "com.meetingnotes.app"
    compileSdk = 35

    signingConfigs {
        if (keystorePropertiesFile.exists()) {
            create("release") {
                storeFile = rootProject.file(keystoreProperties.getProperty("storeFile"))
                storePassword = keystoreProperties.getProperty("storePassword")
                keyAlias = keystoreProperties.getProperty("keyAlias")
                keyPassword = keystoreProperties.getProperty("keyPassword")
            }
        }
    }

    defaultConfig {
        applicationId = "com.meetingnotes.app"
        minSdk = 26
        targetSdk = 35
        versionCode = 28
        versionName = "0.4.18"
        buildConfigField("String", "PUBLIC_BASE_URL", "\"${publicBaseUrl.replace("\\", "\\\\").replace("\"", "\\\"")}\"")
        buildConfigField(
            "boolean",
            "COURSE_UI_PREVIEW",
            (providers.gradleProperty("courseUiPreview").orNull == "true").toString(),
        )
        buildConfigField(
            "boolean",
            "PORTAL_UI_PREVIEW",
            (providers.gradleProperty("portalUiPreview").orNull == "true").toString(),
        )
        // OCR 依赖的 onnxruntime 自带四种 ABI；本应用只装在这台 arm64 主力手机上，避免安装包膨胀到约 63 MB。
        ndk {
            abiFilters += if (emulatorTestBuild) {
                listOf("arm64-v8a", "x86_64")
            } else {
                listOf("arm64-v8a")
            }
        }
    }

    // The device replay runner requires a separate sandbox and never runs against the installed app.
    if (providers.gradleProperty("isolatedReplay").orNull == "true") {
        defaultConfig.testInstrumentationRunner = "com.meetingnotes.app.ReplayInstrumentation"
        buildTypes.getByName("debug") {
            applicationIdSuffix = ".replay"
        }
    }
    if (providers.gradleProperty("portalQrProbe").orNull == "true") {
        defaultConfig.testInstrumentationRunner = "com.meetingnotes.app.PortalQrInstrumentation"
        buildTypes.getByName("debug") {
            applicationIdSuffix = ".portalprobe"
        }
    }
    // A disposable, separately signed UI canvas package for visual QA. It never
    // shares preferences, credentials, databases or recordings with the main app.
    if (providers.gradleProperty("cutawayUiPreview").orNull == "true") {
        defaultConfig.testInstrumentationRunner = "com.meetingnotes.app.CutawayUiPreviewInstrumentation"
        buildTypes.getByName("debug") {
            applicationIdSuffix = ".cutawaypreview"
        }
    }

    buildTypes {
        release {
            if (keystorePropertiesFile.exists()) {
                signingConfig = signingConfigs.getByName("release")
            }
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    packaging {
        jniLibs.useLegacyPackaging = true
        resources.excludes += "/META-INF/{AL2.0,LGPL2.1}"
    }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2024.10.01"))
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.6")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.navigation:navigation-compose:2.8.4")
    implementation("androidx.work:work-runtime-ktx:2.10.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.24.3")
    testRuntimeOnly("com.microsoft.onnxruntime:onnxruntime:1.24.3")
    implementation("io.noties.markwon:core:4.6.2")
    implementation("io.noties.markwon:ext-tables:4.6.2")

    debugImplementation("androidx.compose.ui:ui-tooling")
    testImplementation("junit:junit:4.13.2")
}
