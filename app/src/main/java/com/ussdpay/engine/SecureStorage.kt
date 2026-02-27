package com.ussdpay.engine

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import timber.log.Timber

/**
 * Secure storage for sensitive data (UPI PIN, API secrets).
 * Uses AndroidX EncryptedSharedPreferences backed by Android Keystore.
 *
 * The UPI PIN is stored because our users are blind and cannot
 * enter a PIN for every transaction. The PIN is encrypted at rest
 * using AES-256-GCM with keys managed by Android Keystore (hardware-backed
 * on most devices).
 */
class SecureStorage(context: Context) {

    private val prefs: SharedPreferences

    init {
        val masterKey = MasterKey.Builder(context)
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
            .build()

        prefs = EncryptedSharedPreferences.create(
            context,
            "ussdpay_secure_prefs",
            masterKey,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
        )
        Timber.d("SecureStorage initialized with encrypted preferences")
    }

    // --- UPI PIN ---

    fun saveUpiPin(pin: String) {
        prefs.edit().putString(KEY_UPI_PIN, pin).apply()
        Timber.d("UPI PIN saved (encrypted)")
    }

    fun getUpiPin(): String? = prefs.getString(KEY_UPI_PIN, null)

    fun hasUpiPin(): Boolean = prefs.contains(KEY_UPI_PIN)

    fun clearUpiPin() {
        prefs.edit().remove(KEY_UPI_PIN).apply()
        Timber.d("UPI PIN cleared")
    }

    // --- API Auth Secret ---

    fun saveApiSecret(secret: String) {
        prefs.edit().putString(KEY_API_SECRET, secret).apply()
    }

    fun getApiSecret(): String? = prefs.getString(KEY_API_SECRET, null)

    fun getOrCreateApiSecret(): String {
        return getApiSecret() ?: run {
            val secret = generateSecret()
            saveApiSecret(secret)
            secret
        }
    }

    // --- Agent Tokens ---

    fun saveAgentToken(agentId: String, tokenHash: String) {
        prefs.edit().putString("${KEY_AGENT_PREFIX}$agentId", tokenHash).apply()
    }

    fun getAgentToken(agentId: String): String? =
        prefs.getString("${KEY_AGENT_PREFIX}$agentId", null)

    fun removeAgent(agentId: String) {
        prefs.edit().remove("${KEY_AGENT_PREFIX}$agentId").apply()
    }

    // --- Bank / Account Config ---

    fun saveBankShortCode(code: String) {
        prefs.edit().putString(KEY_BANK_CODE, code).apply()
    }

    fun getBankShortCode(): String? = prefs.getString(KEY_BANK_CODE, null)

    fun saveLinkedMobile(mobile: String) {
        prefs.edit().putString(KEY_LINKED_MOBILE, mobile).apply()
    }

    fun getLinkedMobile(): String? = prefs.getString(KEY_LINKED_MOBILE, null)

    // --- Helpers ---

    private fun generateSecret(): String {
        val chars = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789!@#$%"
        return (1..48).map { chars.random() }.joinToString("")
    }

    companion object {
        private const val KEY_UPI_PIN = "upi_pin"
        private const val KEY_API_SECRET = "api_jwt_secret"
        private const val KEY_AGENT_PREFIX = "agent_token_"
        private const val KEY_BANK_CODE = "bank_short_code"
        private const val KEY_LINKED_MOBILE = "linked_mobile"
    }
}
