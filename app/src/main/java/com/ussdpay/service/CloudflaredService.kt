package com.ussdpay.service

import android.content.Context
import kotlinx.coroutines.*
import timber.log.Timber
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Class to manage the Cloudflared binary on Android.
 * Downloads the binary (offline-first meaning once downloaded it stays)
 * and executes it via ProcessBuilder to create a Quick Tunnel.
 */
class CloudflaredService(private val context: Context) {

    private val scope = CoroutineScope(Dispatchers.IO + Job())
    private var process: Process? = null
    
    // State
    private var isDownloading = AtomicBoolean(false)
    private var isRunning = AtomicBoolean(false)
    var currentTunnelUrl: String? = null
        private set

    // URLs
    // Using the official cloudflare release for android arm64 to fix DNS resolution issues
    private val arm64Url = "https://github.com/cloudflare/cloudflared/releases/latest/download/cloudflared-android-arm64"
    
    fun shutdown() {
        stopTunnel()
        scope.cancel()
    }

    private fun getBinaryFile(): File {
        return File(context.filesDir, "cloudflared")
    }

    /**
     * Starts the tunnel. If binary is missing, downloads it first.
     */
    fun startTunnel(localPort: Int = 8099) {
        if (isRunning.get() || isDownloading.get()) return

        val binary = getBinaryFile()
        if (!binary.exists()) {
            downloadAndStart(binary, localPort)
        } else {
            executeTunnel(binary, localPort)
        }
    }

    fun stopTunnel() {
        Timber.i("Stopping Cloudflared tunnel")
        process?.destroy()
        process = null
        isRunning.set(false)
        currentTunnelUrl = null
    }

    private fun downloadAndStart(binary: File, localPort: Int) {
        isDownloading.set(true)
        Timber.i("Downloading cloudflared binary to ${binary.absolutePath}")

        scope.launch {
            try {
                val url = URL(arm64Url)
                val connection = url.openConnection() as HttpURLConnection
                connection.requestMethod = "GET"
                connection.connect()

                if (connection.responseCode != HttpURLConnection.HTTP_OK) {
                    throw Exception("Server returned HTTP ${connection.responseCode} ${connection.responseMessage}")
                }

                connection.inputStream.use { input ->
                    binary.outputStream().use { output ->
                        input.copyTo(output)
                    }
                }

                Timber.i("Download complete. Setting executable permissions.")
                binary.setExecutable(true, false)

                isDownloading.set(false)
                executeTunnel(binary, localPort)

            } catch (e: Exception) {
                isDownloading.set(false)
                Timber.e(e, "Failed to download cloudflared")
            }
        }
    }

    private var proxySocket: java.net.ServerSocket? = null

    private fun startTinyProxy(): Int {
        proxySocket = java.net.ServerSocket(0)
        val port = proxySocket!!.localPort
        Timber.i("Started TinyProxy on port $port")
        scope.launch(Dispatchers.IO) {
            try {
                while (isActive) {
                    val client = proxySocket?.accept() ?: break
                    launch(Dispatchers.IO) { handleProxyClient(client) }
                }
            } catch (e: Exception) {
                Timber.e("TinyProxy stopped")
            }
        }
        return port
    }

    private fun handleProxyClient(client: java.net.Socket) {
        try {
            val input = client.getInputStream()
            val output = client.getOutputStream()
            
            // Read CONNECT request manually
            val headerBuilder = StringBuilder()
            var state = 0
            while (true) {
                val b = input.read()
                if (b == -1) return
                val c = b.toChar()
                headerBuilder.append(c)
                if (state == 0 && c == '\r') state = 1
                else if (state == 1 && c == '\n') state = 2
                else if (state == 2 && c == '\r') state = 3
                else if (state == 3 && c == '\n') break
                else state = 0
            }
            
            val requestLine = headerBuilder.toString().split("\\r?\\n".toRegex())[0]
            if (requestLine.startsWith("CONNECT")) {
                val hostPort = requestLine.split(" ")[1].split(":")
                val host = hostPort[0]
                val port = hostPort.getOrNull(1)?.toIntOrNull() ?: 443
                
                Timber.d("TinyProxy: Connecting to $host:$port")
                val server = java.net.Socket(host, port)
                output.write("HTTP/1.1 200 Connection Established\r\n\r\n".toByteArray())
                output.flush()
                
                val job1 = scope.launch(Dispatchers.IO) {
                    try { input.copyTo(server.getOutputStream()) } catch (e: Exception) {}
                    try { client.close() } catch (e: Exception) {}
                }
                val job2 = scope.launch(Dispatchers.IO) {
                    try { server.getInputStream().copyTo(output) } catch (e: Exception) {}
                    try { server.close() } catch (e: Exception) {}
                }
            } else {
                client.close()
            }
        } catch (e: Exception) {
            // Ignore proxy errors
            try { client.close() } catch (e: Exception) {}
        }
    }

    private fun executeTunnel(binary: File, localPort: Int) {
        if (!binary.canExecute()) {
            binary.setExecutable(true, false)
        }

        val proxyPort = startTinyProxy()

        scope.launch {
            try {
                isRunning.set(true)
                Timber.i("Starting cloudflared process: ${binary.absolutePath} tunnel --url http://127.0.0.1:$localPort")
                
                val pb = ProcessBuilder(
                    binary.absolutePath, 
                    "tunnel", 
                    "--url", "http://127.0.0.1:$localPort",
                    "--protocol", "http2" // Force http2 so it uses the proxy
                )
                pb.environment()["https_proxy"] = "http://127.0.0.1:$proxyPort"
                pb.directory(context.filesDir)
                pb.redirectErrorStream(true) // merge stderr and stdout
                
                process = pb.start()

                process?.inputStream?.bufferedReader()?.useLines { lines ->
                    lines.forEach { line ->
                        Timber.d("[Cloudflared] $line")
                        
                        // Parse trycloudflare.com URL from output
                        if (line.contains("trycloudflare.com") && !line.contains("Visit it at")) {
                            val urlRegex = "https://[a-zA-Z0-9-]+\\.trycloudflare\\.com".toRegex()
                            val match = urlRegex.find(line)
                            if (match != null) {
                                currentTunnelUrl = match.value
                                Timber.i("🔥 Cloudflared Tunnel Established: $currentTunnelUrl")
                            }
                        }
                    }
                }
                
                Timber.w("Cloudflared process ended with exit code ${process?.waitFor()}")
            } catch (e: Exception) {
                Timber.e(e, "Cloudflared execution failed")
            } finally {
                isRunning.set(false)
                currentTunnelUrl = null
                proxySocket?.close()
            }
        }
    }
}
