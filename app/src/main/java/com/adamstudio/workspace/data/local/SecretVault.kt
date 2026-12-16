package com.adamstudio.workspace.data.local

import android.content.Context
import com.google.crypto.tink.Aead
import com.google.crypto.tink.KeyTemplates
import com.google.crypto.tink.RegistryConfiguration
import com.google.crypto.tink.aead.AeadConfig
import com.google.crypto.tink.integration.android.AndroidKeysetManager
import java.nio.charset.StandardCharsets
import java.util.Base64

class SecretVaultUnavailableException(
    message: String,
    cause: Throwable? = null,
) : IllegalStateException(message, cause)

class SecretVault internal constructor(
    private val aeadProvider: () -> Aead?,
) {
    constructor(context: Context) : this(
        aeadProvider = { buildAndroidAead(context.applicationContext) },
    )

    private val associatedData = "adamstudio:secrets:v1".toByteArray(StandardCharsets.UTF_8)

    @Volatile
    private var cachedAead: Aead? = null

    private fun getOrInitAead(): Aead? {
        cachedAead?.let { return it }
        return synchronized(this) {
            cachedAead ?: runCatching { aeadProvider() }.getOrNull()?.also { cachedAead = it }
        }
    }

    val isEncryptionReady: Boolean
        get() = getOrInitAead() != null

    fun encrypt(plaintext: String): String {
        if (plaintext.isBlank()) return ""
        if (plaintext.startsWith(CIPHER_PREFIX)) return plaintext
        val crypto = getOrInitAead()
            ?: throw SecretVaultUnavailableException(
                "Enkripsi Android Keystore tidak tersedia. API key dan token tidak disimpan sebagai teks biasa.",
            )
        return runCatching {
            val cipherBytes = crypto.encrypt(
                plaintext.toByteArray(StandardCharsets.UTF_8),
                associatedData,
            )
            CIPHER_PREFIX + Base64.getEncoder().encodeToString(cipherBytes)
        }.getOrElse { err ->
            throw SecretVaultUnavailableException(
                "Gagal mengenkripsi kredensial dengan Android Keystore.",
                err,
            )
        }
    }

    fun decrypt(stored: String): String {
        if (stored.isBlank()) return ""
        if (!stored.startsWith(CIPHER_PREFIX)) return stored
        val crypto = getOrInitAead() ?: return ""
        return runCatching {
            val rawCipher = Base64.getDecoder().decode(stored.removePrefix(CIPHER_PREFIX))
            val plainBytes = crypto.decrypt(rawCipher, associatedData)
            String(plainBytes, StandardCharsets.UTF_8)
        }.getOrDefault("")
    }

    companion object {
        private const val KEYSET_NAME = "adam_studio_tink_keyset_v1"
        private const val PREF_FILE_NAME = "adam_studio_tink_prefs"
        private const val MASTER_KEY_URI = "android-keystore://adam_studio_master_key_v1"
        const val CIPHER_PREFIX = "tink:v1:"

        private fun buildAndroidAead(appContext: Context): Aead? =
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
}
