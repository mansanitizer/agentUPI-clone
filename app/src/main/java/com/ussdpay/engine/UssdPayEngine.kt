package com.ussdpay.engine

import android.app.Activity
import com.romellfudi.ussdlibrary.USSDApi
import com.romellfudi.ussdlibrary.USSDController
import kotlinx.coroutines.*
import timber.log.Timber
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine

/**
 * USSDPay Engine — wraps VoIpUSSD's USSDController to provide
 * a clean coroutine-based API for automating *99# flows.
 *
 * Design philosophy: FULLY AUTOMATED. No permission prompts, no human gates.
 * We automate the entire journey including PIN entry.
 * Human approval gates will be added later based on user research.
 */
class UssdPayEngine(private val activity: Activity) {

    private val ussdApi: USSDApi = USSDController

    // State tracking
    @Volatile var state: UssdSessionState = UssdSessionState.IDLE
        private set

    private val exchanges = mutableListOf<UssdExchange>()
    private var stepIndex = 0

    // Stored UPI PIN (encrypted storage handled by SecureStorage)
    private var storedPin: String? = null

    // Response queue for coroutine-based flow
    private val responseQueue = ConcurrentLinkedQueue<UssdResponse>()

    // Standard USSD message classification map
    private val messageMap: HashMap<String, List<String>> = hashMapOf(
        "KEY_LOGIN" to listOf(
            "waiting", "loading", "esperando", "espere",
            "please wait", "processing", "कृपया प्रतीक्षा करें"
        ),
        "KEY_ERROR" to listOf(
            "error", "problem", "null", "failed",
            "unable", "connection", "try again",
            "timeout", "expired", "invalid",
            "गलत", "त्रुटि"
        )
    )

    // Listener for real-time progress updates
    var progressListener: ((UssdSessionState, String) -> Unit)? = null

    /**
     * Set the stored UPI PIN for fully automated flows.
     * In production this comes from EncryptedSharedPreferences.
     */
    fun setPin(pin: String) {
        storedPin = pin
        Timber.d("UPI PIN stored (length=${pin.length})")
    }

    fun hasPin(): Boolean = !storedPin.isNullOrEmpty()

    // =========================================================================
    // HIGH-LEVEL FLOWS — These are the public API
    // =========================================================================

    /**
     * Check balance: Dial *99*3# → Enter PIN → Read balance
     */
    suspend fun checkBalance(): UssdFlowResult = withContext(Dispatchers.Main) {
        require(hasPin()) { "UPI PIN not set. Call setPin() first." }
        Timber.i(">>> Starting BALANCE CHECK flow")
        resetSession()
        state = UssdSessionState.DIALING

        try {
            // Step 1: Dial *99*3# (balance enquiry shortcode)
            val firstResponse = dialUssd("*99*3#")
            logExchange("*99*3#", firstResponse)

            // Step 2: The response should ask for UPI PIN
            if (UssdResponseParser.isAskingForPin(firstResponse)) {
                state = UssdSessionState.AWAITING_PIN
                notifyProgress("PIN requested, entering automatically...")

                val pinResponse = sendUssdInput(storedPin!!)
                logExchange("[PIN]", pinResponse)
                state = UssdSessionState.COMPLETED

                val parsed = UssdResponseParser.parseBalance(pinResponse)
                return@withContext UssdFlowResult(
                    success = parsed["success"] == "true",
                    flowType = "balance_check",
                    rawResponse = pinResponse,
                    parsedData = parsed,
                    exchanges = exchanges.toList()
                )
            } else {
                // Some banks show a menu first — try to navigate to balance
                // Send "1" for balance option if it's a menu
                state = UssdSessionState.SENDING_INPUT
                val menuResponse = sendUssdInput("1")
                logExchange("1", menuResponse)

                if (UssdResponseParser.isAskingForPin(menuResponse)) {
                    state = UssdSessionState.AWAITING_PIN
                    val pinResponse = sendUssdInput(storedPin!!)
                    logExchange("[PIN]", pinResponse)
                    state = UssdSessionState.COMPLETED

                    val parsed = UssdResponseParser.parseBalance(pinResponse)
                    return@withContext UssdFlowResult(
                        success = parsed["success"] == "true",
                        flowType = "balance_check",
                        rawResponse = pinResponse,
                        parsedData = parsed,
                        exchanges = exchanges.toList()
                    )
                }

                // Fallback: treat whatever we got as the final response
                state = UssdSessionState.COMPLETED
                val parsed = UssdResponseParser.parseBalance(menuResponse)
                return@withContext UssdFlowResult(
                    success = parsed["success"] == "true",
                    flowType = "balance_check",
                    rawResponse = menuResponse,
                    parsedData = parsed,
                    exchanges = exchanges.toList()
                )
            }
        } catch (e: Exception) {
            state = UssdSessionState.ERROR
            Timber.e(e, "Balance check failed")
            return@withContext UssdFlowResult(
                success = false,
                flowType = "balance_check",
                rawResponse = "",
                error = e.message ?: "Unknown error",
                exchanges = exchanges.toList()
            )
        }
    }

