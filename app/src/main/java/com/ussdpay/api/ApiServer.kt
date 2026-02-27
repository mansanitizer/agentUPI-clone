package com.ussdpay.api

import com.ussdpay.engine.UssdPayEngine
import com.ussdpay.engine.SecureStorage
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

/**
 * Embedded Ktor HTTP server running on the Android device.
 * Exposes USSD automation as a REST API for trusted agents/kin.
 *
 * Default port: 8099 (like *99#)
 *
 * For testing: NO authentication. We'll add JWT + agent roles later.
 * For now, anyone on the same network can hit the API.
 */
class ApiServer(
    private val engine: UssdPayEngine,
    private val secureStorage: SecureStorage,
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
                allowMethod(HttpMethod.Post)
                allowMethod(HttpMethod.Get)
                allowMethod(HttpMethod.Delete)
            }
            install(StatusPages) {
                exception<IllegalArgumentException> { call, cause ->
                    call.respond(HttpStatusCode.BadRequest, ErrorResponse(
                        error = "bad_request",
                        message = cause.message ?: "Invalid request"
                    ))
                }
                exception<Exception> { call, cause ->
                    Timber.e(cause, "Unhandled API error")
                    call.respond(HttpStatusCode.InternalServerError, ErrorResponse(
                        error = "internal_error",
                        message = cause.message ?: "Something went wrong"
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

    private fun Application.configureRoutes() {
        routing {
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

                call.respond(DeviceStatusResponse(
                    ussdEngineState = engine.state.name,
                    pinConfigured = engine.hasPin(),
                    bankCode = secureStorage.getBankShortCode(),
                    linkedMobile = secureStorage.getLinkedMobile()?.let {
                        // Mask mobile: 98****4321
                        if (it.length >= 10) "${it.take(2)}****${it.takeLast(4)}" else "****"
                    }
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
                    message = "UPI PIN saved securely"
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
                    message = "Bank configuration saved: ${req.bankCode}"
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
                        message = "UPI PIN not configured. POST to /api/v1/setup/pin first."
                    ))
                    return@get
                }

                val result = engine.checkBalance()
                audit(ip, "RESULT", "balance_check: success=${result.success}")

                call.respond(BalanceResponse(
                    success = result.success,
                    balance = result.parsedData["balance"],
                    rawResponse = result.rawResponse,
                    error = result.error,
                    exchanges = result.exchanges.map { ExchangeDto(it.stepIndex, it.sent, it.received) }
                ))
            }

            // ===== Send Money (VPA) =====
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
                        message = "UPI PIN not configured. POST to /api/v1/setup/pin first."
                    ))
                    return@post
                }

                val result = if (req.recipient.contains("@")) {
                    // VPA (UPI ID)
                    engine.sendMoney(req.recipient, req.amount, req.remarks ?: "payment")
                } else if (req.recipient.all { it.isDigit() } && req.recipient.length >= 10) {
                    // Mobile number
                    engine.sendMoneyByMobile(req.recipient, req.amount, req.remarks ?: "payment")
                } else {
                    throw IllegalArgumentException(
                        "recipient must be a UPI VPA (e.g. name@upi) or 10-digit mobile number"
                    )
                }

                audit(ip, "RESULT", "send_money: success=${result.success}, txnId=${result.parsedData["txnId"]}")

                call.respond(SendMoneyResponse(
                    success = result.success,
                    txnId = result.parsedData["txnId"],
                    amount = result.parsedData["amount"] ?: req.amount,
                    recipient = req.recipient,
                    rawResponse = result.rawResponse,
                    error = result.error,
                    exchanges = result.exchanges.map { ExchangeDto(it.stepIndex, it.sent, it.received) }
                ))
            }

            // ===== Mini Statement =====
            get("/api/v1/account/statement") {
                val ip = call.request.local.remoteAddress
                audit(ip, "GET", "/api/v1/account/statement")
                checkRateLimit(ip)

                if (!engine.hasPin()) {
                    call.respond(HttpStatusCode.PreconditionFailed, ErrorResponse(
                        error = "pin_not_set",
                        message = "UPI PIN not configured"
                    ))
                    return@get
                }

                val result = engine.miniStatement()
                call.respond(StatementResponse(
                    success = result.success,
                    rawResponse = result.rawResponse,
                    lines = result.parsedData.filter { it.key.startsWith("line_") }
                        .toSortedMap().values.toList(),
                    error = result.error
                ))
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

data class ApiResponse(val success: Boolean, val message: String)
data class ErrorResponse(val error: String, val message: String)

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
    val linkedMobile: String?
)

data class BalanceResponse(
    val success: Boolean,
    val balance: String?,
    val rawResponse: String,
    val error: String?,
    val exchanges: List<ExchangeDto>
)

data class SendMoneyResponse(
    val success: Boolean,
    val txnId: String?,
    val amount: String,
    val recipient: String,
    val rawResponse: String,
    val error: String?,
    val exchanges: List<ExchangeDto>
)

data class StatementResponse(
    val success: Boolean,
    val rawResponse: String,
    val lines: List<String>,
    val error: String?
)

data class ExchangeDto(val step: Int, val sent: String, val received: String)

data class AuditEntry(
    val ip: String,
    val method: String,
    val path: String,
    val details: String,
    val timestamp: Long
)
