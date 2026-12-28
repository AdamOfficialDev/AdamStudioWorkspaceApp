plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.compose.compiler)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
}

android {
    namespace = "com.adamstudio.workspace"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.aistudio.adamstudio.kxmzpq"
        minSdk = 26
        targetSdk = 36
        versionCode = 1
        versionName = "1.0.0"

        vectorDrawables {
            useSupportLibrary = true
        }
    }

    signingConfigs {
        create("debugConfig") {
            storeFile = rootProject.file("debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
        create("release") {
            val envKeystorePath = System.getenv("RELEASE_KEYSTORE_PATH")
            val candidateFile = if (!envKeystorePath.isNullOrBlank()) {
                file(envKeystorePath)
            } else {
                rootProject.file("release.keystore")
            }
            if (candidateFile.exists()) {
                storeFile = candidateFile
                storePassword = System.getenv("RELEASE_KEYSTORE_PASSWORD") ?: "adamstudio"
                keyAlias = System.getenv("RELEASE_KEY_ALIAS") ?: "adamstudio"
                keyPassword = System.getenv("RELEASE_KEY_PASSWORD") ?: "adamstudio"
            } else {
                storeFile = rootProject.file("debug.keystore")
                storePassword = "android"
                keyAlias = "androiddebugkey"
                keyPassword = "android"
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            signingConfig = signingConfigs.getByName("release")
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
        debug {
            signingConfig = signingConfigs.getByName("debugConfig")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    packaging {
        resources {
            excludes += setOf(
                "/META-INF/{AL2.0,LGPL2.1}",
                "/META-INF/DEPENDENCIES",
                "/META-INF/INDEX.LIST",
                "/META-INF/LICENSE*",
                "/META-INF/NOTICE*",
                "/META-INF/versions/9/OSGI-INF/MANIFEST.MF",
            )
        }
    }

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
            all { test ->
                val repoUrl = providers.systemProperty("robolectric.dependency.repo.url").orNull
                    ?: if (providers.environmentVariable("CI").orNull == "true") {
                        "https://maven-central.storage-download.googleapis.com/maven2"
                    } else {
                        null
                    }
                if (!repoUrl.isNullOrBlank()) {
                    test.systemProperty("robolectric.dependency.repo.url", repoUrl)
                    test.systemProperty(
                        "robolectric.dependency.repo.id",
                        providers.systemProperty("robolectric.dependency.repo.id").orNull ?: "maven-central-gcs"
                    )
                }
            }
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    val composeBom = platform(libs.androidx.compose.bom)
    implementation(composeBom)

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.core.splashscreen)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.work.runtime.ktx)

    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.extended)
    implementation(libs.androidx.compose.material3.adaptive)
    debugImplementation(libs.androidx.compose.ui.tooling)
    debugImplementation(libs.androidx.compose.ui.test.manifest)

    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    ksp(libs.androidx.room.compiler)

    implementation(libs.androidx.datastore.preferences)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.okhttp)

    implementation(libs.coil.compose)
    implementation(libs.coil.svg)
    // implementation(libs.coil.network.okhttp) // Unused: StudioMediaImage loads local Files & decoded Base64 bytes only
    implementation(libs.sora.editor)
    implementation(libs.sora.language.textmate)
    implementation(libs.java.diff.utils)
    implementation(libs.tink.android)
    implementation(libs.vico.compose.m3)
    implementation(libs.eclipse.jgit)
    implementation(libs.zoomable)
    implementation(libs.jlatexmath.android)
    implementation(libs.androidx.biometric)
    implementation(libs.androidx.webkit)
    implementation(libs.androidx.media3.exoplayer)
    implementation(libs.androidx.media3.ui)
    implementation(libs.stream.webrtc.android)

    testImplementation(libs.junit)
    testImplementation(libs.json)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.compose.ui.test.junit4)
}
