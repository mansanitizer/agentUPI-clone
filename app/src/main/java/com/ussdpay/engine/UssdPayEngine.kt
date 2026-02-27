package com.ussdpay.engine

import android.app.Activity
import com.romellfudi.ussdlibrary.USSDApi
import com.romellfudi.ussdlibrary.USSDController
import kotlinx.coroutines.*
import timber.log.Timber
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.coroutines.resume

/**
 * USSDPay Engine — wraps VoIpUSSD's USSDController to provide
 * a clean coroutine-based API for automating *99# flows.
 *
 * Design philosophy: FULLY AUTOMATED. No permission prompts, no human gates.
 * We automate the entire journey including PIN entry.
 */
class UssdPayEngine(private val context: android.content.Context) {

    private val ussdApi: USSDApi = USSDController

    // State tracking
    @Volatile var state: UssdSessionState = UssdSessionState.IDLE
        private set

    private val exchanges = mutableListOf<UssdExchange>()
    private var stepIndex = 0

    // Stored UPI PIN (encrypted storage)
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
            // Step 1: Try shortcut *99*3#
            var response = dialUssd("*99*3#")
            logExchange("*99*3#", response)

            // Step 2: Check for "invalid selection"
            if (response.lowercase().contains("invalid") || response.lowercase().contains("not a valid selection")) {
                Timber.w("Shortcut *99*3# failed, falling back to menu-driven dial *99#")
                notifyProgress("Shortcut failed, trying menu-driven dial...")
                
                response = dialUssd("*99#")
                logExchange("*99#", response)

                // Navigate to "Check Balance" (usually option 3)
                response = sendUssdInput("3")
                logExchange("3", response)
            }

            // Step 3: Handle PIN prompt
            val finalResponse = navigateToCompletion(response)
            
