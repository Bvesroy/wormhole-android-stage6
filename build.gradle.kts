// Stage 6 root build — CONTRACTS §10 pinned toolchain.
// ASSUMPTION: plugins are declared `apply false` here and applied in app/build.gradle.kts.
// The Gradle distribution itself is pinned by gradle/wrapper/gradle-wrapper.properties,
// which is NOT owned by team A1 (see task ownership in AUDIT/STAGE6_EXECUTION_LEDGER.md §3);
// GRADLE_VERSION below records the contract value for the integration lead.
plugins {
    id("com.android.application") version "8.7.3" apply false   // CONTRACTS §10: AGP 8.7.x
    id("com.android.library") version "8.7.3" apply false        // Stage 7 :ui module
    id("org.jetbrains.kotlin.android") version "2.0.21" apply false // CONTRACTS §10: Kotlin 2.0.21
    id("org.jetbrains.kotlin.plugin.compose") version "2.0.21" apply false
    id("androidx.room") version "2.6.1" apply false             // CONTRACTS §10: Room
}

// Documented contract pin; wrapper file must match (owned by integration lead).
val GRADLE_VERSION = "9.9.2"

tasks.register("printContractVersions") {
    group = "verification"
    description = "Prints the CONTRACTS §10 pinned toolchain versions."
    doLast {
        println("CONTRACTS §10 toolchain: Gradle=$GRADLE_VERSION, AGP=8.7.3, Kotlin=2.0.21")
    }
}