    /**
     * Send money via VPA: Dial *99*1*3*<VPA>*<AMOUNT>*<REMARKS># → PIN → Confirm
     *
     * According to NPCI spec, the long-form dial string can be used to skip menus:
     * *99*1*3*recipientVPA*amount*remarks#
     */
    suspend fun sendMoney(
        recipientVpa: String,
        amount: String,
        remarks: String = "payment"
    ): UssdFlowResult = withContext(Dispatchers.Main) {
        require(hasPin()) { "UPI PIN not set. Call setPin() first." }
        require(recipientVpa.isNotBlank()) { "Recipient VPA cannot be empty" }
        require(amount.isNotBlank()) { "Amount cannot be empty" }

        Timber.i(">>> Starting SEND MONEY flow: $amount to $recipientVpa")
        resetSession()
        state = UssdSessionState.DIALING

        try {
            // Try the long-form dial string first (skip menus)
            val dialString = "*99*1*3*${recipientVpa}*${amount}*${remarks}#"
            val firstResponse = dialUssd(dialString)
            logExchange(dialString, firstResponse)

            // Navigate through whatever responses we get
            val finalResponse = navigateToCompletion(firstResponse)

            state = UssdSessionState.COMPLETED
            val parsed = UssdResponseParser.parseTransferResult(finalResponse)
            parsed.toMutableMap().apply {
                put("recipient", recipientVpa)
                put("requestedAmount", amount)
                put("remarks", remarks)
            }

            return@withContext UssdFlowResult(
                success = parsed["success"] == "true",
                flowType = "send_money_vpa",
                rawResponse = finalResponse,
                parsedData = parsed,
                exchanges = exchanges.toList()
            )
        } catch (e: Exception) {
            state = UssdSessionState.ERROR
            Timber.e(e, "Send money failed")
            return@withContext UssdFlowResult(
                success = false,
                flowType = "send_money_vpa",
                rawResponse = "",
                error = e.message ?: "Unknown error",
                exchanges = exchanges.toList()
            )
        }
    }

    /**
     * Send money via mobile number:
     * Menu-driven: *99# → 1 (Send Money) → mobile → amount → remarks → PIN
     */
    suspend fun sendMoneyByMobile(
        mobileNumber: String,
        amount: String,
        remarks: String = "payment"
    ): UssdFlowResult = withContext(Dispatchers.Main) {
        require(hasPin()) { "UPI PIN not set. Call setPin() first." }
        Timber.i(">>> Starting SEND MONEY (Mobile) flow: $amount to $mobileNumber")
        resetSession()
        state = UssdSessionState.DIALING

        try {
            // Step 1: Dial *99#
            val menuResponse = dialUssd("*99#")
            logExchange("*99#", menuResponse)

            // Step 2: Select "Send Money" (usually option 1 or 3)
            state = UssdSessionState.SENDING_INPUT
            val sendOption = sendUssdInput("1")
            logExchange("1", sendOption)

            // Step 3: Enter mobile number
            val mobileResp = sendUssdInput(mobileNumber)
            logExchange(mobileNumber, mobileResp)

            // Step 4: Enter amount
            val amountResp = sendUssdInput(amount)
            logExchange(amount, amountResp)

            // Step 5: Enter remarks
            val remarksResp = sendUssdInput(remarks)
            logExchange(remarks, remarksResp)

            // Step 6: Navigate rest (confirm, PIN)
            val finalResponse = navigateToCompletion(remarksResp)

            state = UssdSessionState.COMPLETED
            val parsed = UssdResponseParser.parseTransferResult(finalResponse)

            return@withContext UssdFlowResult(
                success = parsed["success"] == "true",
                flowType = "send_money_mobile",
                rawResponse = finalResponse,
                parsedData = parsed + mapOf(
                    "recipient" to mobileNumber,
                    "requestedAmount" to amount,
                    "remarks" to remarks
                ),
                exchanges = exchanges.toList()
            )
        } catch (e: Exception) {
            state = UssdSessionState.ERROR
            Timber.e(e, "Send money by mobile failed")
            return@withContext UssdFlowResult(
                success = false,
                flowType = "send_money_mobile",
                rawResponse = "",
                error = e.message ?: "Unknown error",
                exchanges = exchanges.toList()
            )
        }
    }

