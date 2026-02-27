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

    private val binder = ApiServerBinder()

    inner class ApiServerBinder : Binder() {
        fun getService(): ApiServerService = this@ApiServerService
        fun setEngine(engine: UssdPayEngine) {
            ussdEngine = engine
            apiServer = ApiServer(ussdEngine, secureStorage)
            
            // Load stored PIN into engine if it's set
            secureStorage.getUpiPin()?.let { pin ->
                ussdEngine.setPin(pin)
                Timber.d("Loaded stored UPI PIN into engine via binder")
            }

            if (!apiServer.isRunning()) {
                apiServer.start()
            }
        }
        fun getApiServer(): ApiServer? = if (::apiServer.isInitialized) apiServer else null
        fun getSecureStorage(): SecureStorage = secureStorage
    }

    override fun onCreate() {
        super.onCreate()
        Timber.d("ApiServerService created")
        secureStorage = SecureStorage(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        createNotificationChannel()
        val notification = buildNotification()
        startForeground(NOTIFICATION_ID, notification)
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onDestroy() {
        if (::apiServer.isInitialized) {
            apiServer.stop()
        }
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
            .setContentTitle("USSDPay")
            .setContentText(getString(R.string.server_running))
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
