package com.ussdpay.ui

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.ussdpay.engine.SecureStorage
import com.ussdpay.engine.UssdPayEngine
import com.ussdpay.service.ApiServerService
import com.ussdpay.ui.screens.AccessibilityBanner
import com.ussdpay.ui.screens.ChatMessage
import com.ussdpay.ui.screens.HomeScreen
import com.ussdpay.ui.screens.PinScreen
import com.ussdpay.ui.screens.SettingsOverlay
import com.ussdpay.ui.theme.USSDPayTheme
import com.ussdpay.voice.VoiceFeedbackEngine
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import timber.log.Timber
import java.text.SimpleDateFormat
import java.util.*

class MainActivity : ComponentActivity() {

    private var ussdEngine: UssdPayEngine? = null
    private var secureStorage: SecureStorage? = null
    private lateinit var voiceEngine: VoiceFeedbackEngine
    private var apiServerBinder: ApiServerService.ApiServerBinder? = null

    private var serviceBound by mutableStateOf(false)
    private var isPinSet by mutableStateOf(false)
    private var engineState by mutableStateOf("Offline")
    private val chatMessages = mutableStateListOf<ChatMessage>()
    private var accessibilityEnabled by mutableStateOf(true)
    private var cloudflareUrl by mutableStateOf<String?>(null)

    override fun onResume() {
        super.onResume()
        accessibilityEnabled = isAccessibilityEnabled()
    }

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            apiServerBinder = (binder as ApiServerService.ApiServerBinder)
            secureStorage = apiServerBinder!!.getSecureStorage()
            
            if (ussdEngine == null) {
                ussdEngine = UssdPayEngine(this@MainActivity)
            }
            apiServerBinder!!.setEngine(ussdEngine!!)
            
            serviceBound = true
            isPinSet = ussdEngine?.hasPin() == true
            engineState = "Online"

            ussdEngine?.progressListener = { state, message ->
                runOnUiThread {
                    addSystemMessage("[$state] $message")
                }
            }

            voiceEngine.speak("USSDPay is ready.")
            addSystemMessage("✅ Service connected. API server running on port 8099.")
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            serviceBound = false
            apiServerBinder = null
            engineState = "Offline"
            addSystemMessage("⚠️ Service disconnected")
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        
        voiceEngine = VoiceFeedbackEngine(this)
        
        checkAndRequestPermissions()
        
        startAndBindService()

        // Initial welcome message
        addSystemMessage("Hi! I'm your UPI assistant. I can help you check balance or send money.")