    /**
     * Mini statement: *99*3# → option 2 → PIN → read
     */
    suspend fun miniStatement(): UssdFlowResult = withContext(Dispatchers.Main) {
        require(hasPin()) { "UPI PIN not set. Call setPin() first." }
        Timber.i(">>> Starting MINI STATEMENT flow")
        resetSession()
        state = UssdSessionState.DIALING

        try {
            val firstResponse = dialUssd("*99*3#")
            logExchange("*99*3#", firstResponse)

            // Select mini statement option (usually 2)
            val menuResp = sendUssdInput("2")
            logExchange("2", menuResp)

            val finalResponse = navigateToCompletion(menuResp)

            state = UssdSessionState.COMPLETED
            val parsed = UssdResponseParser.parseMiniStatement(finalResponse)

            return@withContext UssdFlowResult(
                success = parsed["success"] == "true",
                flowType = "mini_statement",
                rawResponse = finalResponse,
                parsedData = parsed,
                exchanges = exchanges.toList()
            )
        } catch (e: Exception) {
            state = UssdSessionState.ERROR
            Timber.e(e, "Mini statement failed")
            return@withContext UssdFlowResult(
                success = false,
                flowType = "mini_statement",
                rawResponse = "",
                error = e.message ?: "Unknown error",
                exchanges = exchanges.toList()
            )
        }
    }

    // =========================================================================
    // LOW-LEVEL USSD INTERACTION — Bridges VoIpUSSD callbacks to coroutines
    // =========================================================================

    /**
     * Dial a USSD code and suspend until we get the first response.
     * This bridges VoIpUSSD's callback model to Kotlin coroutines.
     */
    private suspend fun dialUssd(ussdCode: String): String = suspendCoroutine { cont ->
        Timber.d("Dialing: $ussdCode")
        notifyProgress("Dialing $ussdCode ...")

        ussdApi.callUSSDOverlayInvoke(activity, ussdCode, messageMap,
            object : USSDController.CallbackInvoke {
                override fun responseInvoke(message: String) {
                    Timber.d("USSD responseInvoke: $message")
                    // Session is alive, we got a CON response (menu/input prompt)
                    cont.resume(message)
                }

                override fun over(message: String) {
                    Timber.d("USSD over: $message")
                    // Session ended — this is the final response (END)
                    cont.resume(message)
                }
            }
        )
    }

    /**
     * Send input to an active USSD session and get the next response.
     */
    private suspend fun sendUssdInput(input: String): String = suspendCoroutine { cont ->
        val displayInput = if (input == storedPin) "[PIN]" else input
        Timber.d("Sending USSD input: $displayInput")
        notifyProgress("Sending: $displayInput")

        ussdApi.send(input) { response ->
            Timber.d("USSD response: $response")
            cont.resume(response)
        }
    }

    /**
     * Navigate through remaining USSD prompts until completion.
     * Handles: PIN entry, confirmation prompts, and final responses.
     */
    private suspend fun navigateToCompletion(currentResponse: String): String {
        var response = currentResponse
        var maxSteps = 5 // Safety limit to avoid infinite loops

        while (maxSteps-- > 0) {
            when {
                UssdResponseParser.isAskingForPin(response) -> {
                    state = UssdSessionState.AWAITING_PIN
                    notifyProgress("Entering UPI PIN...")
                    response = sendUssdInput(storedPin!!)
                    logExchange("[PIN]", response)
                    state = UssdSessionState.PIN_SENT
                }

                UssdResponseParser.isFinalResponse(response) -> {
                    // We're done
                    return response
                }

                UssdResponseParser.isMenuPrompt(response) -> {
                    // If there's a confirm option (usually "1" for confirm)
                    state = UssdSessionState.SENDING_INPUT
                    notifyProgress("Confirming...")
                    response = sendUssdInput("1")
                    logExchange("1 (confirm)", response)
                }

                else -> {
                    // Unknown state — treat as final
                    Timber.w("Unknown USSD state, treating as final: $response")
                    return response
                }
            }
        }

        Timber.w("Reached max navigation steps, returning last response: $response")
        return response
    }

    // =========================================================================
    // HELPERS
    // =========================================================================

    private fun resetSession() {
        exchanges.clear()
        stepIndex = 0
        state = UssdSessionState.IDLE
    }

    private fun logExchange(sent: String, received: String) {
        exchanges.add(UssdExchange(
            stepIndex = stepIndex++,
            sent = sent,
            received = received
        ))
    }

    private fun notifyProgress(message: String) {
        Timber.d("Progress: [$state] $message")
        progressListener?.invoke(state, message)
    }
}

/**
 * Internal sealed class for USSD response types.
 */
private sealed class UssdResponse {
    data class Continue(val message: String) : UssdResponse()
    data class End(val message: String) : UssdResponse()
}
