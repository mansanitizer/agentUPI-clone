package com.ussdpay.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.os.Binder
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.ussdpay.R
import com.ussdpay.USSDPayApp
import com.ussdpay.api.ApiServer
import com.ussdpay.engine.SecureStorage
import com.ussdpay.engine.UssdPayEngine
import timber.log.Timber

/**
 * Foreground service that keeps the REST API server alive.
 * Runs as a persistent notification so Android doesn't kill it.
 */
class ApiServerService : Service() {

    private lateinit var apiServer: ApiServer
    private lateinit var ussdEngine: UssdPayEngine
    private lateinit var secureStorage: SecureStorage
    private lateinit var cloudflaredService: CloudflaredService
    private var jobExecutor: JobExecutorService? = null

    private val binder = ApiServerBinder()

    inner class ApiServerBinder : Binder() {
        fun getService(): ApiServerService = this@ApiServerService
        fun setEngine(engine: UssdPayEngine) {
            ussdEngine = engine
            val db = (application as USSDPayApp).database
            apiServer = ApiServer(
                ussdEngine, secureStorage,
                db.apiKeyDao(), db.transactionDao(),
                db.agentDao(), db.jobDao()
            )

            // Load stored PIN into engine if it's set
            secureStorage.getUpiPin()?.let { pin ->
                ussdEngine.setPin(pin)
                Timber.d("Loaded stored UPI PIN into engine via binder")
            }

            if (!apiServer.isRunning()) {
                apiServer.start()
            }

            // Start the background job executor (Phase 2)
            jobExecutor = JobExecutorService(db.jobDao(), ussdEngine).also { it.start() }
            Timber.i("JobExecutorService started")
        }
        fun getApiServer(): ApiServer? = if (::apiServer.isInitialized) apiServer else null
        fun getSecureStorage(): SecureStorage = secureStorage
        fun getCloudflaredTunnelUrl(): String? = if (::cloudflaredService.isInitialized) cloudflaredService.currentTunnelUrl else null
    }

    override fun onCreate() {
        super.onCreate()
        Timber.d("ApiServerService created")
        secureStorage = SecureStorage(this)
        
        // Setup internal context for the cloudflared service
        cloudflaredService = CloudflaredService(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        createNotificationChannel()
        val notification = buildNotification()
        startForeground(NOTIFICATION_ID, notification)
        
        // Automatically start the tunnel
        cloudflaredService.startTunnel(8099)
        
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onDestroy() {
        jobExecutor?.stop()
        if (::apiServer.isInitialized) {
            apiServer.stop()
        }
        cloudflaredService.stopTunnel()
        Timber.i("ApiServerService destroyed")
        super.onDestroy()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.notification_channel_name),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = getString(R.string.notification_channel_desc)
            }
            val manager = getSystemService(NotificationManager::class.java)
            manager?.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(): Notification {
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("USSDPay Server Running")
            .setContentText("Listening on 0.0.0.0:8099 and proxying to Cloudflare.")
            .setSmallIcon(android.R.drawable.ic_menu_send)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setOngoing(true)
            .build()
    }

    companion object {
        const val CHANNEL_ID = "ussdpay_server_channel"
        const val NOTIFICATION_ID = 9901
    }
}