        setContent {
            USSDPayTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    val navController = rememberNavController()
                    val coroutineScope = rememberCoroutineScope()
                    
                    // Start polling for Cloudflare URL once service is bound
                    LaunchedEffect(serviceBound) {
                        if (serviceBound) {
                            while(isActive) {
                                val url = apiServerBinder?.getCloudflaredTunnelUrl()
                                if (url != null && url != cloudflareUrl) {
                                    cloudflareUrl = url
                                    addSystemMessage("🌐 Cloudflare Tunnel Established.", "URL: $url\n\n(Use this URL from anywhere to reach your phone's API)")
                                }
                                delay(2000)
                            }
                        }
                    }

                    // Determine start destination
                    val startDest = if (isPinSet) "home" else "pin_setup"

                    NavHost(navController = navController, startDestination = startDest) {
                        composable("pin_setup") {
                            PinScreen(
                                onSavePin = { pin ->
                                    secureStorage?.saveUpiPin(pin)
                                    ussdEngine?.setPin(pin)
                                    isPinSet = true
                                    voiceEngine.speak("UPI PIN saved.")
                                    navController.navigate("home") {
                                        popUpTo("pin_setup") { inclusive = true }
                                    }
                                }
                            )
                        }
                        composable("home") {
                            var showSettings by remember { mutableStateOf(false) }
                            var showSendMoney by remember { mutableStateOf(false) }

                            // If somehow PIN is reset, go back
                            LaunchedEffect(isPinSet) {
                                if (!isPinSet && serviceBound) {
                                    navController.navigate("pin_setup") {
                                        popUpTo("home") { inclusive = true }
                                    }
                                }
                            }

                            androidx.compose.foundation.layout.Column(modifier = Modifier.fillMaxSize()) {
                                if (!accessibilityEnabled) {
                                    AccessibilityBanner()
                                }

                                HomeScreen(
                                    messages = chatMessages,
                                    assistantStatus = engineState,
                                    onCheckBalanceClick = {
                                        addUserMessage("Check my balance")
                                        voiceEngine.speak("Checking balance")
                                        coroutineScope.launch {
                                            val result = ussdEngine?.checkBalance()
                                            if (result != null && result.success) {
                                                val bal = result.parsedData["balance"] ?: "N/A"
                                                addSystemMessage(
                                                    "Balance Retrieved",
                                                    details = "₹ $bal\n\nRaw: ${result.rawResponse}"
                                                )
                                                voiceEngine.speakBalance(bal, result.rawResponse)
                                            } else {
                                                val err = result?.error ?: "Unknown error"
                                                addSystemMessage("Failed: $err")
                                                voiceEngine.speak("Failed to check balance.")
                                            }
                                        }
                                    },
                                    onSendMoneyClick = {
                                        showSendMoney = true
                                    }
                                )
                            } // Close Column
                            
                            if (showSendMoney) {
                                com.ussdpay.ui.screens.SendMoneyOverlay(
                                    onDismissRequest = { showSendMoney = false },
                                    onSend = { recipient, amount ->
                                        showSendMoney = false
                                        addUserMessage("Send ₹$amount to $recipient")
                                        voiceEngine.speak("Sending $amount rupees to $recipient")
                                        coroutineScope.launch {
                                            val result = if (recipient.contains("@")) {
                                                ussdEngine?.sendMoney(recipient, amount)
                                            } else {
                                                ussdEngine?.sendMoneyByMobile(recipient, amount)
                                            }
                                            
                                            if (result != null && result.success) {
                                                addSystemMessage(
                                                    "Transfer Successful",
                                                    details = "₹$amount sent to $recipient\nTxn ID: ${result.parsedData["txnId"] ?: "unknown"}\n\nRaw: ${result.rawResponse}"
                                                )
                                                voiceEngine.speakTransferResult(
                                                    true,
                                                    amount,
                                                    recipient,
                                                    result.parsedData["txnId"]
                                                )
                                            } else {
                                                val err = result?.error ?: "Unknown error"
                                                addSystemMessage("Transfer Failed: $err")
                                                voiceEngine.speakTransferResult(false, amount, recipient, null)
                                            }
                                        }
                                    }
                                )
                            }
                            
                            if (showSettings) {
                                SettingsOverlay(
                                    onDismissRequest = { showSettings = false },
                                    onSave = { url, key -> 
                                        // TODO: save Cloudflare config
                                        showSettings = false
                                        addSystemMessage("Remote Configuration Saved.")
                                    }
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    private fun startAndBindService() {
        val serviceIntent = Intent(this, ApiServerService::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(serviceIntent)
        } else {
            startService(serviceIntent)
        }
        bindService(serviceIntent, serviceConnection, Context.BIND_AUTO_CREATE)
    }

    private fun addSystemMessage(text: String, details: String? = null) {
        val time = SimpleDateFormat("h:mm a", Locale.getDefault()).format(Date())
        chatMessages.add(ChatMessage(UUID.randomUUID().toString(), text, false, time, details))
    }

    private fun addUserMessage(text: String) {
        val time = SimpleDateFormat("h:mm a", Locale.getDefault()).format(Date())
        chatMessages.add(ChatMessage(UUID.randomUUID().toString(), text, true, time))
    }

    override fun onDestroy() {
        voiceEngine.shutdown()
        if (serviceBound) {
            unbindService(serviceConnection)
        }
        super.onDestroy()
    }

    private fun checkAndRequestPermissions() {
        val permissions = mutableListOf(
            android.Manifest.permission.CALL_PHONE,
            android.Manifest.permission.READ_PHONE_STATE
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            permissions.add(android.Manifest.permission.POST_NOTIFICATIONS)
        }

        val needed = permissions.filter {
            androidx.core.content.ContextCompat.checkSelfPermission(this, it) != android.content.pm.PackageManager.PERMISSION_GRANTED
        }
        if (needed.isNotEmpty()) {
            androidx.core.app.ActivityCompat.requestPermissions(this, needed.toTypedArray(), 1001)
        }
    }

    private fun isAccessibilityEnabled(): Boolean {
        val expectedComponentName = ComponentName(this, "com.romellfudi.ussdlibrary.USSDServiceKT")
        val enabledServices = android.provider.Settings.Secure.getString(contentResolver, android.provider.Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
        return enabledServices?.contains(expectedComponentName.flattenToString()) == true
    }
}
