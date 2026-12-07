package com.motonav.app.security

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal class SecureSecretStore(
    context: Context,
    preferenceFile: String,
    private val entry: String,
    alias: String,
    private val loadKey: (Boolean) -> SecretKey = { create -> keyForAlias(alias, create) },
) {
    private val preferences = context.getSharedPreferences(preferenceFile, Context.MODE_PRIVATE)

    fun read(): String? = runCatching {
        val value = preferences.getString(entry, null) ?: return null
        val bytes = Base64.decode(value, Base64.NO_WRAP)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, loadKey(false), GCMParameterSpec(128, bytes, 0, IV_LENGTH))
        cipher.updateAAD(entry.encodeToByteArray())
        cipher.doFinal(bytes, IV_LENGTH, bytes.size - IV_LENGTH).decodeToString()
    }.getOrNull()

    fun save(value: String): Boolean = runCatching {
        require(value.isNotBlank())
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, loadKey(true))
        cipher.updateAAD(entry.encodeToByteArray())
        check(cipher.iv.size == IV_LENGTH)
        val encrypted = cipher.iv + cipher.doFinal(value.encodeToByteArray())
        preferences.edit().putString(entry, Base64.encodeToString(encrypted, Base64.NO_WRAP)).commit()
    }.getOrDefault(false)

    fun clear(): Boolean = preferences.edit().remove(entry).commit()

    private companion object {
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val IV_LENGTH = 12

        @Synchronized
        fun keyForAlias(alias: String, create: Boolean): SecretKey {
            val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            val existing = keyStore.getKey(alias, null) as? SecretKey
            if (existing != null) return existing
            check(create) { "No encryption key for the stored entry" }
            val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
            generator.init(
                KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .build(),
            )
            return generator.generateKey()
        }
    }
}
