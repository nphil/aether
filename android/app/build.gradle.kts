import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.compose.compiler)
    alias(libs.plugins.roborazzi)
}

val brandProps = Properties().apply {
    val f = rootProject.file("../brand/brand.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}

val brandName = brandProps.getProperty("name", "Thermal Studio").trim()
val brandSlug = brandProps.getProperty("slug", "thermalstudio").trim()
val brandTagline = brandProps.getProperty("tagline", "Precision thermal imaging").trim()
val brandRepo = brandProps.getProperty("repo", "nphil/thermal").trim()
val brandAppId = brandProps.getProperty("applicationId", "net.nateshome.thermal").trim()

val versionProps = Properties().apply {
    val f = rootProject.file("version.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}

fun git(vararg args: String): String? = runCatching {
    val exec = providers.exec {
        commandLine("git", *args)
        workingDir = rootProject.projectDir
        isIgnoreExitValue = true
    }
    if (exec.result.get().exitValue != 0) null
    else exec.standardOutput.asText.get().trim().ifEmpty { null }
}.getOrNull()

val appVersionName: String = (System.getenv("AETHER_VERSION_NAME")
    ?: versionProps.getProperty("version")
    ?: "1.0.0").trim()

val appVersionCode: Int = (System.getenv("AETHER_VERSION_CODE")?.toIntOrNull()
    ?: git("rev-list", "--count", "HEAD")?.toIntOrNull()?.coerceAtLeast(1)
    ?: 1)

android {
    namespace = "net.nateshome.thermal"
    compileSdk = 36
    ndkVersion = "28.2.13676358"

    defaultConfig {
        applicationId = brandAppId
        minSdk = 29
        targetSdk = 36
        versionCode = appVersionCode
        versionName = appVersionName
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        resValue("string", "app_name", brandName)
        buildConfigField("String", "APP_DISPLAY_NAME", "\"$brandName\"")
        buildConfigField("String", "APP_SLUG", "\"$brandSlug\"")
        buildConfigField("String", "APP_TAGLINE", "\"$brandTagline\"")
        buildConfigField("String", "APP_REPO", "\"$brandRepo\"")

        ndk {
            abiFilters += "arm64-v8a"
        }

        externalNativeBuild {
            cmake {
                cppFlags += listOf("-std=c++20", "-O3", "-fexceptions", "-fno-omit-frame-pointer")
                arguments += listOf("-DANDROID_STL=c++_shared")
            }
        }

        vectorDrawables { useSupportLibrary = true }
        androidResources { localeFilters += listOf("en") }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    val ksPath = System.getenv("AETHER_KEYSTORE")
    val ksPassword = System.getenv("AETHER_KEYSTORE_PASSWORD")
    signingConfigs {
        if (!ksPath.isNullOrBlank() && file(ksPath).exists()) {
            create("release") {
                storeFile = file(ksPath)
                storePassword = ksPassword
                keyAlias = System.getenv("AETHER_KEY_ALIAS")?.takeIf { it.isNotBlank() } ?: "release"
                keyPassword = System.getenv("AETHER_KEY_PASSWORD")?.takeIf { it.isNotBlank() } ?: ksPassword
                enableV1Signing = false
                enableV2Signing = true
                enableV3Signing = true
                enableV4Signing = false
            }
        }
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
            isMinifyEnabled = false
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
        }
    }

    splits {
        abi {
            isEnable = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlin {
        compilerOptions {
            jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    packaging {
        jniLibs {
            // FastRPC loads Qualcomm Hexagon HTP skel libraries (libQnnHtpV79Skel.so)
            // from real extracted files via ADSP_LIBRARY_PATH, just like HomeBoy.
            useLegacyPackaging = true
            pickFirsts += listOf("**/libc++_shared.so")
        }
        resources {
            excludes += listOf(
                "META-INF/LICENSE*",
                "META-INF/NOTICE*"
            )
        }
    }

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
        }
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.splashscreen)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.coroutines.android)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.compose.animation)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.extended)
    implementation(libs.androidx.compose.material3.adaptive)
    implementation(libs.androidx.compose.material3.navigation.suite)
    debugImplementation(libs.androidx.compose.ui.tooling)
    debugImplementation(libs.androidx.compose.ui.test.manifest)

    implementation(libs.androidx.camera.core)
    implementation(libs.androidx.camera.camera2)
    implementation(libs.androidx.camera.lifecycle)

    implementation(libs.onnxruntime.android.qnn)
    implementation(libs.libsu.core)
    implementation(libs.libsu.io)
    compileOnly(libs.libxposed.api)

    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
    testImplementation(libs.roborazzi)
    testImplementation(libs.roborazzi.compose)
    testImplementation(libs.androidx.compose.ui.test.junit4)
    testRuntimeOnly(libs.robolectric.android.all)
}
