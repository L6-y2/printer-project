package com.omarkamal.laserjetbridge.server

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import com.omarkamal.laserjetbridge.MainActivity
import com.omarkamal.laserjetbridge.R
import com.omarkamal.laserjetbridge.model.PrintOptions
import com.omarkamal.laserjetbridge.pcl.DocumentRenderer
import com.omarkamal.laserjetbridge.usb.UsbPrinterManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket

data class ServerState(
    val running: Boolean = false,
    val ipAddress: String = "0.0.0.0",
    val port: Int = 9191,
    val printerConnected: Boolean = false,
    val printerLabel: String = "غير متصلة",
    val jobsPrinted: Int = 0,
    val lastMessage: String = "الخادم متوقف"
)

class PrintServerService : Service() {

    companion object {
        const val PORT = 9191
        const val SERVICE_TYPE = "_laserjet._tcp."
        const val SERVICE_NAME = "LaserJetBridge-Omar"
        const val ACTION_START = "com.omarkamal.laserjetbridge.START_SERVER"
        const val ACTION_STOP = "com.omarkamal.laserjetbridge.STOP_SERVER"
        const val ACTION_REFRESH_USB = "com.omarkamal.laserjetbridge.REFRESH_USB"
        const val ACTION_TEST_PAGE = "com.omarkamal.laserjetbridge.TEST_PAGE"
        const val EXTRA_PIN = "pin"

        private const val CHANNEL_ID = "laserjet_server_channel"
        private const val NOTIF_ID = 1010

        private val _state = MutableStateFlow(ServerState())
        val state: StateFlow<ServerState> = _state.asStateFlow()
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var usbManager: UsbPrinterManager
    private var serverSocket: ServerSocket? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var nsdManager: NsdManager? = null
    private var nsdListener: NsdManager.RegistrationListener? = null
    private var currentPin: String = "1234"

    override fun onCreate() {
        super.onCreate()
        usbManager = UsbPrinterManager(this)
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_REFRESH_USB -> {
                refreshUsbStatus()
                return START_STICKY
            }
            ACTION_TEST_PAGE -> {
                scope.launch { printTestPage() }
                return START_STICKY
            }
            else -> {
                intent?.getStringExtra(EXTRA_PIN)?.takeIf { it.isNotBlank() }?.let {
                    currentPin = it
                }
                startServerForeground()
            }
        }
        return START_STICKY
    }

    private fun startServerForeground() {
        val notif = buildNotification("خادم الطباعة يعمل على ${getLocalIpAddress()}:$PORT")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        } else {
            startForeground(NOTIF_ID, notif)
        }

        if (_state.value.running) {
            refreshUsbStatus()
            return
        }

        acquireLocks()
        refreshUsbStatus()

        val ip = getLocalIpAddress()
        _state.value = _state.value.copy(
            running = true,
            ipAddress = ip,
            port = PORT,
            lastMessage = "الخادم جاهز على $ip:$PORT"
        )

        registerNsdService()

