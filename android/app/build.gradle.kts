plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("io.github.takahirom.roborazzi")
    id("com.github.triplet.play")
}

android {
    namespace = "app.tunestream"
    compileSdk = 36
    buildToolsVersion = "36.0.0"
    ndkVersion = "27.2.12479018" // the NDK from the Nix shell; AGP needs it to extract symbols from the staged .so files
    defaultConfig {
        applicationId = "app.tunestream.android" // app.tunestream is burnt: a deleted Play app keeps its package name forever
        minSdk = 26
        targetSdk = 36
        versionCode = 1000 + gitCommitCount() // history was squashed for the public repo at count 100; Play rejects a number it has seen
        versionName = "0.1+" + gitShortHash()
        ndk {
            abiFilters += listOf("arm64-v8a", "x86_64")
            debugSymbolLevel = "SYMBOL_TABLE" // Play symbolicates native crashes from BUNDLE-METADATA/...debugsymbols
        }
    }
    // Native libs and the 35 MB tune index are staged by ../sync-native.sh, not committed.
    sourceSets["main"].jniLibs.srcDirs("staged/jniLibs")
    sourceSets["main"].assets.srcDirs("staged/assets")
    // Upload key for Play (Play App Signing holds the release key). Set in ~/.gradle/gradle.properties; absent -> unsigned release.
    val keystore = findProperty("TUNESTREAM_KEYSTORE")?.toString()
    if (keystore != null) signingConfigs.create("upload") {
        storeFile = file(keystore)
        storePassword = property("TUNESTREAM_KEYSTORE_PASS").toString()
        keyAlias = property("TUNESTREAM_KEY_ALIAS").toString()
        keyPassword = storePassword
    }
    buildTypes { release {
        isMinifyEnabled = true // JNI is only Detector's external funs, which the default rules keep by name; no reflection
        proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
        signingConfig = signingConfigs.findByName("upload")
    } }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    packaging { jniLibs.useLegacyPackaging = false }
    testOptions.unitTests.isIncludeAndroidResources = true
}

// `gradle publishBundle` uploads the release AAB to the Play internal track; needs the service-account JSON.
play {
    serviceAccountCredentials.set(file(System.getProperty("user.home") + "/.tunestream/play-service-account.json"))
    track.set("internal")
    defaultToAppBundles.set(true)
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.12.01")
    implementation(composeBom)
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.core:core-splashscreen:1.0.1")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-core")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    testImplementation("junit:junit:4.13.2")
    testImplementation("androidx.test:core:1.6.1")
    testImplementation("org.robolectric:robolectric:4.14.1")
    testImplementation("androidx.compose.ui:ui-test-junit4")
    testImplementation("io.github.takahirom.roborazzi:roborazzi:1.40.0")
    testImplementation("io.github.takahirom.roborazzi:roborazzi-compose:1.40.0")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}

/** Monotonic per commit, which is all Play needs. */
fun gitCommitCount(): Int = runCatching {
    ProcessBuilder("git", "rev-list", "--count", "HEAD").directory(rootDir).start().inputStream.bufferedReader().readText().trim().toInt()
}.getOrDefault(1)

fun gitShortHash(): String = runCatching {
    ProcessBuilder("git", "rev-parse", "--short", "HEAD").directory(rootDir).start().inputStream.bufferedReader().readText().trim()
}.getOrDefault("unknown")
