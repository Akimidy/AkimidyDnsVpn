package com.akimidy.dnsvpn.account

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class AccountStore(context: Context) {
    private val prefs = context.getSharedPreferences("vpn_accounts", Context.MODE_PRIVATE)

    fun save(account: VpnAccount) {
        val saved = prefs.edit()
            .putString(KEY_ACTIVE_ACCOUNT, account.toJson().toString())
            .remove(KEY_LOCKED_ACCOUNT)
            .remove(KEY_LOCKED)
            .remove(KEY_EXPIRES_AT)
            .commit()
        check(saved) { "Could not save VPN account." }
    }

    fun saveLocked(account: VpnAccount, expiresAtMillis: Long) {
        require(expiresAtMillis == NO_EXPIRY || expiresAtMillis > System.currentTimeMillis()) {
            "The locked configuration has already expired."
        }
        val encryptedAccount = encryptAtRest(account.toJson().toString())
        val saved = prefs.edit()
            .putString(KEY_LOCKED_ACCOUNT, encryptedAccount)
            .putBoolean(KEY_LOCKED, true)
            .putLong(KEY_EXPIRES_AT, expiresAtMillis)
            .remove(KEY_ACTIVE_ACCOUNT)
            .commit()
        check(saved) { "Could not save locked VPN configuration." }
    }

    fun load(): VpnAccount? {
        val raw = if (isLocked()) {
            prefs.getString(KEY_LOCKED_ACCOUNT, null)?.let(::decryptAtRest)
        } else {
            prefs.getString(KEY_ACTIVE_ACCOUNT, null)
        }
        return raw?.let(VpnAccount::fromJson)
    }

    fun isLocked(): Boolean = prefs.getBoolean(KEY_LOCKED, false)

    fun expiresAtMillis(): Long = prefs.getLong(KEY_EXPIRES_AT, NO_EXPIRY)

    fun isExpired(nowMillis: Long = System.currentTimeMillis()): Boolean {
        val expiry = expiresAtMillis()
        return expiry != NO_EXPIRY && nowMillis >= expiry
    }

    private fun encryptAtRest(plainText: String): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val encrypted = cipher.doFinal(plainText.toByteArray(Charsets.UTF_8))
        return listOf(
            Base64.encodeToString(cipher.iv, Base64.NO_WRAP),
            Base64.encodeToString(encrypted, Base64.NO_WRAP)
        ).joinToString(":")
    }

    private fun decryptAtRest(value: String): String {
        val parts = value.split(':', limit = 2)
        require(parts.size == 2) { "Locked configuration storage is damaged." }
        val iv = Base64.decode(parts[0], Base64.NO_WRAP)
        val encrypted = Base64.decode(parts[1], Base64.NO_WRAP)
        require(iv.size == GCM_IV_BYTES) { "Locked configuration storage is damaged." }
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(GCM_TAG_BITS, iv))
        return cipher.doFinal(encrypted).toString(Charsets.UTF_8)
    }

    private fun getOrCreateKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEY_STORE).apply { load(null) }
        (keyStore.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEY_STORE)
        generator.init(
            KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(KEY_BITS)
                .build()
        )
        return generator.generateKey()
    }

    companion object {
        const val NO_EXPIRY = 0L
        private const val KEY_ACTIVE_ACCOUNT = "active_account"
        private const val KEY_LOCKED_ACCOUNT = "locked_account_encrypted"
        private const val KEY_LOCKED = "locked"
        private const val KEY_EXPIRES_AT = "expires_at"
        private const val KEY_ALIAS = "akimidy_locked_config"
        private const val ANDROID_KEY_STORE = "AndroidKeyStore"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val KEY_BITS = 256
        private const val GCM_IV_BYTES = 12
        private const val GCM_TAG_BITS = 128
    }
}
