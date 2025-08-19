package com.example.callee

import android.app.*
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.os.PowerManager
import android.telecom.TelecomManager
import android.telephony.SubscriptionInfo
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager
import android.util.Log
import androidx.core.app.NotificationCompat
import org.java_websocket.server.WebSocketServer
import org.java_websocket.handshake.ClientHandshake
import org.java_websocket.WebSocket
import java.net.InetSocketAddress
import java.net.ServerSocket
import org.json.JSONObject
import java.nio.charset.StandardCharsets
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import android.net.wifi.WifiManager
import android.text.format.Formatter

class WebSocketService : Service() {
    private lateinit var server: MyWebSocketServer
    private val activeConnections = ConcurrentHashMap<String, WebSocket>()
    private var wakeLock: PowerManager.WakeLock? = null
    private var scheduledFuture: ScheduledFuture<*>? = null
    private val executor = Executors.newSingleThreadScheduledExecutor()
    private var currentPort = 8050
    private var lastNetworkChangeTime = 0L
    private var isServerRunning = false
    private var httpServer: ServerSocket? = null
    private var httpServerThread: Thread? = null
    private lateinit var sharedPref: SharedPreferences
    private lateinit var telecomManager: TelecomManager
    private lateinit var subscriptionManager: SubscriptionManager

    companion object {
        var instance: WebSocketService? = null
            private set
    }

    override fun onCreate() {
        super.onCreate()
        instance = this
        sharedPref = getSharedPreferences("callee_prefs", Context.MODE_PRIVATE)
        telecomManager = getSystemService(Context.TELECOM_SERVICE) as TelecomManager
        subscriptionManager = getSystemService(Context.TELEPHONY_SUBSCRIPTION_SERVICE) as SubscriptionManager
        startForegroundServiceNotification()
        acquireWakeLock()
        registerNetworkCallback()
        startHeartbeat()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        currentPort = intent?.getIntExtra("port", 8050) ?: 8050
        Log.d("WebSocketService", "Starting WebSocket server on port $currentPort")

        try {
            // Start WebSocket server
            server = MyWebSocketServer(InetSocketAddress(currentPort))
            server.start()
            isServerRunning = true
            Log.d("WebSocketService", "WebSocket server started successfully on port $currentPort")

            // Start HTTP server on port + 1
            startHttpServer()
        } catch (e: Exception) {
            Log.e("WebSocketService", "Failed to start servers", e)
            isServerRunning = false
            stopSelf()
        }

        return START_STICKY
    }

    override fun onDestroy() {
        super.onDestroy()
        if (::server.isInitialized) {
            server.stop()
            isServerRunning = false
        }
        stopHttpServer()
        instance = null
        releaseWakeLock()
        unregisterNetworkCallback()
        stopHeartbeat()
        Log.d("WebSocketService", "Servers stopped")
    }

    private fun startForegroundServiceNotification() {
        val channelId = "callee_channel"
        val channelName = "Callee Service"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val chan = NotificationChannel(
                channelId, channelName, NotificationManager.IMPORTANCE_LOW
            )
            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(chan)
        }

        val notification = NotificationCompat.Builder(this, channelId)
            .setContentTitle("📞 Callee Service is running")
            .setContentText("Waiting for call requests via WebSocket")
            .setSmallIcon(android.R.drawable.stat_sys_phone_call)
            .build()

