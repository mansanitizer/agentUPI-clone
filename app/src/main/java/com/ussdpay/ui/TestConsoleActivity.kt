package com.ussdpay.ui

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.provider.Settings
import android.widget.Button
import android.widget.EditText
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.ussdpay.R
import com.ussdpay.engine.SecureStorage
import com.ussdpay.engine.UssdPayEngine
import com.ussdpay.service.ApiServerService
import com.ussdpay.voice.VoiceFeedbackEngine
import kotlinx.coroutines.launch
import timber.log.Timber
import java.net.Inet4Address
import java.net.NetworkInterface

/**
 * Main Activity — testing dashboard for USSDPay.
 *
 * This is NOT the final user-facing UI (that will be voice-only).
 * This is a developer testing console to validate USSD flows
 * and the REST API before we build the accessibility-first interface.
 */
class TestConsoleActivity : AppCompatActivity() {

    private lateinit var logView: TextView
    private lateinit var scrollView: ScrollView
    private lateinit var statusView: TextView
    private lateinit var pinInput: EditText
    private lateinit var recipientInput: EditText
    private lateinit var amountInput: EditText

    private var ussdEngine: UssdPayEngine? = null
    private var secureStorage: SecureStorage? = null
    private lateinit var voiceEngine: VoiceFeedbackEngine

    private var serviceBound = false

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            val serviceBinder = (binder as ApiServerService.ApiServerBinder)
            secureStorage = serviceBinder.getSecureStorage()
            
            // Create engine with Activity context and give it to the service
            if (ussdEngine == null) {
                ussdEngine = UssdPayEngine(this@TestConsoleActivity)
            }
            serviceBinder.setEngine(ussdEngine!!)
            
            serviceBound = true

            // Wire up progress listener
            ussdEngine?.progressListener = { state, message ->
                runOnUiThread {
                    appendLog("[$state] $message")
                }
            }

            updateStatus()
            appendLog("✅ Service connected, API server running")
            appendLog("📡 API: http://${getDeviceIp()}:8099/health")

            // Speak welcome
            voiceEngine.speak("USSDPay is ready. API server running.")
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            serviceBound = false
            appendLog("⚠️ Service disconnected")
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        // Init views
        logView = findViewById(R.id.logView)
        scrollView = findViewById(R.id.scrollView)
        statusView = findViewById(R.id.statusView)
        pinInput = findViewById(R.id.pinInput)
        recipientInput = findViewById(R.id.recipientInput)
        amountInput = findViewById(R.id.amountInput)

        // Init voice
        voiceEngine = VoiceFeedbackEngine(this)

        // Request permissions
        requestRequiredPermissions()
        checkAccessibilityPermission()

        // Start API server service
        val serviceIntent = Intent(this, ApiServerService::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(serviceIntent)
        } else {
            startService(serviceIntent)
        }
        bindService(serviceIntent, serviceConnection, Context.BIND_AUTO_CREATE)

        // Setup button handlers
        setupButtons()

