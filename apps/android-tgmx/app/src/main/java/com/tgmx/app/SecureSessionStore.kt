package com.tgmx.app

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Encrypts the short-lived access token with a non-exportable Android Keystore AES key. */
class SecureSessionStore(context: Context) {
    private val prefs = context.getSharedPreferences("tgmx_secure_session", Context.MODE_PRIVATE)
    private val alias = "tgmx_session_aes_v1"

    fun save(token: String, refreshToken: String) {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val encrypted = cipher.doFinal(token.toByteArray(Charsets.UTF_8))
        val refreshCipher = Cipher.getInstance("AES/GCM/NoPadding")
        refreshCipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val encryptedRefresh = refreshCipher.doFinal(refreshToken.toByteArray(Charsets.UTF_8))
        prefs.edit()
            .putString("iv", Base64.encodeToString(cipher.iv, Base64.NO_WRAP))
            .putString("token", Base64.encodeToString(encrypted, Base64.NO_WRAP))
            .putString("refresh_iv", Base64.encodeToString(refreshCipher.iv, Base64.NO_WRAP))
            .putString("refresh", Base64.encodeToString(encryptedRefresh, Base64.NO_WRAP))
            .apply()
    }

    fun read(): String? {
        val ivText = prefs.getString("iv", null) ?: return null
        val tokenText = prefs.getString("token", null) ?: return null
        return runCatching {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(),
                GCMParameterSpec(128, Base64.decode(ivText, Base64.NO_WRAP)))
            String(cipher.doFinal(Base64.decode(tokenText, Base64.NO_WRAP)), Charsets.UTF_8)
        }.getOrElse { clear(); null }
    }

    fun readRefreshToken(): String? {
        val ivText = prefs.getString("refresh_iv", null) ?: return null
        val tokenText = prefs.getString("refresh", null) ?: return null
        return runCatching {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(128, Base64.decode(ivText, Base64.NO_WRAP)))
            String(cipher.doFinal(Base64.decode(tokenText, Base64.NO_WRAP)), Charsets.UTF_8)
        }.getOrElse { clear(); null }
    }

    fun clear() { prefs.edit().clear().apply() }

    private fun getOrCreateKey(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(alias, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(KeyGenParameterSpec.Builder(alias,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setRandomizedEncryptionRequired(true).build())
        return generator.generateKey()
    }
}
