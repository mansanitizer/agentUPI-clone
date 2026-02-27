package com.ussdpay.api

import com.ussdpay.data.AgentDao
import com.ussdpay.data.ApiKeyDao
import com.ussdpay.data.ApiKeyEntity
import com.ussdpay.data.CapabilityHelper
import com.ussdpay.data.JobDao
import com.ussdpay.data.TransactionDao
import com.ussdpay.data.TransactionRecord
import com.ussdpay.engine.UssdPayEngine
import com.ussdpay.engine.SecureStorage
import io.ktor.util.*
import io.ktor.http.*
import io.ktor.serialization.gson.*
import io.ktor.server.application.*
import io.ktor.server.engine.*
import io.ktor.server.netty.*
import io.ktor.server.plugins.contentnegotiation.*
import io.ktor.server.plugins.cors.routing.*
import io.ktor.server.plugins.statuspages.*
import io.ktor.server.request.*
import io.ktor.server.response.*
import io.ktor.server.routing.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import timber.log.Timber
import java.util.concurrent.ConcurrentHashMap
import java.util.UUID

/**
 * Embedded Ktor HTTP server running on the Android device.
 * Exposes USSD automation as a REST API for trusted agents/kin.
 */
val KEY_AGENT_CONTEXT_ATTR = AttributeKey<AgentContext>("agentContext")

