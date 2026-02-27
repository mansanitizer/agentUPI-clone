package com.ussdpay.engine

/**
 * State machine for a USSD session.
 * Each *99# interaction goes through these states.
 */
enum class UssdSessionState {
    IDLE,           // No session active
    DIALING,        // *99# dial initiated, waiting for first response
    AWAITING_MENU,  // Received menu, deciding next input
    SENDING_INPUT,  // Sent a menu selection / data, waiting for response
    AWAITING_PIN,   // USSD is asking for UPI PIN
    PIN_SENT,       // PIN has been sent, waiting for confirmation
    COMPLETED,      // Transaction completed (success or fail)
    ERROR,          // Session errored out
    TIMEOUT         // Session timed out
}

/**
 * Represents a single USSD exchange (request → response).
 */
data class UssdExchange(
    val stepIndex: Int,
    val sent: String,           // What we sent (menu option, VPA, amount, PIN masked)
    val received: String,       // What USSD responded
    val timestamp: Long = System.currentTimeMillis()
)

/**
 * The result of a complete USSD flow.
 */
data class UssdFlowResult(
    val success: Boolean,
    val flowType: String,       // "balance_check", "send_money", etc.
    val rawResponse: String,    // Final USSD message
    val parsedData: Map<String, String> = emptyMap(), // Extracted fields
    val exchanges: List<UssdExchange> = emptyList(),
    val error: String? = null,
    val timestamp: Long = System.currentTimeMillis()
)