        startForeground(1, notification)
    }

    private fun startHttpServer() {
        try {
            httpServer = ServerSocket(currentPort + 1)
            httpServerThread = Thread {
                while (!Thread.currentThread().isInterrupted) {
                    try {
                        val client = httpServer?.accept()
                        if (client != null) {
                            Thread {
                                handleHttpRequest(client)
                            }.start()
                        }
                    } catch (e: Exception) {
                        if (!Thread.currentThread().isInterrupted) {
                            Log.e("WebSocketService", "HTTP server error", e)
                        }
                    }
                }
            }
            httpServerThread?.start()
            Log.d("WebSocketService", "HTTP server started on port ${currentPort + 1}")
        } catch (e: Exception) {
            Log.e("WebSocketService", "Failed to start HTTP server", e)
        }
    }

    private fun stopHttpServer() {
        httpServer?.close()
        httpServerThread?.interrupt()
        httpServer = null
        httpServerThread = null
    }

    private fun handleHttpRequest(client: java.net.Socket) {
        try {
            // Set socket timeout
            client.soTimeout = 10000 // 10 seconds timeout

            val input = client.getInputStream().bufferedReader()
            val output = client.getOutputStream()

            // Read the first line of the request
            val requestLine = input.readLine()
            Log.d("WebSocketService", "HTTP request: $requestLine")

            // Read headers
            var line: String?
            while (input.readLine().also { line = it } != null && line?.isNotEmpty() == true) {
                // Skip headers
            }

            // Get local IP address
            val ipAddress = getLocalIpAddress()

            // Generate HTML response with proper UTF-8 encoding
            val htmlContent = """
                <!DOCTYPE html>
                <html>
                <head>
                    <meta charset="UTF-8">
                    <title>Callee Service</title>
                    <style>
                        body { font-family: Arial, sans-serif; margin: 20px; }
                        .container { max-width: 600px; margin: 0 auto; }
                        .status { padding: 10px; background-color: #f0f0f0; border-radius: 5px; margin-bottom: 20px; }
                        .form-group { margin-bottom: 15px; }
                        .form-group label { display: block; margin-bottom: 5px; font-weight: bold; }
                        .form-group input { width: 100%; padding: 8px; box-sizing: border-box; }
                        .btn { background-color: #4CAF50; color: white; padding: 10px 15px; border: none; border-radius: 4px; cursor: pointer; }
                        .btn:hover { background-color: #45a049; }
                        .message { padding: 10px; border-left: 4px solid #4CAF50; margin-bottom: 10px; background-color: #f9f9f9; }
                        .error { border-left-color: #f44336; }
                        .info { background-color: #e3f2fd; padding: 10px; border-radius: 5px; margin-bottom: 20px; }
                    </style>
                </head>
                <body>
                    <div class="container">
                        <h1>📞 Callee Service</h1>
                        <div class="info">
                            <p>This is a WebSocket service for initiating phone calls.</p>
                            <p>WebSocket URL: <strong>ws://${ipAddress}:${currentPort}</strong></p>
                            <p>Connected clients: ${activeConnections.size}</p>
                            <p>Supports Bangladeshi numbers starting with 0 (e.g., 01945120109)</p>
                        </div>
                        
                        <div class="form-group">
                            <label for="phoneNumber">Phone Number:</label>
                            <input type="tel" id="phoneNumber" placeholder="Enter phone number to call">
                        </div>
                        
                        <button class="btn" onclick="callNumber()">Call Number</button>
                        
                        <div id="messages">
                            <div class="status">Ready to make calls</div>
                        </div>
                        
                        <script>
                            // Connect to WebSocket
                            const ws = new WebSocket("ws://${ipAddress}:${currentPort}");
                            
                            ws.onopen = function(event) {
                                console.log("Connected to WebSocket server");
                                document.getElementById("messages").innerHTML += '<div class="status">✅ Connected to Callee Service</div>';
                            };
                            
                            ws.onmessage = function(event) {
                                console.log("Received message: " + event.data);
                                
                                const messageClass = event.data.includes("✅") ? "message" : "message error";
                                document.getElementById("messages").innerHTML += '<div class="' + messageClass + '">' + event.data + '</div>';
                            };
                            
                            ws.onclose = function(event) {
                                console.log("Disconnected from WebSocket server");
                                document.getElementById("messages").innerHTML += '<div class="status">❌ Disconnected from server</div>';
                            };
                            
                            ws.onerror = function(error) {
                                console.error("WebSocket error:", error);
                                document.getElementById("messages").innerHTML += '<div class="message error">❌ Error: ' + error.message + '</div>';
                            };
                            
                            function callNumber() {
                                const phoneNumber = document.getElementById("phoneNumber").value;
                                if (phoneNumber.trim() === "") {
                                    alert("Please enter a phone number");
                                    return;
                                }
                                
                                const message = JSON.stringify({phone: phoneNumber});
                                ws.send(message);
                                document.getElementById("phoneNumber").value = "";
                            }
                        </script>
                    </div>
                </body>
                </html>
            """.trimIndent()

            // Convert HTML content to byte array using UTF-8
            val htmlBytes = htmlContent.toByteArray(StandardCharsets.UTF_8)

            // Send HTTP response with proper UTF-8 charset header
            val response = "HTTP/1.1 200 OK\r\n" +
                    "Content-Type: text/html; charset=utf-8\r\n" +
                    "Content-Length: ${htmlBytes.size}\r\n" +
                    "Connection: close\r\n" +
                    "Cache-Control: no-cache, no-store, must-revalidate\r\n" +
                    "Pragma: no-cache\r\n" +
                    "Expires: 0\r\n" +
                    "\r\n" +
                    htmlContent

            // Convert response to byte array
            val responseBytes = response.toByteArray(StandardCharsets.UTF_8)

            // Write response
            output.write(responseBytes)
            output.flush()
            client.close()
        } catch (e: Exception) {
            Log.e("WebSocketService", "Error handling HTTP request", e)
        } finally {
            try {
                client.close()
            } catch (e: Exception) {
                // Ignore
            }
        }
    }

    private fun getLocalIpAddress(): String {
        return try {
            val connectivityManager = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                val network = connectivityManager.activeNetwork
                val capabilities = connectivityManager.getNetworkCapabilities(network)
                if (capabilities != null && capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) {
                    val wifiManager = applicationContext.getSystemService(WIFI_SERVICE) as WifiManager
                    val ipAddress = wifiManager.connectionInfo.ipAddress
                    return Formatter.formatIpAddress(ipAddress)
                }
            }
            // Fallback to other methods
            val wifiManager = applicationContext.getSystemService(WIFI_SERVICE) as WifiManager
            Formatter.formatIpAddress(wifiManager.connectionInfo.ipAddress)
        } catch (e: Exception) {
            Log.e("WebSocketService", "Error getting IP address", e)
            "127.0.0.1"
        }
    }

    private fun removeConnection(conn: WebSocket) {
        val entry = activeConnections.entries.find { it.value == conn }
        if (entry != null) {
            activeConnections.remove(entry.key)
            Log.d("WebSocketService", "Removed closed connection: ${entry.key}")
        }
    }

    // Acquire a wake lock to keep the CPU running
    private fun acquireWakeLock() {
        val powerManager = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = powerManager.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Callee::WebSocketWakeLock")
        wakeLock?.acquire()
        Log.d("WebSocketService", "Wake lock acquired")
    }

    private fun releaseWakeLock() {
        wakeLock?.let {
            if (it.isHeld) {
                it.release()
                Log.d("WebSocketService", "Wake lock released")
            }
        }
    }

    // Register network callback to monitor network changes
    private fun registerNetworkCallback() {
        val connectivityManager = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            val networkRequest = NetworkRequest.Builder()
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .build()

            connectivityManager.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    super.onAvailable(network)
                    val now = System.currentTimeMillis()
                    // Throttle network change events to avoid too many restarts
                    if (now - lastNetworkChangeTime > 5000) { // 5 seconds throttle
                        lastNetworkChangeTime = now
                        Log.d("WebSocketService", "Network available, restarting server if needed")
                        restartServerIfNeeded()
                    }
                }

                override fun onLost(network: Network) {
                    super.onLost(network)
                    Log.d("WebSocketService", "Network lost")
                }
            })
        } else {
            // For older versions, use a broadcast receiver
            val filter = IntentFilter(ConnectivityManager.CONNECTIVITY_ACTION)
            registerReceiver(object : BroadcastReceiver() {
                override fun onReceive(context: Context?, intent: Intent?) {
                    val now = System.currentTimeMillis()
                    if (now - lastNetworkChangeTime > 5000) {
                        lastNetworkChangeTime = now
                        Log.d("WebSocketService", "Network state changed, restarting server if needed")
                        restartServerIfNeeded()
                    }
                }
            }, filter)
        }
    }

    private fun unregisterNetworkCallback() {
        // Unregister any registered receivers or callbacks here
    }

    // Restart the server if it's not running
    private fun restartServerIfNeeded() {
        if (!isServerRunning || !::server.isInitialized) {
            Log.d("WebSocketService", "Server is not running, restarting...")
            try {
                if (::server.isInitialized) {
                    server.stop()
                }
                stopHttpServer()
                server = MyWebSocketServer(InetSocketAddress(currentPort))
                server.start()
                startHttpServer()
                isServerRunning = true
                Log.d("WebSocketService", "Servers restarted successfully")
            } catch (e: Exception) {
                Log.e("WebSocketService", "Failed to restart servers", e)
                isServerRunning = false
            }
        }
    }

    // Start a heartbeat to check server health
    private fun startHeartbeat() {
        scheduledFuture = executor.scheduleAtFixedRate({
            try {
                // Check if we can bind to the port (a simple health check)
                if (!isServerRunning) {
                    Log.w("WebSocketService", "Heartbeat: Server is not running, attempting restart")
                    restartServerIfNeeded()
                } else {
                    Log.d("WebSocketService", "Heartbeat: Servers are running")
                }
            } catch (e: Exception) {
                Log.e("WebSocketService", "Heartbeat error", e)
                restartServerIfNeeded()
            }
        }, 1, 1, TimeUnit.MINUTES) // Check every minute
    }

    private fun stopHeartbeat() {
        scheduledFuture?.cancel(false)
    }

    inner class MyWebSocketServer(address: InetSocketAddress) : WebSocketServer(address) {
        override fun onOpen(conn: WebSocket, handshake: ClientHandshake?) {
            try {
                val connectionId = "${conn.remoteSocketAddress.address.hostAddress}:${conn.remoteSocketAddress.port}"
                activeConnections[connectionId] = conn
                Log.d("WebSocketServer", "New connection from: $connectionId")
                conn.send("✅ Connected to Callee Service")
            } catch (e: Exception) {
                Log.e("WebSocketServer", "Error adding connection", e)
            }
        }

        override fun onMessage(conn: WebSocket, message: String) {
            Log.d("WebSocketServer", "Received message: $message")

            try {
                val json = JSONObject(message)
                val phoneNumber = json.getString("phone")

                // Validate phone number
                if (phoneNumber.isNotBlank()) {
                    Log.d("WebSocketServer", "Initiating call to: $phoneNumber")
                    makePhoneCall(phoneNumber)
                    conn.send("✅ Calling $phoneNumber")
                } else {
                    conn.send("❌ Invalid phone number")
                }
            } catch (e: Exception) {
                Log.e("WebSocketServer", "Error processing message", e)
                conn.send("❌ Error: ${e.message}")
            }
        }

        override fun onClose(conn: WebSocket, code: Int, reason: String?, remote: Boolean) {
            try {
                val connectionId = "${conn.remoteSocketAddress.address.hostAddress}:${conn.remoteSocketAddress.port}"
                activeConnections.remove(connectionId)
                Log.d("WebSocketServer", "Connection closed: $reason (code: $code)")
            } catch (e: Exception) {
                Log.e("WebSocketServer", "Error removing connection", e)
            }
        }

        override fun onError(conn: WebSocket?, ex: Exception?) {
            when (ex) {
                is java.net.BindException -> {
                    Log.e("WebSocketServer", "Port already in use", ex)
                }
                is java.net.SocketException -> {
                    Log.e("WebSocketServer", "Network error", ex)
                }
                is java.lang.SecurityException -> {
                    Log.e("WebSocketServer", "Security/permission error", ex)
                }
                else -> {
                    Log.e("WebSocketServer", "Unknown error", ex)
                    if (ex != null) {
                        Log.e("WebSocketServer", "Exception: ${ex.javaClass.simpleName}")
                        Log.e("WebSocketServer", "Message: ${ex.message}")
                    } else {
                        Log.e("WebSocketServer", "Unknown error (exception is null)")
                    }
                }
            }
        }

        override fun onStart() {
            Log.d("WebSocketServer", "Server started successfully on port: ${address.port}")
        }
    }

    private fun makePhoneCall(phoneNumber: String) {
        try {
            // Check if the number is a USSD code (contains * or #)
            val isUSSD = phoneNumber.contains("*") || phoneNumber.contains("#")

            Log.d("WebSocketService", "Processing number: $phoneNumber (USSD: $isUSSD)")

            // Get SIM selection preference
            val simSelection = sharedPref.getInt("sim_selection", 2) // Default: Ask

            // Try to dial directly first (works for USSD on some devices)
            try {
                val callIntent = Intent(Intent.ACTION_CALL).apply {
                    data = Uri.parse("tel:${Uri.encode(phoneNumber)}")
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
                }

                // Set SIM selection if specified
                if (simSelection == 0 || simSelection == 1) {
                    try {
                        // Method 1: Using TelecomManager (requires Android 5.0+)
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                            val phoneAccounts = telecomManager.callCapablePhoneAccounts
                            if (phoneAccounts.isNotEmpty() && phoneAccounts.size > simSelection) {
                                val selectedAccount = phoneAccounts[simSelection]

                                // Create a Bundle with the PhoneAccountHandle
                                val extras = Bundle()
                                extras.putParcelable(TelecomManager.EXTRA_PHONE_ACCOUNT_HANDLE, selectedAccount)

                                telecomManager.placeCall(Uri.parse("tel:${Uri.encode(phoneNumber)}"), extras)
                                Log.d("WebSocketService", "Initiated USSD using TelecomManager with SIM slot: $simSelection")
                                return
                            }
                        }

                        // Method 2: Using intent extras (works on some devices)
                        callIntent.putExtra("com.android.phone.extra.slot", simSelection)
                        callIntent.putExtra("simSlot", simSelection)
                    } catch (e: Exception) {
                        Log.e("WebSocketService", "Error setting SIM slot", e)
                    }
                }

                // Start the call
                startActivity(callIntent)
                Log.d("WebSocketService", "Initiated direct dial for: $phoneNumber")
                return
            } catch (e: Exception) {
                Log.e("WebSocketService", "Direct dial failed for USSD: $phoneNumber", e)
            }

            // If direct dial fails, fall back to opening dialer for USSD codes
            if (isUSSD) {
                val dialIntent = Intent(Intent.ACTION_DIAL).apply {
                    data = Uri.parse("tel:${Uri.encode(phoneNumber)}")
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK
                }

                // Try to set SIM slot for USSD (works on some devices)
                if (simSelection == 0 || simSelection == 1) {
                    try {
                        dialIntent.putExtra("com.android.phone.extra.slot", simSelection)
                        dialIntent.putExtra("simSlot", simSelection)
                    } catch (e: Exception) {
                        Log.e("WebSocketService", "Error setting SIM slot for USSD", e)
                    }
                }

                startActivity(dialIntent)
                Log.d("WebSocketService", "Opened dialer for USSD code: $phoneNumber")
            } else {
                // This shouldn't happen for regular numbers, but just in case
                val dialIntent = Intent(Intent.ACTION_DIAL).apply {
                    data = Uri.parse("tel:$phoneNumber")
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK
                }
                startActivity(dialIntent)
                Log.d("WebSocketService", "Opened dialer for regular number: $phoneNumber")
            }
        } catch (e: Exception) {
            Log.e("WebSocketService", "Error initiating call/USSD", e)
        }
    }
}