class ApiServer(
    private val engine: UssdPayEngine,
    private val secureStorage: SecureStorage,
    private val apiKeyDao: ApiKeyDao,
    private val transactionDao: TransactionDao,
    private val agentDao: AgentDao,
    private val jobDao: JobDao,
    private val port: Int = 8099
) {
    private var server: ApplicationEngine? = null

    // Simple in-memory audit log for now
    private val auditLog = mutableListOf<AuditEntry>()

    // Rate limiting: track requests per IP
    private val requestCounts = ConcurrentHashMap<String, MutableList<Long>>()

    fun start() {
        Timber.i("Starting API server on 0.0.0.0:$port")
        server = embeddedServer(Netty, port = port, host = "0.0.0.0") {
            install(ContentNegotiation) {
                gson {
                    setPrettyPrinting()
                    setDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSSZ")
                }
            }
            install(CORS) {
                anyHost() // For testing — lock down later
                allowHeader(HttpHeaders.ContentType)
                allowHeader(HttpHeaders.Authorization)
                allowHeader("x-api-key")
                allowMethod(HttpMethod.Post)
                allowMethod(HttpMethod.Get)
                allowMethod(HttpMethod.Delete)
            }
            install(StatusPages) {
                exception<IllegalArgumentException> { call, cause ->
                    call.respond(HttpStatusCode.BadRequest, ErrorResponse(
                        error = "bad_request",
                        message = cause.message ?: "Invalid request",
                        voiceResponse = "Invalid request."
                    ))
                }
                exception<SecurityException> { call, cause ->
                    call.respond(HttpStatusCode.Unauthorized, ErrorResponse(
                        error = "unauthorized",
                        message = cause.message ?: "Unauthorized",
                        voiceResponse = "Authentication failed. Please check your API key."
                    ))
                }
                exception<Exception> { call, cause ->
                    Timber.e(cause, "Unhandled API error")
                    call.respond(HttpStatusCode.InternalServerError, ErrorResponse(
                        error = "internal_error",
                        message = cause.message ?: "Something went wrong",
                        voiceResponse = "Sorry, the UPI engine is not responding."
                    ))
                }
            }
            configureRoutes()
        }.start(wait = false)
        Timber.i("API server started on port $port")
    }

    fun stop() {
        Timber.i("Stopping API server")
        server?.stop(1000, 5000)
        server = null
    }

    fun isRunning(): Boolean = server != null

    // A simple utility to format currency for text-to-speech
    private fun formatCurrency(amountStr: String?): String {
        if (amountStr.isNullOrEmpty()) return "zero rupees"
        return "$amountStr rupees"
    }

    private suspend fun verifyApiKey(call: ApplicationCall) {
        val path = call.request.path()
        // Skip auth for health and device status
        if (path.startsWith("/health") || path.startsWith("/api/v1/device/status")) {
            call.attributes.put(KEY_AGENT_CONTEXT_ATTR, AgentContext.SYSTEM)
            return
        }

        val providedKey = call.request.header("x-api-key")
            ?: throw SecurityException("Missing x-api-key header")

        // 1. Check if it matches the root device secret
        val defaultSecret = secureStorage.getApiSecret()
        if (defaultSecret != null && providedKey == defaultSecret) {
            call.attributes.put(KEY_AGENT_CONTEXT_ATTR, AgentContext.SYSTEM)
            return
        }

        // 2. Check registered agents (hashed key lookup)
        val agentKeyHash = hashApiKey(providedKey)
        val agent = agentDao.getAgentByApiKey(agentKeyHash)
        if (agent != null) {
            if (!agent.isActive) throw SecurityException("Agent is deactivated")
            agentDao.updateLastSeen(agent.agentId)
            call.attributes.put(KEY_AGENT_CONTEXT_ATTR, AgentContext(
                agentId = agent.agentId,
                agent = agent,
                capabilities = CapabilityHelper.deserialize(agent.capabilities)
            ))
            return
        }

        // 3. Fall back to legacy api_keys table
        val keyRecord = apiKeyDao.getApiKeyByHash(providedKey)
            ?: throw SecurityException("Invalid API Key")
        apiKeyDao.updateApiKey(keyRecord.copy(lastUsedAt = System.currentTimeMillis()))
        call.attributes.put(KEY_AGENT_CONTEXT_ATTR, AgentContext.SYSTEM)
    }

    private fun Application.configureRoutes() {
        routing {
            // Apply API Key Middleware manually for all routes
            intercept(ApplicationCallPipeline.Plugins) {
                try {
                    verifyApiKey(call)
                } catch (e: SecurityException) {
                    call.respond(HttpStatusCode.Unauthorized, ErrorResponse(
                        error = "unauthorized",
                        message = e.message ?: "Unauthorized",
                        voiceResponse = "Authentication failed. Please check your API key."
                    ))
                    finish()
                }
            }

            // ===== Agent Management =====
            with(AgentManagementRoutes(agentDao)) { configureAgentRoutes() }

            // ===== Job Queue =====
            with(JobManagementRoutes(jobDao, agentDao)) { configureJobRoutes() }

            // ===== Health =====
            get("/health") {
                call.respond(HealthResponse(
                    status = "ok",
                    ussdEngineState = engine.state.name,
                    hasPinConfigured = engine.hasPin(),
                    serverPort = port,
                    timestamp = System.currentTimeMillis()
                ))
            }

            // ===== Device Status =====
            get("/api/v1/device/status") {
                val ip = call.request.local.remoteAddress
                audit(ip, "GET", "/api/v1/device/status")

                val pinStatus = if (engine.hasPin()) "configured" else "not configured"
                val stateMessage = "UPI Engine is ${engine.state.name}."

                call.respond(DeviceStatusResponse(
                    ussdEngineState = engine.state.name,
                    pinConfigured = engine.hasPin(),
                    bankCode = secureStorage.getBankShortCode(),
                    linkedMobile = secureStorage.getLinkedMobile()?.let {
                        if (it.length >= 10) "${it.take(2)}****${it.takeLast(4)}" else "****"
                    },
                    voiceResponse = "$stateMessage Your UPI PIN is $pinStatus."
                ))
            }

            // ===== PIN Setup =====
            post("/api/v1/setup/pin") {
                val ip = call.request.local.remoteAddress
                audit(ip, "POST", "/api/v1/setup/pin")

                val req = call.receive<SetPinRequest>()
                require(req.pin.length in 4..6) { "UPI PIN must be 4-6 digits" }
                require(req.pin.all { it.isDigit() }) { "UPI PIN must contain only digits" }

                secureStorage.saveUpiPin(req.pin)
                engine.setPin(req.pin)

                call.respond(ApiResponse(
                    success = true,
                    message = "UPI PIN saved securely",
                    voiceResponse = "UPI PIN has been saved successfully."
                ))
            }

            // ===== Bank Setup =====
            post("/api/v1/setup/bank") {
                val ip = call.request.local.remoteAddress
                audit(ip, "POST", "/api/v1/setup/bank")

                val req = call.receive<SetBankRequest>()
                secureStorage.saveBankShortCode(req.bankCode)
                req.linkedMobile?.let { secureStorage.saveLinkedMobile(it) }

                call.respond(ApiResponse(
                    success = true,
                    message = "Bank configuration saved: ${req.bankCode}",
                    voiceResponse = "Bank configuration has been saved."
                ))
            }

            // ===== Balance Check =====
            get("/api/v1/account/balance") {
                val ip = call.request.local.remoteAddress
                audit(ip, "GET", "/api/v1/account/balance")
                checkRateLimit(ip)

                if (!engine.hasPin()) {
                    call.respond(HttpStatusCode.PreconditionFailed, ErrorResponse(
                        error = "pin_not_set",
                        message = "UPI PIN not configured.",
                        voiceResponse = "Failed to check balance. UPI PIN not configured."
                    ))
                    return@get
                }

                val result = engine.checkBalance()
                audit(ip, "RESULT", "balance_check: success=${result.success}")

                // Save to DB
                val record = TransactionRecord(
                    id = UUID.randomUUID().toString(),
                    timestamp = System.currentTimeMillis(),
                    type = "BALANCE",
                    amount = result.parsedData["balance"],
                    recipient = null,
                    status = if (result.success) "SUCCESS" else "FAILED",
                    rawResponse = result.rawResponse,
                    errorMessage = result.error
                )
                transactionDao.insertTransaction(record)

                if (result.success) {
                    call.respond(BalanceResponse(
                        success = true,
                        balance = result.parsedData["balance"],
                        rawResponse = result.rawResponse,
                        error = null,
                        exchanges = result.exchanges.map { ExchangeDto(it.stepIndex, it.sent, it.received) },
                        voiceResponse = "Your account balance is ${formatCurrency(result.parsedData["balance"])}."
                    ))
                } else {
                    call.respond(HttpStatusCode.BadRequest, BalanceResponse(
                        success = false,
                        balance = null,
                        rawResponse = result.rawResponse,
                        error = result.error,
                        exchanges = result.exchanges.map { ExchangeDto(it.stepIndex, it.sent, it.received) },
                        voiceResponse = "Failed to check balance. ${result.error ?: "Engine unreachable"}"
                    ))
                }
            }

            // ===== Send Money (VPA / Mobile) =====
            post("/api/v1/pay/send") {
                val ip = call.request.local.remoteAddress
                val req = call.receive<SendMoneyRequest>()
                audit(ip, "POST", "/api/v1/pay/send", "to=${req.recipient}, amount=${req.amount}")
                checkRateLimit(ip)

                require(req.recipient.isNotBlank()) { "recipient is required" }
                require(req.amount.isNotBlank()) { "amount is required" }
                val amountNum = req.amount.toDoubleOrNull()
                    ?: throw IllegalArgumentException("amount must be a valid number")
                require(amountNum > 0 && amountNum <= 5000) {
                    "Amount must be between ₹1 and ₹5000 (NPCI limit)"
                }

                if (!engine.hasPin()) {
                    call.respond(HttpStatusCode.PreconditionFailed, ErrorResponse(
                        error = "pin_not_set",
                        message = "UPI PIN not configured.",
                        voiceResponse = "Payment failed. UPI PIN not configured."
                    ))
                    return@post
                }

                val isVpa = req.recipient.contains("@")
                val result = if (isVpa) {
                    engine.sendMoney(req.recipient, req.amount, req.remarks ?: "payment")
                } else if (req.recipient.all { it.isDigit() } && req.recipient.length >= 10) {
                    engine.sendMoneyByMobile(req.recipient, req.amount, req.remarks ?: "payment")
                } else {
                    throw IllegalArgumentException("recipient must be a UPI VPA or 10-digit mobile number")
                }

                audit(ip, "RESULT", "send_money: success=${result.success}, txnId=${result.parsedData["txnId"]}")

                // Save to DB
                val record = TransactionRecord(
                    id = result.parsedData["txnId"] ?: UUID.randomUUID().toString(),
                    timestamp = System.currentTimeMillis(),
                    type = if (isVpa) "SEND_VPA" else "SEND_MOBILE",
                    amount = req.amount,
                    recipient = req.recipient,
                    status = if (result.success) "SUCCESS" else "FAILED",
                    rawResponse = result.rawResponse,
                    errorMessage = result.error
                )
                transactionDao.insertTransaction(record)

                if (result.success) {
                    call.respond(SendMoneyResponse(
                        success = true,
                        txnId = result.parsedData["txnId"],
                        amount = result.parsedData["amount"] ?: req.amount,
                        recipient = req.recipient,
                        rawResponse = result.rawResponse,
                        error = null,
                        exchanges = result.exchanges.map { ExchangeDto(it.stepIndex, it.sent, it.received) },
                        voiceResponse = "Successfully sent ${formatCurrency(req.amount)} to ${req.recipient}."
                    ))
                } else {
                    call.respond(HttpStatusCode.BadRequest, SendMoneyResponse(
                        success = false,
                        txnId = null,
                        amount = req.amount,
                        recipient = req.recipient,
                        rawResponse = result.rawResponse,
                        error = result.error,
                        exchanges = result.exchanges.map { ExchangeDto(it.stepIndex, it.sent, it.received) },
                        voiceResponse = "Payment failed. ${result.error ?: "Engine unreachable"}"
                    ))
                }
            }

            // ===== Mini Statement =====
            get("/api/v1/account/statement") {
                val ip = call.request.local.remoteAddress
                audit(ip, "GET", "/api/v1/account/statement")
                checkRateLimit(ip)

                if (!engine.hasPin()) {
                    call.respond(HttpStatusCode.PreconditionFailed, ErrorResponse(
                        error = "pin_not_set",
                        message = "UPI PIN not configured",
                        voiceResponse = "Failed to get statement. UPI PIN not configured."
                    ))
                    return@get
                }

                val result = engine.miniStatement()
                
                // Save to DB
                val record = TransactionRecord(
                    id = UUID.randomUUID().toString(),
                    timestamp = System.currentTimeMillis(),
                    type = "MINI_STATEMENT",
                    amount = null,
                    recipient = null,
                    status = if (result.success) "SUCCESS" else "FAILED",
                    rawResponse = result.rawResponse,
                    errorMessage = result.error
                )
                transactionDao.insertTransaction(record)

                if (result.success) {
                    val lines = result.parsedData.filter { it.key.startsWith("line_") }.toSortedMap().values.toList()
                    var vr = "Your recent transactions are: "
                    lines.forEachIndexed { index, line ->
                        vr += "Transaction ${index + 1}: $line. "
                    }

                    call.respond(StatementResponse(
                        success = true,
                        rawResponse = result.rawResponse,
                        lines = lines,
                        error = null,
                        voiceResponse = vr
                    ))
                } else {
                    call.respond(HttpStatusCode.BadRequest, StatementResponse(
                        success = false,
                        rawResponse = result.rawResponse,
                        lines = emptyList(),
                        error = result.error,
                        voiceResponse = "Failed to get statement. ${result.error ?: "Engine unreachable"}"
                    ))
                }
            }

             // ===== API Keys Info =====
             get("/api/v1/keys") {
                 val keys = apiKeyDao.getAllApiKeys()
                 call.respond(mapOf("keys" to keys))
             }

             post("/api/v1/keys") {
                 val req = call.receive<Map<String, String>>()
                 val name = req["name"] ?: "Agent"
                 val key = UUID.randomUUID().toString().replace("-", "")
                 apiKeyDao.insertApiKey(ApiKeyEntity(
                     keyHash = key,
                     name = name,
                     createdAt = System.currentTimeMillis(),
                     lastUsedAt = 0
                 ))
                 call.respond(mapOf("success" to true, "key" to key, "name" to name))
             }

            // ===== Audit Log =====
            get("/api/v1/audit") {
                call.respond(mapOf(
                    "entries" to auditLog.takeLast(100),
                    "total" to auditLog.size
                ))
            }

            // ===== USSD Engine State =====
            get("/api/v1/engine/state") {
                call.respond(mapOf(
                    "state" to engine.state.name,
                    "hasPinConfigured" to engine.hasPin()
                ))
            }
        }
    }

    // --- Rate limiting (simple: max 10 requests per minute per IP) ---
    private fun checkRateLimit(ip: String) {
        val now = System.currentTimeMillis()
        val oneMinuteAgo = now - 60_000
        val requests = requestCounts.getOrPut(ip) { mutableListOf() }
        requests.removeAll { it < oneMinuteAgo }
        if (requests.size >= 10) {
            throw RateLimitException("Rate limit exceeded. Max 10 requests per minute.")
        }
        requests.add(now)
    }

    private fun audit(ip: String, method: String, path: String, details: String = "") {
        val entry = AuditEntry(
            ip = ip,
            method = method,
            path = path,
            details = details,
            timestamp = System.currentTimeMillis()
        )
        auditLog.add(entry)
        Timber.d("AUDIT: $entry")
    }
}

