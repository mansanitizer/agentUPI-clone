package com.ussdpay.engine

import timber.log.Timber

/**
 * Parses raw USSD *99# response text into structured data.
 *
 * The *99# responses are terse (max ~182 chars) and vary by bank,
 * but follow general patterns we can extract from.
 */
object UssdResponseParser {

    /**
     * Extract balance from a balance check response.
     * Typical: "Your a/c balance is Rs.1234.56" or "Available Bal:INR 1234.56"
     */
    fun parseBalance(response: String): Map<String, String> {
        val result = mutableMapOf<String, String>()

        // Try multiple patterns for balance
        val patterns = listOf(
            Regex("""(?:bal(?:ance)?|Bal)\s*[:=]?\s*(?:Rs\.?|INR|₹)\s*([\d,]+\.?\d*)""", RegexOption.IGNORE_CASE),
            Regex("""(?:Rs\.?|INR|₹)\s*([\d,]+\.?\d*)""", RegexOption.IGNORE_CASE),
            Regex("""([\d,]+\.\d{2})""")
        )

        for (pattern in patterns) {
            pattern.find(response)?.let { match ->
                result["balance"] = match.groupValues[1].replace(",", "")
                return@let
            }
            if (result.containsKey("balance")) break
        }

        // Detect success/failure
        result["success"] = if (response.lowercase().contains("fail") ||
            response.lowercase().contains("error") ||
            response.lowercase().contains("unable")) "false" else "true"

        result["raw"] = response
        Timber.d("Parsed balance response: $result from: $response")
        return result
    }

    /**
     * Extract transaction result from a send money response.
     * Typical: "Rs.500.00 transferred to xyz@upi. Txn Id: UPI123456789"
     */
    fun parseTransferResult(response: String): Map<String, String> {
        val result = mutableMapOf<String, String>()

        // Transaction ID
        Regex("""(?:Txn\s*(?:Id|ID|id)|UPI\s*Ref)\s*[:.]?\s*(\w+)""", RegexOption.IGNORE_CASE)
            .find(response)?.let {
                result["txnId"] = it.groupValues[1]
            }

        // Amount
        Regex("""(?:Rs\.?|INR|₹)\s*([\d,]+\.?\d*)""", RegexOption.IGNORE_CASE)
            .find(response)?.let {
                result["amount"] = it.groupValues[1].replace(",", "")
            }

        // Success detection
        val isSuccess = response.lowercase().let {
            it.contains("success") || it.contains("transferred") ||
                    it.contains("sent") || it.contains("completed")
        }
        result["success"] = isSuccess.toString()

        // Failure detection
        val isFailure = response.lowercase().let {
            it.contains("fail") || it.contains("declined") ||
                    it.contains("insufficient") || it.contains("error") ||
                    it.contains("unable")
        }
        if (isFailure) result["success"] = "false"

        result["raw"] = response
        Timber.d("Parsed transfer response: $result from: $response")
        return result
    }

    /**
     * Detect if USSD response is asking for PIN entry.
     */
    fun isAskingForPin(response: String): Boolean {
        val lower = response.lowercase()
        // Common phrases for UPI PIN prompts in India
        return (lower.contains("enter") || lower.contains("provide") || lower.contains("input") || lower.contains("set")) &&
                (lower.contains("pin") || lower.contains("mpin") || lower.contains("upi pin") || 
                 lower.contains("secret code") || lower.contains("security code") ||
                 lower.contains("4 digit") || lower.contains("6 digit") || lower.contains("passcode"))
    }

    /**
     * Detect if this is a menu / continuation prompt.
     * USSD uses CON (continue) vs END.
     */
    fun isMenuPrompt(response: String): Boolean {
        val lower = response.lowercase()
        // If it contains numbered options like "1. Send Money" or "1) Balance"
        // OR phrases like "Reply with 1 to..." or "Enter 1 to confirm"
        return Regex("""[1-9][.)]\s*\w+""").containsMatchIn(response) ||
               lower.contains("reply with") || 
               lower.contains("enter 1 to") ||
               (lower.contains("select") && lower.contains("option"))
    }

    /**
     * Detect if this is a final (END) response.
     */
    fun isFinalResponse(response: String): Boolean {
        val lower = response.lowercase()
        return lower.contains("success") || lower.contains("fail") ||
                lower.contains("transferred") || lower.contains("balance") ||
                lower.contains("completed") || lower.contains("declined") ||
                lower.contains("error") || lower.contains("unable")
    }

    /**
     * Detect if this is a transient "Processing" or "Loading" response.
     * These responses should be ignored by the engine, waiting for the real prompt.
     */
    fun isTransientResponse(response: String): Boolean {
        val lower = response.lowercase()
        return lower.contains("ussd code running") || 
               lower.contains("processing") || 
               lower.contains("please wait") || 
               lower.contains("waiting") ||
               lower.contains("loading") ||
               lower.contains("कृपया प्रतीक्षा करें")
    }

    /**
     * Extract mini statement lines.
     */
    fun parseMiniStatement(response: String): Map<String, String> {
        val result = mutableMapOf<String, String>()
        result["raw"] = response
        result["success"] = "true"
        // Mini statements are typically multi-line with date/amount pairs
        val lines = response.split("\n").filter { it.isNotBlank() }
        lines.forEachIndexed { index, line ->
            result["line_$index"] = line.trim()
        }
        return result
    }
}
