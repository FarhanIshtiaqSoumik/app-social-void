import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
    alias(libs.plugins.hilt)
}

// ---------------------------------------------------------------------------------------------
// Build configuration is read from environment variables (GitHub Actions) or from an optional
// local file `android/local-config.properties` (never committed). Nothing secret is hardcoded.
// ---------------------------------------------------------------------------------------------
val localConfig = Properties().apply {
    val f = rootProject.file("local-config.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}

fun cfg(name: String, default: String = ""): String =
    (System.getenv(name) ?: localConfig.getProperty(name) ?: default).trim()

fun quoted(value: String): String = "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\""

val apiBaseUrl = cfg("SV_API_BASE_URL", "https://social-void-api.example.workers.dev").trimEnd('/')
val versionNameValue = cfg("SV_VERSION_NAME", "1.0.0")
val versionCodeValue = cfg("SV_VERSION_CODE", "1").toIntOrNull() ?: 1

android {
    namespace = "com.socialvoid.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.socialvoid.app"
        minSdk = 26
        targetSdk = 35
        versionCode = versionCodeValue
        versionName = versionNameValue
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        vectorDrawables { useSupportLibrary = true }

        buildConfigField("String", "API_BASE_URL", quoted(apiBaseUrl))
        buildConfigField("String", "WS_BASE_URL", quoted(apiBaseUrl.replaceFirst("https://", "wss://").replaceFirst("http://", "ws://")))
        buildConfigField("String", "GOOGLE_WEB_CLIENT_ID", quoted(cfg("SV_GOOGLE_WEB_CLIENT_ID")))
        buildConfigField("String", "PUBLIC_WEB_BASE", quoted(cfg("SV_PUBLIC_WEB_BASE", apiBaseUrl)))

        // Hosts for the share-link and email-action intent filters.
        val publicWeb = cfg("SV_PUBLIC_WEB_BASE", apiBaseUrl)
        val firebaseProject = cfg("SV_FIREBASE_PROJECT_ID")
        manifestPlaceholders["publicWebHost"] = publicWeb.substringAfter("://").substringBefore("/").ifBlank { "socialvoid.invalid" }
        manifestPlaceholders["firebaseAuthHost"] = if (firebaseProject.isBlank()) "auth.socialvoid.invalid" else "$firebaseProject.firebaseapp.com"

        // Firebase is configured from build values instead of google-services.json so that the
        // app can be built in CI from simple repository secrets. These resource names are the
        // exact names Firebase's automatic initialisation reads.
        resValue("string", "google_app_id", cfg("SV_FIREBASE_APP_ID"))
        resValue("string", "google_api_key", cfg("SV_FIREBASE_API_KEY"))
        resValue("string", "gcm_defaultSenderId", cfg("SV_FIREBASE_SENDER_ID"))
        resValue("string", "project_id", cfg("SV_FIREBASE_PROJECT_ID"))
        resValue("string", "google_storage_bucket", cfg("SV_FIREBASE_STORAGE_BUCKET"))
        resValue("string", "default_web_client_id", cfg("SV_GOOGLE_WEB_CLIENT_ID"))
    }

    signingConfigs {
        create("release") {
            val path = cfg("SV_KEYSTORE_PATH")
            if (path.isNotEmpty() && file(path).exists()) {
                storeFile = file(path)
                storePassword = cfg("SV_KEYSTORE_PASSWORD")
                keyAlias = cfg("SV_KEY_ALIAS", "socialvoid")
                keyPassword = cfg("SV_KEY_PASSWORD", cfg("SV_KEYSTORE_PASSWORD"))
                storeType = "pkcs12"
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            val release = signingConfigs.getByName("release")
            signingConfig = if (release.storeFile != null) release else null
        }
        debug {
            // Same application id as release so one Firebase Android app covers both builds.
            versionNameSuffix = "-debug"
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
        freeCompilerArgs += listOf(
            "-opt-in=androidx.compose.material3.ExperimentalMaterial3Api",
            "-opt-in=androidx.compose.foundation.ExperimentalFoundationApi",
            "-opt-in=kotlinx.coroutines.ExperimentalCoroutinesApi",
            "-opt-in=kotlinx.coroutines.FlowPreview",
        )
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    packaging {
        resources { excludes += "/META-INF/{AL2.0,LGPL2.1}" }
    }
    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.splashscreen)

    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.graphics)
    implementation(libs.compose.ui.tooling.preview)
    implementation(libs.compose.foundation)
    implementation(libs.compose.material3)
    implementation(libs.compose.material.icons)
    debugImplementation(libs.compose.ui.tooling)
    debugImplementation(libs.compose.ui.test.manifest)

    implementation(libs.lifecycle.runtime.compose)
    implementation(libs.lifecycle.viewmodel.compose)
    implementation(libs.lifecycle.process)
    implementation(libs.navigation.compose)

    implementation(libs.hilt.android)
    ksp(libs.hilt.compiler)
    implementation(libs.hilt.navigation.compose)
    implementation(libs.hilt.work)
    ksp(libs.hilt.androidx.compiler)

    implementation(libs.room.runtime)
    implementation(libs.room.ktx)
    ksp(libs.room.compiler)

    implementation(libs.datastore.preferences)
    implementation(libs.work.runtime)

    implementation(libs.retrofit)
    implementation(libs.retrofit.serialization)
    implementation(libs.okhttp)
    implementation(libs.okhttp.logging)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.coroutines.play.services)

    implementation(libs.coil.compose)
    implementation(libs.coil.gif)
    implementation(libs.coil.video)
    implementation(libs.media3.exoplayer)
    implementation(libs.media3.ui)

    implementation(platform(libs.firebase.bom))
    implementation(libs.firebase.auth)
    implementation(libs.firebase.messaging)
    implementation(libs.credentials)
    implementation(libs.credentials.play.services)
    implementation(libs.googleid)

    testImplementation(libs.junit)
    testImplementation(libs.mockk)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.okhttp.mockwebserver)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.espresso.core)
    androidTestImplementation(platform(libs.compose.bom))
    androidTestImplementation(libs.compose.ui.test.junit4)
}
