package com.wormhole.android.application

import android.app.Application
import com.wormhole.android.application.dependency.AppContainer
import com.wormhole.android.application.dependency.ApplicationContainer

/**
 * Minimal Stage 6 [Application].
 *
 * CONTRACTS §1/§2: no heavy initialization in [onCreate]. The [AppContainer] is
 * created lazily by consumers; concrete platform adapters (teams B–I) are wired
 * in later by the integration lead. Until wired, the container exposes fail-fast
 * stubs (see [AppContainer] / EngineUnavailableException), never simulated success.
 *
 * ASSUMPTION (CONTRACTS §10 does not fix applicationId/namespace): package
 * `com.wormhole.android`, manifest `android:name=".application.MainApplication"`.
 */
class MainApplication : Application() {

    /** Process-wide service locator. Replaceable in tests (CONTRACTS §2 fakeable). */
    val container: AppContainer = ApplicationContainer()
}
