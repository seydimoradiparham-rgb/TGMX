package com.zxergram.adapter.auth

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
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

        val access = encrypt(session.accessToken)
        val refresh = encrypt(session.refreshToken)
        val committed = preferences.edit()
            .putString("access_iv", encode(access.first))
            .putString("access_data", encode(access.second))
            .putString("refresh_iv", encode(refresh.first))
            .putString("refresh_data", encode(refresh.second))
            .putLong("access_expires_in", session.accessTokenExpiresInSeconds)
            .commit()
        check(committed) { "Could not persist encrypted ZXERGRAM session" }
    }

    override fun load(): AuthSession? {
        val accessIv = preferences.getString("access_iv", null)
        val accessData = preferences.getString("access_data", null)
        val refreshIv = preferences.getString("refresh_iv", null)
        val refreshData = preferences.getString("refresh_data", null)
        if (accessIv == null || accessData == null || refreshIv == null || refreshData == null) {
            if (preferences.all.isNotEmpty()) clear()
            return null
        }

        return runCatching {
            AuthSession(
                accessToken = decrypt(decode(accessIv), decode(accessData)),
                refreshToken = decrypt(decode(refreshIv), decode(refreshData)),
                accessTokenExpiresInSeconds = preferences.getLong("access_expires_in", 900L)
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