            state = UssdSessionState.COMPLETED
            val parsed = UssdResponseParser.parseBalance(finalResponse)
            return@withContext UssdFlowResult(
                success = parsed["success"] == "true",
                flowType = "balance_check",
                rawResponse = finalResponse,
                parsedData = parsed,
                exchanges = exchanges.toList()
            )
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
        } finally {
            cancelUssd()
        }
    }

    /**
     * Send money via VPA: Dial *99*1*3# → VPA → Amount → Remarks → PIN
     *
     * We use a partial shortcut *99*1*3# to skip initial menus while avoiding
     * the unreliable full-string dialing which symbols like '@' often break.
     */
    suspend fun sendMoney(
        recipientVpa: String,
        amount: String,
        remarks: String = "payment"
    ): UssdFlowResult = withContext(Dispatchers.Main) {
        require(hasPin()) { "UPI PIN not set. Call setPin() first." }
        require(recipientVpa.isNotBlank()) { "Recipient VPA cannot be empty" }
        require(amount.isNotBlank()) { "Amount cannot be empty" }

        Timber.i(">>> Starting SEND MONEY (VPA) flow: $amount to $recipientVpa")
        resetSession()
        state = UssdSessionState.DIALING

        try {
            // Step 1: Try partial shortcut *99*1*3# (Safer than full string with @ symbol)
            var response = dialUssd("*99*1*3#")
            logExchange("*99*1*3#", response)

            if (response.lowercase().contains("invalid") || response.lowercase().contains("not a valid selection")) {
                Timber.w("Shortcut *99*1*3# failed, falling back to manual navigation")
                response = dialUssd("*99#")
                logExchange("*99#", response)
                
                response = sendUssdInput("1") // Send Money
                logExchange("1", response)
                
                response = sendUssdInput("3") // VPA
                logExchange("3", response)
            }

            // Wait for the actual prompt to appear (not "USSD code running...")
            response = waitForPrompt(response)

            // Step 2: Enter VPA
            response = sendUssdInput(recipientVpa)
            logExchange(recipientVpa, response)

            // Step 3: Wait for and handle intermediate prompts
            response = waitForPrompt(response)
            if (!response.lowercase().contains("amount") && !response.contains("rupees", ignoreCase = true)) {
                response = navigateToCompletion(response)
            }

            // Step 4: Enter amount
            response = waitForPrompt(response)
            if (response.lowercase().contains("amount") || response.contains("rupees", ignoreCase = true)) {
                response = sendUssdInput(amount)
                logExchange(amount, response)
            }

            // Step 5: Enter remarks
            response = waitForPrompt(response)
            if (response.lowercase().contains("remark")) {
                response = sendUssdInput(remarks)
                logExchange(remarks, response)
            }

            // Step 6: Finalize (PIN, Confirm)
            val finalResponse = navigateToCompletion(response)

            state = UssdSessionState.COMPLETED
            val parsed = UssdResponseParser.parseTransferResult(finalResponse)
            
            return@withContext UssdFlowResult(
                success = parsed["success"] == "true",
                flowType = "send_money_vpa",
                rawResponse = finalResponse,
                parsedData = parsed + mapOf(
                    "recipient" to recipientVpa,
                    "requestedAmount" to amount,
                    "remarks" to remarks
                ),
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
        } finally {
            cancelUssd()
        }
    }

    /**
     * Send money via mobile number: Dial *99*1*1# → Mobile → Amount → Remarks → PIN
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
            // Step 1: Try shortcut *99*1*1#
            var response = dialUssd("*99*1*1#")
            logExchange("*99*1*1#", response)

            if (response.lowercase().contains("invalid") || response.lowercase().contains("not a valid selection")) {
                Timber.w("Shortcut *99*1*1# failed, falling back to manual navigation")
                response = dialUssd("*99#")
                logExchange("*99#", response)
                response = sendUssdInput("1") // Send Money
                logExchange("1", response)
                response = sendUssdInput("1") // Mobile Number
                logExchange("1", response)
            }

            // Wait for the actual prompt to appear
            response = waitForPrompt(response)

            // Step 2: Enter mobile number
            response = sendUssdInput(mobileNumber)
            logExchange(mobileNumber, response)

            // Step 3: Wait for and handle intermediate prompts
            response = waitForPrompt(response)
            if (!response.lowercase().contains("amount") && !response.contains("rupees", ignoreCase = true)) {
                response = navigateToCompletion(response)
            }

            // Step 4: Enter amount
            response = waitForPrompt(response)
            if (response.lowercase().contains("amount") || response.contains("rupees", ignoreCase = true)) {
                response = sendUssdInput(amount)
                logExchange(amount, response)
            }

            // Step 5: Enter remarks
            response = waitForPrompt(response)
            if (response.lowercase().contains("remark")) {
                response = sendUssdInput(remarks)
                logExchange(remarks, response)
            }

            // Step 6: Finalize (PIN, Confirm)
            val finalResponse = navigateToCompletion(response)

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
        } finally {
            cancelUssd()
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
        } finally {
            cancelUssd()
        }
    }

    // =========================================================================
    // LOW-LEVEL USSD INTERACTION — Bridges VoIpUSSD callbacks to coroutines
    // =========================================================================

    private fun cancelUssd() {
        try {
            Timber.d("Engine: Sending cancel to dismiss USSD dialog")
            com.romellfudi.ussdlibrary.USSDServiceKT.cancel()
        } catch (e: Exception) {
            Timber.w(e, "Engine: Cancel failed (dialog may already be dismissed)")
        }
    }

    private suspend fun dialUssd(ussdCode: String): String = withTimeout(30_000) {
        suspendCancellableCoroutine { cont ->
            Timber.d("Dialing: $ussdCode")
            notifyProgress("Dialing $ussdCode ...")
            
            var resumed = false
            ussdApi.callUSSDOverlayInvoke(context, ussdCode, messageMap,
                object : USSDController.CallbackInvoke {
                    override fun responseInvoke(message: String) {
                        if (!resumed && cont.isActive) {
                            resumed = true
                            Timber.d("USSD responseInvoke: $message")
                            cont.resume(message)
                        }
                    }

                    override fun over(message: String) {
                        if (!resumed && cont.isActive) {
                            resumed = true
                            Timber.d("USSD over: $message")
                            cont.resume(message)
                        }
                    }
                }
            )
        }
    }

    private suspend fun sendUssdInput(input: String): String = withTimeout(20_000) {
        suspendCancellableCoroutine { cont ->
            val displayInput = if (input == storedPin) "[PIN]" else input
            Timber.d("Sending USSD input: $displayInput")
            notifyProgress("Sending: $displayInput")

            var resumed = false
            ussdApi.send(input) { response ->
                if (!resumed && cont.isActive) {
                    resumed = true
                    Timber.d("USSD response: $response")
                    cont.resume(response)
                }
            }
            
            cont.invokeOnCancellation { resumed = true }
        }
    }

    private suspend fun navigateToCompletion(currentResponse: String): String {
        var response = currentResponse
        var maxSteps = 8 
        var transientsDetected = 0

        while (maxSteps-- > 0) {
            Timber.d("Engine Navigation: Evaluating response: $response")
            
            when {
                UssdResponseParser.isTransientResponse(response) -> {
                    transientsDetected++
                    if (transientsDetected > 3) {
                        Timber.w("Too many transient responses, aborting to avoid loop")
                        return response
                    }
                    Timber.d("Engine Navigation: Transient response detected, waiting...")
                    notifyProgress("Processing... (please wait)")
                    delay(1000) 
                    
                    val activeService = USSDController.activeService
                    if (activeService != null) {
                        val root = activeService.rootInActiveWindow
                        if (root != null) {
                            val newText = extractTextWorkaround(root)
                            root.recycle()
                            if (newText.isNotBlank() && newText != response) {
                                response = newText
                                continue 
                            }
                        }
                    }
                    continue 
                }

                UssdResponseParser.isAskingForPin(response) -> {
                    state = UssdSessionState.AWAITING_PIN
                    notifyProgress("Entering UPI PIN...")
                    response = sendUssdInput(storedPin!!)
                    logExchange("[PIN]", response)
                    state = UssdSessionState.PIN_SENT
                }

                UssdResponseParser.isFinalResponse(response) -> {
                    Timber.d("Engine Navigation: Final response reached")
                    return response
                }

                UssdResponseParser.isMenuPrompt(response) -> {
                    state = UssdSessionState.SENDING_INPUT
                    notifyProgress("Confirming...")
                    response = sendUssdInput("1")
                    logExchange("1 (confirm)", response)
                }

                else -> {
                    Timber.w("Engine Navigation: Unknown state, treating as final: $response")
                    return response
                }
            }
        }
        return response
    }

    /**
     * Wait for transient "USSD code running..." / "Processing" to clear.
     * Polls the accessibility service root window until real content appears.
     * Returns the settled response text.
     */
    private suspend fun waitForPrompt(currentResponse: String): String {
        var response = currentResponse
        var attempts = 0
        val maxAttempts = 10  // max 10 seconds

        while (attempts < maxAttempts && UssdResponseParser.isTransientResponse(response)) {
            attempts++
            Timber.d("Engine Navigation: Waiting for prompt... (attempt $attempts, current: $response)")
            notifyProgress("Waiting for prompt... ($attempts)")
            delay(1000)

            // Poll the live screen
            val activeService = USSDController.activeService
            if (activeService != null) {
                val root = activeService.rootInActiveWindow
                if (root != null) {
                    val freshText = extractTextWorkaround(root)
                    try { root.recycle() } catch (_: Exception) {}
                    if (freshText.isNotBlank() && freshText != response) {
                        response = freshText
                        Timber.d("Engine Navigation: Prompt updated to: $response")
                    }
                }
            }
        }

        if (UssdResponseParser.isTransientResponse(response)) {
            Timber.w("Engine Navigation: Prompt never settled after $maxAttempts attempts")
        }
        return response
    }

    private fun extractTextWorkaround(node: android.view.accessibility.AccessibilityNodeInfo?): String {
        if (node == null) return ""
        val sb = StringBuilder()
        fun collect(n: android.view.accessibility.AccessibilityNodeInfo?) {
            if (n == null) return
            n.text?.let { sb.append(it).append(" ") }
            for (i in 0 until n.childCount) {
                collect(n.getChild(i))
            }
        }
        collect(node)
        return sb.toString().trim()
    }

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

private sealed class UssdResponse {
    data class Continue(val message: String) : UssdResponse()
    data class End(val message: String) : UssdResponse()
}
