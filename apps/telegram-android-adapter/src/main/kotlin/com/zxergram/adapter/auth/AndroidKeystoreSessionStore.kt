package com.zxergram.adapter.auth

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONObject
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Persists ZXERGRAM access/refresh tokens encrypted with a non-exportable
 * Android Keystore AES-GCM key. No token material is written to logs.
 */
class AndroidKeystoreSessionStore(
    context: Context,
    private val preferencesName: String = "zxergram_native_session_v1",
    private val keyAlias: String = "zxergram_native_session_aes_v1"
) : SessionStore {
    private val preferences = context.applicationContext.getSharedPreferences(
        preferencesName,
        Context.MODE_PRIVATE
    )

    override fun save(session: AuthSession) {
        require(session.accessToken.isNotBlank())
        require(session.refreshToken.isNotBlank())
        require(session.accessTokenExpiresInSeconds > 0)
        require(session.account.id.isNotBlank() && session.account.phoneE164.isNotBlank())

        val account = JSONObject()
            .put("id", session.account.id)
            .put("phoneE164", session.account.phoneE164)
            .put("displayName", session.account.displayName)
            .put("role", session.account.role)
        val payload = JSONObject()
            .put("accessToken", session.accessToken)
            .put("refreshToken", session.refreshToken)
            .put("accessTokenExpiresInSeconds", session.accessTokenExpiresInSeconds)
            .put("issuedAtEpochMs", session.issuedAtEpochMs)
            .put("account", account)
        val encrypted = encrypt(payload.toString())
        val committed = preferences.edit()
            .clear()
            .putString("session_iv", encode(encrypted.first))
            .putString("session_data", encode(encrypted.second))
            .commit()
        check(committed) { "Could not persist encrypted ZXERGRAM session" }
    }

    override fun load(): AuthSession? {
        val iv = preferences.getString("session_iv", null)
        val data = preferences.getString("session_data", null)
        if (iv == null || data == null) {
            if (preferences.all.isNotEmpty()) clear()
            return null
        }
        return runCatching {
            val payload = JSONObject(decrypt(decode(iv), decode(data)))
            val accountJson = payload.getJSONObject("account")
            AuthSession(
                accessToken = payload.getString("accessToken"),
                refreshToken = payload.getString("refreshToken"),
                accessTokenExpiresInSeconds = payload.getLong("accessTokenExpiresInSeconds"),
                issuedAtEpochMs = payload.optLong("issuedAtEpochMs", System.currentTimeMillis()),
                account = ZxergramAccount(
                    id = accountJson.getString("id"),
                    phoneE164 = accountJson.getString("phoneE164"),
                    displayName = accountJson.getString("displayName"),
                    role = accountJson.getString("role")
                )
            )
        }.getOrElse {
            clear()
            null
        }
    }

    override fun clear() {
        preferences.edit().clear().commit()
        runCatching {
            KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.deleteEntry(keyAlias)
        }
    }

    private fun encrypt(value: String): Pair<ByteArray, ByteArray> {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        return cipher.iv to cipher.doFinal(value.toByteArray(Charsets.UTF_8))
    }

    private fun decrypt(iv: ByteArray, encrypted: ByteArray): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(128, iv))
        return String(cipher.doFinal(encrypted), Charsets.UTF_8)
    }

    private fun getOrCreateKey(): SecretKey {
        val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (keyStore.getKey(keyAlias, null) as? SecretKey)?.let { return it }

        val generator = KeyGenerator.getInstance(
            KeyProperties.KEY_ALGORITHM_AES,
            "AndroidKeyStore"
        )
        generator.init(
            KeyGenParameterSpec.Builder(
                keyAlias,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true)
                .build()
        )
        return generator.generateKey()
    }

    private fun encode(value: ByteArray): String =
        Base64.encodeToString(value, Base64.NO_WRAP)

    private fun decode(value: String): ByteArray =
        Base64.decode(value, Base64.NO_WRAP)
}
