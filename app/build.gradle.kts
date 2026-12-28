plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
    id("com.google.devtools.ksp")
    id("com.google.dagger.hilt.android")
}

fun buildConfigString(propertyName: String): String {
    val value = (project.findProperty(propertyName) as String?)
        ?: System.getenv(propertyName.replace('.', '_').uppercase())
        ?: ""
    val escaped = value.replace("\\", "\\\\").replace("\"", "\\\"")
    return "\"$escaped\""
}

val releaseKeystorePath: String? =
    System.getenv("VIBEDROID_RELEASE_STORE_FILE")
        ?: (project.findProperty("vibedroid.releaseStoreFile") as String?)
val releaseStorePassword: String? =
    System.getenv("VIBEDROID_RELEASE_STORE_PASSWORD")
        ?: (project.findProperty("vibedroid.releaseStorePassword") as String?)
val releaseKeyAlias: String =
    System.getenv("VIBEDROID_RELEASE_KEY_ALIAS")
        ?: (project.findProperty("vibedroid.releaseKeyAlias") as String?)
        ?: "vibedroid"

android {
    namespace = "dev.vibedroid.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "dev.vibedroid.app"
        minSdk = 28
        targetSdk = 35
        versionCode = 1
        versionName = "0.1.0"

        // Only 64-bit ARM devices are supported: the bundled Bun, PRoot and Alpine rootfs are aarch64.
        ndk {
            abiFilters += listOf("arm64-v8a")
        }

        buildConfigField("String", "GITHUB_CLIENT_ID", buildConfigString("vibedroid.githubClientId"))
        buildConfigField("String", "GITLAB_CLIENT_ID", buildConfigString("vibedroid.gitlabClientId"))
    }

    signingConfigs {
        // Stable release key supplied by CI secrets (VIBEDROID_KEYSTORE_BASE64 /
        // VIBEDROID_KEYSTORE_PASSWORD) or Gradle properties for local builds. Using a
        // stable key is required so new APKs can be installed over previous versions.
        if (!releaseKeystorePath.isNullOrBlank() && !releaseStorePassword.isNullOrBlank()) {
            create("release") {
                storeFile = file(releaseKeystorePath)
                storePassword = releaseStorePassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseStorePassword
                storeType = "PKCS12"
            }
        }
    }

    buildTypes {
        debug {
            isMinifyEnabled = false
        }
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.findByName("release")
                ?: signingConfigs.getByName("debug")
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
        resources {
            excludes += setOf(
                "META-INF/AL2.0",
                "META-INF/LGPL2.1",
                "META-INF/DEPENDENCIES",
                "META-INF/INDEX.LIST",
                "META-INF/io.netty.versions.properties",
            )
        }
        jniLibs {
            // CRITICAL: extract libbun.so / libproot.so / libproot-loader.so / libtalloc.so into
            // nativeLibraryDir so ProcessBuilder can execute them on Android 10+ (W^X).
            useLegacyPackaging = true
        }
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2025.10.00")
    implementation(composeBom)
    androidTestImplementation(composeBom)

    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    debugImplementation("androidx.compose.ui:ui-tooling")

    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.navigation:navigation-compose:2.8.9")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.datastore:datastore-preferences:1.1.3")
    implementation("androidx.security:security-crypto:1.1.0-alpha06")
    implementation("androidx.browser:browser:1.8.0")

    implementation("com.google.dagger:hilt-android:2.56.2")
    ksp("com.google.dagger:hilt-android-compiler:2.56.2")
    implementation("androidx.hilt:hilt-navigation-compose:1.2.0")

    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.1")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.8.0")

    implementation("io.ktor:ktor-client-core:3.1.3")
    implementation("io.ktor:ktor-client-okhttp:3.1.3")
    implementation("io.ktor:ktor-client-content-negotiation:3.1.3")
    implementation("io.ktor:ktor-serialization-kotlinx-json:3.1.3")

    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("org.apache.commons:commons-compress:1.27.1")
}