class RateLimitException(message: String) : Exception(message)

// --- Request / Response DTOs ---

data class SetPinRequest(val pin: String)
data class SetBankRequest(val bankCode: String, val linkedMobile: String?)
data class SendMoneyRequest(val recipient: String, val amount: String, val remarks: String?)

data class ApiResponse(val success: Boolean, val message: String, val voiceResponse: String)
data class ErrorResponse(val error: String, val message: String, val voiceResponse: String)

data class HealthResponse(
    val status: String,
    val ussdEngineState: String,
    val hasPinConfigured: Boolean,
    val serverPort: Int,
    val timestamp: Long
)

data class DeviceStatusResponse(
    val ussdEngineState: String,
    val pinConfigured: Boolean,
    val bankCode: String?,
    val linkedMobile: String?,
    val voiceResponse: String
)

data class BalanceResponse(
    val success: Boolean,
    val balance: String?,
    val rawResponse: String,
    val error: String?,
    val exchanges: List<ExchangeDto>,
    val voiceResponse: String
)

data class SendMoneyResponse(
    val success: Boolean,
    val txnId: String?,
    val amount: String,
    val recipient: String,
    val rawResponse: String,
    val error: String?,
    val exchanges: List<ExchangeDto>,
    val voiceResponse: String
)

data class StatementResponse(
    val success: Boolean,
    val rawResponse: String,
    val lines: List<String>,
    val error: String?,
    val voiceResponse: String
)

data class ExchangeDto(val step: Int, val sent: String, val received: String)

data class AuditEntry(
    val ip: String,
    val method: String,
    val path: String,
    val details: String,
    val timestamp: Long
)
