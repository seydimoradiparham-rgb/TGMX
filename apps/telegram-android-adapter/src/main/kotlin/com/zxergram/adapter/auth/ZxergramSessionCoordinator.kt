package com.zxergram.adapter.auth

/**
 * Coordinates the ZXERGRAM account session without touching Telegram UserConfig,
 * TLRPC authorization objects, MTProto, or Telegram's account lifecycle.
 */
class ZxergramSessionCoordinator(
    private val auth: ZxergramAuthGateway,
    private val sessions: SessionStore,
    private val nowEpochMs: () -> Long = System::currentTimeMillis,
    private val refreshLeewayMs: Long = 60_000L
) {
    init {
        require(refreshLeewayMs >= 0)
    }

    fun signIn(phoneE164: String, activationCode: String, displayName: String = ""): AuthSession =
        auth.verifyCode(phoneE164, activationCode, displayName)

    fun currentAccount(): ZxergramAccount? = sessions.load()?.account

    @Synchronized
    fun validAccessToken(): String? {
        val current = sessions.load() ?: return null
        val expiresAt = current.issuedAtEpochMs +
            current.accessTokenExpiresInSeconds.coerceAtLeast(1L) * 1_000L
        if (expiresAt <= nowEpochMs() + refreshLeewayMs) {
            return auth.refresh().accessToken
        }
        return current.accessToken
    }

    fun logout() = auth.logout()
}