        scope.launch {
            try {
                val ss = ServerSocket(PORT)
                serverSocket = ss
                while (!ss.isClosed) {
                    val client = ss.accept()
                    scope.launch { handleClient(client) }
                }
            } catch (e: Exception) {
                if (_state.value.running) {
                    _state.value = _state.value.copy(
                        running = false,
                        lastMessage = "توقف الخادم: ${e.message}"
                    )
                }
            }
        }
    }

    private fun handleClient(socket: Socket) {
        socket.use { s ->
            s.soTimeout = 30000
            val input = BufferedInputStream(s.getInputStream())
            val output = s.getOutputStream()

            val headerBlock = readHeaders(input) ?: return
            val lines = headerBlock.split("\r\n")
            val requestLine = lines.firstOrNull() ?: return
            val parts = requestLine.split(" ")
            val method = parts.getOrNull(0) ?: return
            val path = parts.getOrNull(1) ?: "/"

            val headers = mutableMapOf<String, String>()
            for (i in 1 until lines.size) {
                val idx = lines[i].indexOf(':')
                if (idx > 0) {
                    val key = lines[i].substring(0, idx).trim().lowercase()
                    val value = lines[i].substring(idx + 1).trim()
                    headers[key] = value
                }
            }

            if (method == "GET" && path == "/status") {
                refreshUsbStatus()
                val st = _state.value
                val json = JSONObject().apply {
                    put("app", "LaserJetBridge")
                    put("printerConnected", st.printerConnected)
                    put("printerLabel", st.printerLabel)
                    put("jobsPrinted", st.jobsPrinted)
                }.toString()
                writeHttpResponse(output, 200, "OK", json)
                return
            }

            if (method == "POST" && path == "/print") {
                val pin = headers["x-pin"] ?: ""
                if (pin != currentPin) {
                    writeHttpResponse(output, 401, "Unauthorized", """{"error":"الرمز السري غير صحيح"}""")
                    _state.value = _state.value.copy(lastMessage = "محاولة طباعة مرفوضة (رمز خاطئ)")
                    return
                }

                val device = usbManager.findPrinterDevice()
                if (device == null) {
                    refreshUsbStatus()
                    writeHttpResponse(output, 503, "Service Unavailable", """{"error":"الطابعة غير متصلة بـ OTG"}""")
                    return
                }
                if (!usbManager.hasPermission(device)) {
                    usbManager.requestPermission(device)
                    writeHttpResponse(output, 503, "Service Unavailable", """{"error":"يرجى الموافقة على صلاحية USB في الموبايل القديم"}""")
                    return
                }

                val contentLength = headers["content-length"]?.toIntOrNull() ?: 0
                if (contentLength <= 0 || contentLength > 50 * 1024 * 1024) {
                    writeHttpResponse(output, 400, "Bad Request", """{"error":"حجم الملف غير صالح"}""")
                    return
                }

                val fileType = headers["x-file-type"] ?: "pdf"
                val options = PrintOptions.fromJson(headers["x-options"])
                val isPdf = fileType.equals("pdf", ignoreCase = true)
                val tempFile = File.createTempFile("print_job_", if (isPdf) ".pdf" else ".img", cacheDir)

                try {
                    FileOutputStream(tempFile).use { fos ->
                        copyExact(input, fos, contentLength)
                    }

                    _state.value = _state.value.copy(lastMessage = "جاري معالجة وطباعة ملف (${if (isPdf) "PDF" else "صورة"})...")

                    val pages = DocumentRenderer.renderToPcl5Stream(tempFile, isPdf, options) { chunk ->
                        usbManager.sendRawData(device, chunk)
                    }

                    val newCount = _state.value.jobsPrinted + 1
                    _state.value = _state.value.copy(
                        jobsPrinted = newCount,
                        lastMessage = "تمت طباعة $pages صفحة بنجاح (الإجمالي: $newCount)"
                    )
                    updateNotification("تمت طباعة $pages صفحة | الإجمالي: $newCount")
                    writeHttpResponse(output, 200, "OK", """{"status":"ok","pages":$pages}""")
                } catch (e: Exception) {
                    _state.value = _state.value.copy(lastMessage = "خطأ أثناء الطباعة: ${e.message}")
                    writeHttpResponse(output, 500, "Internal Server Error", JSONObject().apply {
                        put("error", e.message ?: "فشلت الطباعة")
                    }.toString())
                } finally {
                    tempFile.delete()
                }
                return
            }

            writeHttpResponse(output, 404, "Not Found", """{"error":"Not found"}""")
        }
    }

    private fun printTestPage() {
        val device = usbManager.findPrinterDevice()
        if (device == null) {
            _state.value = _state.value.copy(printerConnected = false, printerLabel = "غير متصلة", lastMessage = "وصل الطابعة بالـ OTG أولاً")
            return
        }
        if (!usbManager.hasPermission(device)) {
            usbManager.requestPermission(device)
            _state.value = _state.value.copy(lastMessage = "اضغط موافقة على إذن USB ثم أعد المحاولة")
            return
        }
        try {
            val st = _state.value
            val pcl = DocumentRenderer.buildTestPagePcl5(st.ipAddress, st.port)
            usbManager.sendRawData(device, pcl)
            val newCount = st.jobsPrinted + 1
            _state.value = st.copy(jobsPrinted = newCount, lastMessage = "تمت طباعة صفحة الاختبار بنجاح")
        } catch (e: Exception) {
            _state.value = _state.value.copy(lastMessage = "فشل اختبار الطباعة: ${e.message}")
        }
    }

    private fun refreshUsbStatus() {
        val device = usbManager.findPrinterDevice()
        if (device != null) {
            val perm = usbManager.hasPermission(device)
            if (!perm) usbManager.requestPermission(device)
            _state.value = _state.value.copy(
                printerConnected = perm,
                printerLabel = usbManager.getDeviceLabel(device) + if (perm) "" else " (بانتظار الإذن)"
            )
        } else {
            _state.value = _state.value.copy(
                printerConnected = false,
                printerLabel = "غير متصلة بـ OTG"
            )
        }
    }

    private fun readHeaders(input: InputStream): String? {
        val buf = ByteArrayOutputStream()
        var prev1 = 0
        var prev2 = 0
        var prev3 = 0
        while (true) {
            val b = input.read()
            if (b == -1) return null
            buf.write(b)
            if (prev3 == '\r'.code && prev2 == '\n'.code && prev1 == '\r'.code && b == '\n'.code) {
                return buf.toString(Charsets.UTF_8.name())
            }
            if (buf.size() > 32768) return null
            prev3 = prev2
            prev2 = prev1
            prev1 = b
        }
    }

    private fun copyExact(input: InputStream, output: FileOutputStream, totalBytes: Int) {
        val buffer = ByteArray(16384)
        var remaining = totalBytes
        while (remaining > 0) {
            val read = input.read(buffer, 0, minOf(buffer.size, remaining))
            if (read == -1) throw IllegalStateException("انقطع الاتصال قبل اكتمال الملف")
            output.write(buffer, 0, read)
            remaining -= read
        }
    }

    private fun writeHttpResponse(out: java.io.OutputStream, code: Int, reason: String, body: String) {
        val bodyBytes = body.toByteArray(Charsets.UTF_8)
        val headers = "HTTP/1.1 $code $reason\r\n" +
            "Content-Type: application/json; charset=utf-8\r\n" +
            "Content-Length: ${bodyBytes.size}\r\n" +
            "Connection: close\r\n\r\n"
        out.write(headers.toByteArray(Charsets.US_ASCII))
        out.write(bodyBytes)
        out.flush()
    }

    private fun getLocalIpAddress(): String {
        try {
            val interfaces = NetworkInterface.getNetworkInterfaces()
            for (intf in interfaces) {
                if (!intf.isUp || intf.isLoopback) continue
                for (addr in intf.inetAddresses) {
                    if (addr is Inet4Address && !addr.isLoopbackAddress) {
                        return addr.hostAddress ?: continue
                    }
                }
            }
        } catch (_: Exception) {
        }
        return "0.0.0.0"
    }

    private fun registerNsdService() {
        try {
            nsdManager = getSystemService(Context.NSD_SERVICE) as NsdManager
            val info = NsdServiceInfo().apply {
                serviceName = SERVICE_NAME
                serviceType = SERVICE_TYPE
                port = PORT
            }
            val listener = object : NsdManager.RegistrationListener {
                override fun onServiceRegistered(serviceInfo: NsdServiceInfo) {}
                override fun onRegistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {}
                override fun onServiceUnregistered(serviceInfo: NsdServiceInfo) {}
                override fun onUnregistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {}
            }
            nsdListener = listener
            nsdManager?.registerService(info, NsdManager.PROTOCOL_DNS_SD, listener)
        } catch (_: Exception) {
        }
    }

    private fun acquireLocks() {
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "LaserJetBridge::ServerWakeLock").apply {
            acquire()
        }
        val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        wifiLock = wm.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "LaserJetBridge::WifiLock").apply {
            acquire()
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "خادم طباعة LaserJet",
                NotificationManager.IMPORTANCE_LOW
            )
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(text: String): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("LaserJet Bridge — الخادم نشط")
            .setContentText(text)
            .setSmallIcon(R.drawable.ic_printer)
            .setContentIntent(openIntent)
            .setOngoing(true)
            .build()
    }

    private fun updateNotification(text: String) {
        val nm = getSystemService(NotificationManager::class.java)
        nm.notify(NOTIF_ID, buildNotification(text))
    }

    override fun onDestroy() {
        super.onDestroy()
        try {
            serverSocket?.close()
        } catch (_: Exception) {
        }
        try {
            nsdListener?.let { nsdManager?.unregisterService(it) }
        } catch (_: Exception) {
        }
        try {
            if (wakeLock?.isHeld == true) wakeLock?.release()
            if (wifiLock?.isHeld == true) wifiLock?.release()
        } catch (_: Exception) {
        }
        scope.cancel()
        _state.value = ServerState(running = false, lastMessage = "الخادم متوقف")
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
