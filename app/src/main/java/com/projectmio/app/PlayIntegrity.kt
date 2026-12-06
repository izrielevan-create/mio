package com.projectmio.app

/**
 * Play Integrity seam (v0.9.3). The app may attach a device token to every proxy call; the proxy verifies it
 * only when PLAY_INTEGRITY=1 (off by default, no Google Cloud setup required to run or test).
 * This file does not depend on the Play Integrity library so debug builds stay offline-friendly.
 * Before launch: add `com.google.android.play:integrity` and replace [requestFromPlay] with IntegrityManager.
 * Never log the token.
 */
object PlayIntegrity {
    const val HEADER = "X-Mio-Integrity"

    @Volatile var token: String = ""
        set(value) { field = value.trim() }

    /** Overridable in tests. Production default tries the Play library and returns null when it is not present. */
    @Volatile var provider: (nonce: String) -> String? = { requestFromPlay(it) }

    fun libraryPresent(): Boolean = try {
        Class.forName("com.google.android.play.core.integrity.IntegrityManagerFactory")
        true
    } catch (_: Throwable) { false }

    fun refresh(nonce: String) { token = try { provider(nonce)?.trim().orEmpty() } catch (_: Throwable) { "" } }

    /**
     * Hook for the official Play Integrity API. Returns null until the library is on the classpath and Play services
     * can issue a token. Failures are silent (the proxy, when Integrity is on, will reject the request).
     */
    fun requestFromPlay(nonce: String): String? {
        if (nonce.isBlank() || !libraryPresent()) return null
        return null // wired to IntegrityManager when the dependency is added
    }
}
