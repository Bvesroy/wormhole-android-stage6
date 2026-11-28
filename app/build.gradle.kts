// Stage 6 app module — CONTRACTS §10 build contract.
// ASSUMPTION (CONTRACTS §10 does not fix applicationId/namespace): "com.wormhole.android".
// Other teams MUST use this namespace for classes they create (MainApplication is at
// com.wormhole.android.application).
plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("androidx.room")
}

android {
    namespace = "com.wormhole.android"
    compileSdk = 35 // CONTRACTS §10 / §3: compileSdk 35
    buildToolsVersion = "35.0.0" // Stage 7: pinned to installed tools; no auto-download

    defaultConfig {
        applicationId = "com.wormhole.android"
        minSdk = 26    // CONTRACTS §10 / §3
        targetSdk = 35 // CONTRACTS §10 / §3
        versionCode = 1
        versionName = "0.1.0-stage6"

        // CONTRACTS §7: Room schema export directory (single entity TransferRecord).
        javaCompileOptions {
            annotationProcessorOptions {
                argument("room.schemaLocation", "$projectDir/schemas")
            }
        }
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildTypes {
        getByName("release") {
            isMinifyEnabled = false // Release hardening is out of scope for Stage 6 platform layer.
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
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
    }

    // Integration lead: the swarm teams authored disjoint top-level directories.
    // Include them in the app module so a single compile covers the whole platform layer.
    sourceSets {
        getByName("main") {
            kotlin.srcDirs("src/main/kotlin", "../core", "../platform", "../data", "../engine")
        }
    }

    composeOptions {
        // Kotlin 2.0.21 uses the Compose compiler plugin; kotlinCompilerExtensionVersion
        // is intentionally omitted (CONTRACTS §10: Kotlin 2.0.21 pinned toolchain compat).
    }

    // BouncyCastle (engine crypto) ships duplicate OSGi manifests across bcprov/bcutil.
    packaging {
        resources {
            excludes += "META-INF/versions/9/OSGI-INF/MANIFEST.MF"
            excludes += "META-INF/versions/9/OSGI-INF/*"
            excludes += "META-INF/INDEX.LIST"
            excludes += "META-INF/LICENSE.md"
            excludes += "META-INF/LICENSE-notice.md"
            excludes += "META-INF/NOTICE.md"
        }
    }

    // CONTRACTS §3: dataSync FGS; no special features that require extra permissions.
    // FOREGROUND_SERVICE / FOREGROUND_SERVICE_DATA_SYNC / POST_NOTIFICATIONS / INTERNET
    // are declared in AndroidManifest.xml (CONTRACTS §9).
}

room {
    schemaDirectory("$projectDir/schemas")
}

dependencies {
    // Stage 7: host the complete native UI module (real coordinator bindings).
    implementation(project(":ui"))

    // CONTRACTS §10: Compose BOM from Google Maven.
    val composeBom = platform("androidx.compose:compose-bom:2024.10.01")
    implementation(composeBom)
    androidTestImplementation(composeBom)

    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.6")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.6")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.6")
    implementation("androidx.lifecycle:lifecycle-process:2.8.6") // Team F lifecycle/background.
    implementation("androidx.activity:activity-compose:1.9.3")

    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    debugImplementation("androidx.compose.ui:ui-tooling")

    // CONTRACTS §10: Room (single history DB, CONTRACTS §7).
    implementation("androidx.room:room-runtime:2.6.1")
    implementation("androidx.room:room-ktx:2.6.1")
    annotationProcessor("androidx.room:room-compiler:2.6.1")
    // KSP is intentionally not added (Kotlin 2.0.21 KSP plugin version is owned by
    // integration lead); Room's annotationProcessor is used for the Stage 6 build.

    // CONTRACTS §10: coroutines.
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.8.1")

    // Stage 4/5 engine (verified Kotlin↔Python interop): mailbox WS + transit + transfer.
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("org.bouncycastle:bcprov-jdk18on:1.87")
    implementation("org.bouncycastle:bcutil-jdk18on:1.87")

    // androidx.core:core-ktx provides ServiceCompat.startForeground (CONTRACTS §3).
    // androidx.localbroadcastmanager is NOT added; events use Flow per CONTRACTS §1/§2.

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.8.1")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test.espresso:espresso-core:3.6.1")
}