        appendLog("🚀 USSDPay Testing Console")
        appendLog("─────────────────────────────")
    }

    private fun setupButtons() {
        // Save PIN button
        findViewById<Button>(R.id.btnSavePin).setOnClickListener {
            val pin = pinInput.text.toString().trim()
            if (pin.length !in 4..6 || !pin.all { it.isDigit() }) {
                appendLog("❌ PIN must be 4-6 digits")
                return@setOnClickListener
            }
            secureStorage?.saveUpiPin(pin)
            ussdEngine?.setPin(pin)
            pinInput.text.clear()
            appendLog("✅ UPI PIN saved (${pin.length} digits)")
            voiceEngine.speak("UPI PIN saved")
            updateStatus()
        }

        // Balance Check button
        findViewById<Button>(R.id.btnCheckBalance).setOnClickListener {
            if (ussdEngine?.hasPin() != true) {
                appendLog("❌ Set UPI PIN first!")
                return@setOnClickListener
            }
            appendLog("🔄 Checking balance...")
            voiceEngine.speak("Checking balance")

            lifecycleScope.launch {
                val result = ussdEngine!!.checkBalance()
                appendLog("─── Balance Result ───")
                appendLog("Success: ${result.success}")
                appendLog("Balance: ${result.parsedData["balance"] ?: "N/A"}")
                appendLog("Raw: ${result.rawResponse}")
                result.error?.let { appendLog("Error: $it") }
                result.exchanges.forEach { ex ->
                    appendLog("  [${ex.stepIndex}] Sent: ${ex.sent}")
                    appendLog("  [${ex.stepIndex}] Recv: ${ex.received}")
                }
                appendLog("─────────────────────")

                voiceEngine.speakBalance(result.parsedData["balance"], result.rawResponse)
                updateStatus()
            }
        }

        // Send Money button
        findViewById<Button>(R.id.btnSendMoney).setOnClickListener {
            if (ussdEngine?.hasPin() != true) {
                appendLog("❌ Set UPI PIN first!")
                return@setOnClickListener
            }
            val recipient = recipientInput.text.toString().trim()
            val amount = amountInput.text.toString().trim()

            if (recipient.isBlank() || amount.isBlank()) {
                appendLog("❌ Enter recipient and amount")
                return@setOnClickListener
            }

            appendLog("🔄 Sending ₹$amount to $recipient...")
            voiceEngine.speak("Sending $amount rupees to $recipient")

            lifecycleScope.launch {
                val result = if (recipient.contains("@")) {
                    ussdEngine!!.sendMoney(recipient, amount)
                } else {
                    ussdEngine!!.sendMoneyByMobile(recipient, amount)
                }

                appendLog("─── Send Money Result ───")
                appendLog("Success: ${result.success}")
                appendLog("TxnID: ${result.parsedData["txnId"] ?: "N/A"}")
                appendLog("Raw: ${result.rawResponse}")
                result.error?.let { appendLog("Error: $it") }
                result.exchanges.forEach { ex ->
                    appendLog("  [${ex.stepIndex}] Sent: ${ex.sent}")
                    appendLog("  [${ex.stepIndex}] Recv: ${ex.received}")
                }
                appendLog("─────────────────────────")

                voiceEngine.speakTransferResult(
                    result.success,
                    result.parsedData["amount"],
                    recipient,
                    result.parsedData["txnId"]
                )
                updateStatus()
            }
        }

        // Mini Statement button
        findViewById<Button>(R.id.btnMiniStatement).setOnClickListener {
            if (ussdEngine?.hasPin() != true) {
                appendLog("❌ Set UPI PIN first!")
                return@setOnClickListener
            }
            appendLog("🔄 Fetching mini statement...")

            lifecycleScope.launch {
                val result = ussdEngine!!.miniStatement()
                appendLog("─── Mini Statement ───")
                appendLog("Success: ${result.success}")
                appendLog("Raw: ${result.rawResponse}")
                appendLog("──────────────────────")
                updateStatus()
            }
        }
    }

    private fun updateStatus() {
        val ip = getDeviceIp()
        val pinSet = ussdEngine?.hasPin() == true
        val state = ussdEngine?.state?.name ?: "N/A"

        lifecycleScope.launch {
            var publicUrl: String? = null
            try {
                // Try to fetch public URL from our Node.js wrapper
                val response = java.net.URL("http://127.0.0.1:3000/api/status").openConnection().apply {
                    setRequestProperty("x-api-key", "qeVbODRaOPMSFRbGthQYmMGUDnhWlJEmaYiaYyTlwVnYHOtusPoAIMLbsZnyvotd")
                    connectTimeout = 1000
                    readTimeout = 1000
                }.getInputStream().bufferedReader().use { it.readText() }
                
                if (response.contains("publicUrl")) {
                    val regex = "\"publicUrl\":\"(https://[^\"]+)\"".toRegex()
                    publicUrl = regex.find(response)?.groupValues?.get(1)
                }
            } catch (e: Exception) {
                Timber.w("Could not fetch public URL: ${e.message}")
            }

            runOnUiThread {
                statusView.text = buildString {
                    appendLine("API: http://$ip:8099")
                    publicUrl?.let { appendLine("Cloudflare: $it") }
                    appendLine("PIN: ${if (pinSet) "✅ Set" else "❌ Not set"}")
                    appendLine("Engine: $state")
                }
            }
        }
    }

    private fun appendLog(message: String) {
        runOnUiThread {
            logView.append("$message\n")
            scrollView.post { scrollView.fullScroll(ScrollView.FOCUS_DOWN) }
        }
        Timber.d(message)
    }

    private fun getDeviceIp(): String {
        try {
            NetworkInterface.getNetworkInterfaces()?.toList()?.forEach { intf ->
                intf.inetAddresses?.toList()?.forEach { addr ->
                    if (!addr.isLoopbackAddress && addr is Inet4Address) {
                        return addr.hostAddress ?: "unknown"
                    }
                }
            }
        } catch (e: Exception) {
            Timber.e(e, "Failed to get device IP")
        }
        return "localhost"
    }

    private fun requestRequiredPermissions() {
        val permissions = mutableListOf(
            Manifest.permission.CALL_PHONE,
            Manifest.permission.READ_PHONE_STATE
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            permissions.add(Manifest.permission.POST_NOTIFICATIONS)
        }

        val needed = permissions.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (needed.isNotEmpty()) {
            ActivityCompat.requestPermissions(this, needed.toTypedArray(), 1001)
        }
    }

    private fun checkAccessibilityPermission() {
        if (!isAccessibilityServiceEnabled()) {
            appendLog("⚠️ Accessibility Service is DISABLED")
            Toast.makeText(this, "Please enable USSDPay in Accessibility Settings", Toast.LENGTH_LONG).show()
            requestAccessibilityPermission()
        } else {
            appendLog("✅ Accessibility Service is ENABLED")
        }
    }

    private fun isAccessibilityServiceEnabled(): Boolean {
        val expectedComponentName = ComponentName(this, "com.romellfudi.ussdlibrary.USSDServiceKT")
        val enabledServices = Settings.Secure.getString(contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
        return enabledServices?.contains(expectedComponentName.flattenToString()) == true
    }

    private fun requestAccessibilityPermission() {
        val intent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        startActivity(intent)
    }

    override fun onDestroy() {
        voiceEngine.shutdown()
        if (serviceBound) {
            unbindService(serviceConnection)
        }
        super.onDestroy()
    }
}
