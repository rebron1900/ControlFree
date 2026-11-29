package com.example.controlfree.sync

import android.content.Context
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

internal sealed interface CloudSyncTokenReadResult {
    data class Available(val token: String) : CloudSyncTokenReadResult
    data object Missing : CloudSyncTokenReadResult
    data object StorageUnavailable : CloudSyncTokenReadResult
}

internal enum class CloudSyncTokenWriteResult {
    SAVED,
    INVALID_TOKEN,
    STORAGE_UNAVAILABLE
}

/**
 * 用应用专属 AndroidKeyStore 密钥加密接收端 token，SharedPreferences 只保存 IV 与密文。
 * 与 DeepSeek Key 一样：任何异常都失败关闭，绝不回退为明文。
 */
internal class CloudSyncTokenStore internal constructor(
    context: Context,
    private val keyAlias: String = DEFAULT_KEY_ALIAS,
    preferencesName: String = PREFERENCES_NAME
) {
    private val preferences =
        context.applicationContext.getSharedPreferences(preferencesName, Context.MODE_PRIVATE)

    @Synchronized
    fun save(candidate: String): CloudSyncTokenWriteResult {
        val token = CloudSyncConfigRules.normalizeToken(candidate)
            ?: return CloudSyncTokenWriteResult.INVALID_TOKEN
        val plaintext = token.toByteArray(Charsets.UTF_8)
        return try {
            val cipher = Cipher.getInstance(CIPHER_TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, getOrCreateSecretKey())
            cipher.updateAAD(ASSOCIATED_DATA)
            val ciphertext = cipher.doFinal(plaintext)
            val iv = cipher.iv
            if (iv.size !in MIN_GCM_IV_BYTES..MAX_GCM_IV_BYTES || ciphertext.isEmpty()) {
                CloudSyncTokenWriteResult.STORAGE_UNAVAILABLE
            } else {
                val committed = preferences.edit()
                    .putInt(KEY_SCHEMA_VERSION, STORAGE_SCHEMA_VERSION)
                    .putString(KEY_IV, Base64.encodeToString(iv, Base64.NO_WRAP))
                    .putString(KEY_CIPHERTEXT, Base64.encodeToString(ciphertext, Base64.NO_WRAP))
                    .commit()
                if (committed) CloudSyncTokenWriteResult.SAVED
                else CloudSyncTokenWriteResult.STORAGE_UNAVAILABLE
            }
        } catch (_: GeneralSecurityException) {
            CloudSyncTokenWriteResult.STORAGE_UNAVAILABLE
        } catch (_: Exception) {
            CloudSyncTokenWriteResult.STORAGE_UNAVAILABLE
        } finally {
            plaintext.fill(0)
        }
    }

    @Synchronized
    fun read(): CloudSyncTokenReadResult {
        val metadata = try {
            if (!preferences.contains(KEY_SCHEMA_VERSION) &&
                !preferences.contains(KEY_IV) &&
                !preferences.contains(KEY_CIPHERTEXT)
            ) {
                return CloudSyncTokenReadResult.Missing
            }
            StoredMetadata(
                version = preferences.getInt(KEY_SCHEMA_VERSION, -1),
                encodedIv = preferences.getString(KEY_IV, null),
                encodedCiphertext = preferences.getString(KEY_CIPHERTEXT, null)
            )
        } catch (_: RuntimeException) {
            return CloudSyncTokenReadResult.StorageUnavailable
        }
        val encodedIv = metadata.encodedIv
        val encodedCiphertext = metadata.encodedCiphertext
        if (metadata.version != STORAGE_SCHEMA_VERSION ||
            encodedIv.isNullOrBlank() ||
            encodedCiphertext.isNullOrBlank()
        ) {
            clearCorruptedValues()
            return CloudSyncTokenReadResult.StorageUnavailable
        }
        return try {
            val iv = Base64.decode(encodedIv, Base64.NO_WRAP)
            val ciphertext = Base64.decode(encodedCiphertext, Base64.NO_WRAP)
            if (iv.size !in MIN_GCM_IV_BYTES..MAX_GCM_IV_BYTES ||
                ciphertext.isEmpty() ||
                ciphertext.size > MAX_CIPHERTEXT_BYTES
            ) {
                clearCorruptedValues()
                return CloudSyncTokenReadResult.StorageUnavailable
            }
            val cipher = Cipher.getInstance(CIPHER_TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, loadSecretKey(), GCMParameterSpec(GCM_TAG_BITS, iv))
            cipher.updateAAD(ASSOCIATED_DATA)
            val plaintext = cipher.doFinal(ciphertext)
            try {
                val token = plaintext.toString(Charsets.UTF_8)
                if (CloudSyncConfigRules.normalizeToken(token) == token) {
                    CloudSyncTokenReadResult.Available(token)
                } else {
                    clearCorruptedValues()
                    CloudSyncTokenReadResult.StorageUnavailable
                }
            } finally {
                plaintext.fill(0)
            }
        } catch (_: AEADBadTagException) {
            clearCorruptedValues()
            CloudSyncTokenReadResult.StorageUnavailable
        } catch (_: GeneralSecurityException) {
            CloudSyncTokenReadResult.StorageUnavailable
        } catch (_: IllegalArgumentException) {
            clearCorruptedValues()
            CloudSyncTokenReadResult.StorageUnavailable
        } catch (_: Exception) {
            CloudSyncTokenReadResult.StorageUnavailable
        }
    }

    @Synchronized
    fun hasSavedToken(): Boolean = try {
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
            ?: throw GeneralSecurityException("cloud sync token key is unavailable")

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
        internal const val PREFERENCES_NAME = "control_free_cloud_sync_secrets"
        internal const val DEFAULT_KEY_ALIAS = "control_free_cloud_sync_token_v1"

        private const val ANDROID_KEYSTORE_PROVIDER = "AndroidKeyStore"
        private const val CIPHER_TRANSFORMATION = "AES/GCM/NoPadding"
        private const val STORAGE_SCHEMA_VERSION = 1
        private const val KEY_SCHEMA_VERSION = "schema_version"
        private const val KEY_IV = "token_iv"
        private const val KEY_CIPHERTEXT = "token_ciphertext"
        private const val AES_KEY_BITS = 256
        private const val GCM_TAG_BITS = 128
        private const val MIN_GCM_IV_BYTES = 12
        private const val MAX_GCM_IV_BYTES = 16
        private const val MAX_CIPHERTEXT_BYTES = 2_048
        private val ASSOCIATED_DATA =
            "com.example.controlfree|cloud-sync-token|v1".toByteArray(Charsets.UTF_8)

        @Volatile
        private var instance: CloudSyncTokenStore? = null

        fun getInstance(context: Context): CloudSyncTokenStore =
            instance ?: synchronized(this) {
                instance ?: CloudSyncTokenStore(context.applicationContext).also { instance = it }
            }
    }
}