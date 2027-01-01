package com.akimidy.dnsvpn.config

import android.util.Base64
import org.json.JSONObject
import java.security.SecureRandom
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

object ConfigFileCodec {
    private const val FORMAT = "akimidy-dnsvpn"
    private const val VERSION = 1
    private const val ITERATIONS = 310_000
    private const val KEY_BITS = 256
    private const val MIN_PASSWORD_LENGTH = 8
    private const val SALT_BYTES = 16
    private const val IV_BYTES = 12

    fun encrypt(plainText: String, password: CharArray): ByteArray {
        require(password.size >= MIN_PASSWORD_LENGTH) {
            "Use a file password with at least $MIN_PASSWORD_LENGTH characters."
        }
        val salt = ByteArray(SALT_BYTES).also(SecureRandom()::nextBytes)
        val iv = ByteArray(IV_BYTES).also(SecureRandom()::nextBytes)
        val cipherText = crypt(Cipher.ENCRYPT_MODE, plainText.toByteArray(Charsets.UTF_8), password, salt, iv)
        return JSONObject()
            .put("format", FORMAT)
            .put("version", VERSION)
            .put("kdf", "PBKDF2WithHmacSHA256")
            .put("iterations", ITERATIONS)
            .put("salt", encode(salt))
            .put("iv", encode(iv))
            .put("ciphertext", encode(cipherText))
            .toString()
            .toByteArray(Charsets.UTF_8)
    }

    fun isEncrypted(text: String): Boolean = runCatching {
        val json = JSONObject(text)
        json.optString("format") == FORMAT && json.optInt("version") == VERSION
    }.getOrDefault(false)

    @Throws(Exception::class)
    fun decrypt(text: String, password: CharArray): String {
        val json = JSONObject(text)
        require(json.optString("format") == FORMAT && json.optInt("version") == VERSION) {
            "Unsupported or invalid encrypted configuration file."
        }
        require(json.optString("kdf") == "PBKDF2WithHmacSHA256") {
            "Unsupported configuration file key derivation format."
        }
        val iterations = json.getInt("iterations")
        require(iterations in MIN_ITERATIONS..MAX_ITERATIONS) {
            "Invalid configuration file key derivation settings."
        }
        val salt = decode(json.getString("salt"), SALT_BYTES)
        val iv = decode(json.getString("iv"), IV_BYTES)
        val encrypted = decode(json.getString("ciphertext"), MAX_CIPHERTEXT_BYTES)
        val clear = crypt(Cipher.DECRYPT_MODE, encrypted, password, salt, iv)
        return clear.toString(Charsets.UTF_8)
    }

    private fun crypt(mode: Int, input: ByteArray, password: CharArray, salt: ByteArray, iv: ByteArray): ByteArray {
        val spec = PBEKeySpec(password, salt, ITERATIONS, KEY_BITS)
        val key = try {
            SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
        }
        return try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
            cipher.doFinal(input)
        } catch (e: AEADBadTagException) {
            throw IllegalArgumentException("Incorrect password or damaged configuration file.", e)
        } finally {
            key.fill(0)
        }
    }

    private fun encode(bytes: ByteArray): String = Base64.encodeToString(bytes, Base64.NO_WRAP)

    private fun decode(value: String, maximumBytes: Int): ByteArray {
        require(value.length <= ((maximumBytes + 2) / 3) * 4) {
            "Configuration file field is too large."
        }
        return Base64.decode(value, Base64.NO_WRAP).also {
            require(it.isNotEmpty() && it.size <= maximumBytes) {
                "Invalid configuration file field."
            }
        }
    }

    private const val MIN_ITERATIONS = 100_000
    private const val MAX_ITERATIONS = 1_000_000
    private const val MAX_CIPHERTEXT_BYTES = 1_048_592
}
