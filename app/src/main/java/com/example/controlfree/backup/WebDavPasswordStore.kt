package com.example.controlfree.backup

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.GeneralSecurityException
import java.security.KeyStore
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal sealed interface WebDavPasswordReadResult {
    data class Available(val webDavPassword: String) : WebDavPasswordReadResult
    data object Missing : WebDavPasswordReadResult
    data object StorageUnavailable : WebDavPasswordReadResult
}

internal enum class WebDavPasswordWriteResult {
    SAVED,
    INVALID_PASSWORD,
    STORAGE_UNAVAILABLE
}

/**
 * WebDAV 密码同样走应用专属 AndroidKeyStore 加密，SharedPreferences 只保存 IV 与密文。
 * 与 AI Key 一致：任何异常都失败关闭，绝不回退为明文。
 */
internal class WebDavPasswordStore internal constructor(
    context: Context,
    private val keyAlias: String = DEFAULT_KEY_ALIAS,
    preferencesName: String = PREFERENCES_NAME
) {
    private val preferences: SharedPreferences =
        context.applicationContext.getSharedPreferences(preferencesName, Context.MODE_PRIVATE)

    @Synchronized
    fun save(candidate: String): WebDavPasswordWriteResult {
        val webDavPassword = WebDavBackupRules.normalizePassword(candidate)
            ?: return WebDavPasswordWriteResult.INVALID_PASSWORD
        val plaintext = webDavPassword.toByteArray(Charsets.UTF_8)
        return try {
            val cipher = Cipher.getInstance(CIPHER_TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, getOrCreateSecretKey())
            cipher.updateAAD(ASSOCIATED_DATA)
            val ciphertext = cipher.doFinal(plaintext)
            val iv = cipher.iv
            if (iv.size !in MIN_GCM_IV_BYTES..MAX_GCM_IV_BYTES || ciphertext.isEmpty()) {
                WebDavPasswordWriteResult.STORAGE_UNAVAILABLE
            } else {
                val committed = preferences.edit()
                    .putInt(KEY_SCHEMA_VERSION, STORAGE_SCHEMA_VERSION)
                    .putString(KEY_IV, Base64.encodeToString(iv, Base64.NO_WRAP))
                    .putString(KEY_CIPHERTEXT, Base64.encodeToString(ciphertext, Base64.NO_WRAP))
                    .commit()
                if (committed) WebDavPasswordWriteResult.SAVED
                else WebDavPasswordWriteResult.STORAGE_UNAVAILABLE
            }
        } catch (_: GeneralSecurityException) {
            WebDavPasswordWriteResult.STORAGE_UNAVAILABLE
        } catch (_: Exception) {
            WebDavPasswordWriteResult.STORAGE_UNAVAILABLE
        } finally {
            plaintext.fill(0)
        }
    }

    @Synchronized
    fun read(): WebDavPasswordReadResult {
        val metadata = try {
            if (!preferences.contains(KEY_SCHEMA_VERSION) &&
                !preferences.contains(KEY_IV) &&
                !preferences.contains(KEY_CIPHERTEXT)
            ) {
                return WebDavPasswordReadResult.Missing
            }
            StoredMetadata(
                version = preferences.getInt(KEY_SCHEMA_VERSION, -1),
                encodedIv = preferences.getString(KEY_IV, null),
                encodedCiphertext = preferences.getString(KEY_CIPHERTEXT, null)
            )
        } catch (_: RuntimeException) {
            return WebDavPasswordReadResult.StorageUnavailable
        }
        val encodedIv = metadata.encodedIv
        val encodedCiphertext = metadata.encodedCiphertext
        if (metadata.version != STORAGE_SCHEMA_VERSION ||
            encodedIv.isNullOrBlank() ||
            encodedCiphertext.isNullOrBlank()
        ) {
            clearCorruptedValues()
            return WebDavPasswordReadResult.StorageUnavailable
        }
        return try {
            val iv = Base64.decode(encodedIv, Base64.NO_WRAP)
            val ciphertext = Base64.decode(encodedCiphertext, Base64.NO_WRAP)
            if (iv.size !in MIN_GCM_IV_BYTES..MAX_GCM_IV_BYTES ||
                ciphertext.isEmpty() ||
                ciphertext.size > MAX_CIPHERTEXT_BYTES
            ) {
                clearCorruptedValues()
                return WebDavPasswordReadResult.StorageUnavailable
            }
            val cipher = Cipher.getInstance(CIPHER_TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, loadSecretKey(), GCMParameterSpec(GCM_TAG_BITS, iv))
            cipher.updateAAD(ASSOCIATED_DATA)
            val plaintext = cipher.doFinal(ciphertext)
            try {
                val webDavPassword = plaintext.toString(Charsets.UTF_8)
                if (WebDavBackupRules.normalizePassword(webDavPassword) == webDavPassword) {
                    WebDavPasswordReadResult.Available(webDavPassword)
                } else {
                    clearCorruptedValues()
                    WebDavPasswordReadResult.StorageUnavailable
                }
            } finally {
                plaintext.fill(0)
            }
        } catch (_: AEADBadTagException) {
            clearCorruptedValues()
            WebDavPasswordReadResult.StorageUnavailable
        } catch (_: GeneralSecurityException) {
            WebDavPasswordReadResult.StorageUnavailable
        } catch (_: IllegalArgumentException) {
            clearCorruptedValues()
            WebDavPasswordReadResult.StorageUnavailable
        } catch (_: Exception) {
            WebDavPasswordReadResult.StorageUnavailable
        }
    }

    @Synchronized
    fun hasSavedPassword(): Boolean = try {
        preferences.contains(KEY_IV) && preferences.contains(KEY_CIPHERTEXT)
    } catch (_: RuntimeException) {
        false
    }

    @Synchronized
    fun clear(): Boolean = try {
        preferences.edit()
            .remove(KEY_SCHEMA_VERSION)
            .remove(KEY_IV)
            .remove(KEY_CIPHERTEXT)
            .commit()
    } catch (_: RuntimeException) {
        false
    }

    private fun getOrCreateSecretKey(): SecretKey {
        val keyStore = loadKeyStore()
        (keyStore.getKey(keyAlias, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(
            KeyProperties.KEY_ALGORITHM_AES,
            ANDROID_KEYSTORE_PROVIDER
        )
        generator.init(
            KeyGenParameterSpec.Builder(
                keyAlias,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true)
                .setKeySize(AES_KEY_BITS)
                .build()
        )
        return generator.generateKey()
    }

    private fun loadSecretKey(): SecretKey =
        (loadKeyStore().getKey(keyAlias, null) as? SecretKey)
            ?: throw GeneralSecurityException("webdav backup credential key is unavailable")

    private fun loadKeyStore(): KeyStore =
        KeyStore.getInstance(ANDROID_KEYSTORE_PROVIDER).apply { load(null) }

    private fun clearCorruptedValues() {
        try {
            preferences.edit()
                .remove(KEY_SCHEMA_VERSION)
                .remove(KEY_IV)
                .remove(KEY_CIPHERTEXT)
                .commit()
        } catch (_: RuntimeException) {
            // 存储不可用时保持失败关闭。
        }
    }

    private data class StoredMetadata(
        val version: Int,
        val encodedIv: String?,
        val encodedCiphertext: String?
    )

    companion object {
        internal const val PREFERENCES_NAME = "control_free_webdav_backup_secrets"
        internal const val DEFAULT_KEY_ALIAS = "control_free_webdav_backup_credential_v1"

        private const val ANDROID_KEYSTORE_PROVIDER = "AndroidKeyStore"
        private const val CIPHER_TRANSFORMATION = "AES/GCM/NoPadding"
        private const val STORAGE_SCHEMA_VERSION = 1
        private const val KEY_SCHEMA_VERSION = "schema_version"
        private const val KEY_IV = "backup_secret_iv"
        private const val KEY_CIPHERTEXT = "backup_secret_ciphertext"
        private const val AES_KEY_BITS = 256
        private const val GCM_TAG_BITS = 128
        private const val MIN_GCM_IV_BYTES = 12
        private const val MAX_GCM_IV_BYTES = 16
        private const val MAX_CIPHERTEXT_BYTES = 2_048
        private val ASSOCIATED_DATA =
            "com.example.controlfree|webdav-backup|v1".toByteArray(Charsets.UTF_8)

        @Volatile
        private var instance: WebDavPasswordStore? = null

        fun getInstance(context: Context): WebDavPasswordStore =
            instance ?: synchronized(this) {
                instance ?: WebDavPasswordStore(context.applicationContext).also { instance = it }
            }
    }
}
