package com.akimidy.dnsvpn.account

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.security.KeyStore
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

data class SavedProfile(
    val id: String,
    val name: String,
    val locked: Boolean,
    val expiresAtMillis: Long
)

class AccountStore(context: Context) {
    private val prefs = context.getSharedPreferences("vpn_accounts", Context.MODE_PRIVATE)

    fun profiles(): List<SavedProfile> {
        migrateLegacyAccount()
        val saved = readProfiles()
        return (0 until saved.length()).map { index ->
            val profile = saved.getJSONObject(index)
            val id = profile.getString("id")
            SavedProfile(
                id = id,
                name = profile.optString("name", "VPN profile"),
                locked = profile.optBoolean("locked"),
                expiresAtMillis = profile.optLong("expiresAt", NO_EXPIRY)
            )
        }
    }

    fun select(id: String?) {
        migrateLegacyAccount()
        val edit = prefs.edit()
        if (id == null) {
            edit.remove(KEY_SELECTED_ID)
        } else {
            require(findProfile(id) != null) { "VPN profile not found." }
            edit.putString(KEY_SELECTED_ID, id)
        }
        check(edit.commit()) { "Could not select VPN profile." }
    }

    fun selectedProfile(): SavedProfile? {
        migrateLegacyAccount()
        val id = prefs.getString(KEY_SELECTED_ID, null) ?: return null
        val profile = findProfile(id) ?: error("The selected VPN profile is missing.")
        return SavedProfile(
            id,
            profile.optString("name", "VPN profile"),
            profile.optBoolean("locked"),
            profile.optLong("expiresAt", NO_EXPIRY)
        )
    }

    fun save(account: VpnAccount) {
        migrateLegacyAccount()
        val selected = selectedProfile()
        val id = selected?.id?.takeUnless { selected.locked } ?: UUID.randomUUID().toString()
        val entry = JSONObject()
            .put("id", id)
            .put("name", account.name)
            .put("locked", false)
            .put("expiresAt", NO_EXPIRY)
            .put("account", account.toJson().toString())
        putProfile(entry, id)
    }

    fun add(account: VpnAccount) {
        migrateLegacyAccount()
        val id = UUID.randomUUID().toString()
        putProfile(
            JSONObject()
                .put("id", id)
                .put("name", account.name)
                .put("locked", false)
                .put("expiresAt", NO_EXPIRY)
                .put("account", account.toJson().toString()),
            id
        )
    }

    fun saveLocked(account: VpnAccount, expiresAtMillis: Long) {
        migrateLegacyAccount()
        require(expiresAtMillis == NO_EXPIRY || expiresAtMillis > System.currentTimeMillis()) {
            "The locked configuration has already expired."
        }
        val id = UUID.randomUUID().toString()
        val entry = JSONObject()
            .put("id", id)
            .put("name", account.name)
            .put("locked", true)
            .put("expiresAt", expiresAtMillis)
            .put("account", encryptAtRest(account.toJson().toString()))
        putProfile(entry, id)
    }

    fun load(): VpnAccount? {
        migrateLegacyAccount()
        val profile = selectedProfile() ?: return null
        val raw = findProfile(profile.id)?.optString("account")?.takeIf(String::isNotBlank) ?: return null
        return (if (profile.locked) decryptAtRest(raw) else raw).let(VpnAccount::fromJson)
    }

    fun isLocked(): Boolean = selectedProfile()?.locked == true

    fun expiresAtMillis(): Long = selectedProfile()?.expiresAtMillis ?: NO_EXPIRY

    fun isExpired(nowMillis: Long = System.currentTimeMillis()): Boolean {
        val expiry = expiresAtMillis()
        return expiry != NO_EXPIRY && nowMillis >= expiry
    }

    fun delete(id: String) {
        migrateLegacyAccount()
        val updated = JSONArray()
        val saved = readProfiles()
        for (index in 0 until saved.length()) {
            val entry = saved.getJSONObject(index)
            if (entry.optString("id") != id) updated.put(entry)
        }
        val edit = prefs.edit().putString(KEY_PROFILES, updated.toString())
        if (prefs.getString(KEY_SELECTED_ID, null) == id) edit.remove(KEY_SELECTED_ID)
        check(edit.commit()) { "Could not remove VPN profile." }
    }

    private fun putProfile(profile: JSONObject, id: String) {
        val updated = JSONArray()
        val saved = readProfiles()
        for (index in 0 until saved.length()) {
            val existing = saved.getJSONObject(index)
            if (existing.optString("id") != id) updated.put(existing)
        }
        updated.put(profile)
        check(
            prefs.edit()
                .putString(KEY_PROFILES, updated.toString())
                .putString(KEY_SELECTED_ID, id)
                .commit()
        ) { "Could not save VPN profile." }
    }

    private fun migrateLegacyAccount() {
        if (prefs.contains(KEY_PROFILES)) return
        val active = prefs.getString(KEY_ACTIVE_ACCOUNT, null)
        val locked = prefs.getBoolean(KEY_LEGACY_LOCKED, false)
        val legacyValue = if (locked) prefs.getString(KEY_LEGACY_LOCKED_ACCOUNT, null) else active
        val profiles = JSONArray()
        if (!legacyValue.isNullOrBlank()) {
            val accountJson = if (locked) decryptAtRest(legacyValue) else legacyValue
            val account = VpnAccount.fromJson(accountJson)
            profiles.put(
                JSONObject()
                    .put("id", LEGACY_PROFILE_ID)
                    .put("name", account.name)
                    .put("locked", locked)
                    .put("expiresAt", if (locked) prefs.getLong(KEY_LEGACY_EXPIRES_AT, NO_EXPIRY) else NO_EXPIRY)
                    .put("account", if (locked) legacyValue else accountJson)
            )
        }
        val edit = prefs.edit().putString(KEY_PROFILES, profiles.toString())
        if (profiles.length() > 0) edit.putString(KEY_SELECTED_ID, LEGACY_PROFILE_ID)
        edit.remove(KEY_ACTIVE_ACCOUNT)
            .remove(KEY_LEGACY_LOCKED_ACCOUNT)
            .remove(KEY_LEGACY_LOCKED)
            .remove(KEY_LEGACY_EXPIRES_AT)
        check(edit.commit()) { "Could not migrate saved VPN profile." }
    }

    private fun readProfiles(): JSONArray {
        val raw = prefs.getString(KEY_PROFILES, null) ?: return JSONArray()
        return try {
            JSONArray(raw)
        } catch (e: JSONException) {
            throw IllegalStateException("Saved VPN profiles are damaged.", e)
        }
    }

    private fun findProfile(id: String): JSONObject? {
        val saved = readProfiles()
        for (index in 0 until saved.length()) {
            val profile = saved.getJSONObject(index)
            if (profile.optString("id") == id) return profile
        }
        return null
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
        private const val KEY_PROFILES = "profiles"
        private const val KEY_SELECTED_ID = "selected_profile_id"
        private const val KEY_ACTIVE_ACCOUNT = "active_account"
        private const val KEY_LEGACY_LOCKED_ACCOUNT = "locked_account_encrypted"
        private const val KEY_LEGACY_LOCKED = "locked"
        private const val KEY_LEGACY_EXPIRES_AT = "expires_at"
        private const val LEGACY_PROFILE_ID = "legacy-profile"
        private const val KEY_ALIAS = "akimidy_locked_config"
        private const val ANDROID_KEY_STORE = "AndroidKeyStore"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val KEY_BITS = 256
        private const val GCM_IV_BYTES = 12
        private const val GCM_TAG_BITS = 128
    }
}
