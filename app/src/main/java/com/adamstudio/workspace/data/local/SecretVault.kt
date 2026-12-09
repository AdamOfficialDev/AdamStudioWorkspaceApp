package com.adamstudio.workspace.data.local

import android.content.Context
import android.util.Base64
import com.google.crypto.tink.Aead
import com.google.crypto.tink.KeyTemplates
import com.google.crypto.tink.RegistryConfiguration
import com.google.crypto.tink.aead.AeadConfig
import com.google.crypto.tink.integration.android.AndroidKeysetManager
import java.nio.charset.StandardCharsets

class SecretVault(context: Context) {
    private val appContext = context.applicationContext
    private val associatedData = "adamstudio:secrets:v1".toByteArray(StandardCharsets.UTF_8)

    private val aead: Aead? by lazy {
        runCatching {
            AeadConfig.register()
            val handle = AndroidKeysetManager.Builder()
                .withSharedPref(appContext, KEYSET_NAME, PREF_FILE_NAME)
                .withKeyTemplate(KeyTemplates.get("AES256_GCM"))
                .withMasterKeyUri(MASTER_KEY_URI)
                .build()
                .keysetHandle
            handle.getPrimitive(RegistryConfiguration.get(), Aead::class.java)
        }.getOrNull()
    }

    val isEncryptionReady: Boolean
        get() = aead != null

    fun encrypt(plaintext: String): String {
        if (plaintext.isBlank()) return ""
        if (plaintext.startsWith(CIPHER_PREFIX)) return plaintext
        val crypto = aead ?: return plaintext
        return runCatching {
            val cipherBytes = crypto.encrypt(
                plaintext.toByteArray(StandardCharsets.UTF_8),
                associatedData,
            )
            CIPHER_PREFIX + Base64.encodeToString(cipherBytes, Base64.NO_WRAP)
        }.getOrDefault(plaintext)
    }

    fun decrypt(stored: String): String {
        if (stored.isBlank()) return ""
        if (!stored.startsWith(CIPHER_PREFIX)) return stored
        val crypto = aead ?: return ""
        return runCatching {
            val rawCipher = Base64.decode(stored.removePrefix(CIPHER_PREFIX), Base64.NO_WRAP)
            val plainBytes = crypto.decrypt(rawCipher, associatedData)
            String(plainBytes, StandardCharsets.UTF_8)
        }.getOrDefault("")
    }

    companion object {
        private const val KEYSET_NAME = "adam_studio_tink_keyset_v1"
        private const val PREF_FILE_NAME = "adam_studio_tink_prefs"
        private const val MASTER_KEY_URI = "android-keystore://adam_studio_master_key_v1"
        const val CIPHER_PREFIX = "tink:v1:"
    }
}
