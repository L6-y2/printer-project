package com.omarkamal.laserjetbridge.client

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import com.omarkamal.laserjetbridge.model.PrintOptions
import com.omarkamal.laserjetbridge.server.PrintServerService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import kotlin.coroutines.resume

data class ServerStatusResult(
    val ok: Boolean,
    val printerConnected: Boolean = false,
    val printerLabel: String = "",
    val message: String = ""
)

object WifiPrintClient {

    suspend fun checkStatus(ip: String, port: Int = PrintServerService.PORT): ServerStatusResult =
        withContext(Dispatchers.IO) {
            try {
                val url = URL("http://$ip:$port/status")
                val conn = (url.openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 4000
                    readTimeout = 4000
                }
                val code = conn.responseCode
                val body = (if (code in 200..299) conn.inputStream else conn.errorStream)
                    ?.bufferedReader()?.readText().orEmpty()
                conn.disconnect()

                if (code == 200) {
                    val obj = JSONObject(body)
                    ServerStatusResult(
                        ok = true,
                        printerConnected = obj.optBoolean("printerConnected", false),
                        printerLabel = obj.optString("printerLabel", "HP LaserJet 1010"),
                        message = if (obj.optBoolean("printerConnected")) "متصل وجاهز للطباعة" else "الخادم متصل لكن الطابعة غير موصلة بالـ OTG"
                    )
                } else {
                    ServerStatusResult(ok = false, message = "رد غير متوقع ($code)")
                }
            } catch (e: Exception) {
                ServerStatusResult(ok = false, message = "تعذر الاتصال: ${e.message}")
            }
        }

    suspend fun sendPrintJob(
        ip: String,
        port: Int = PrintServerService.PORT,
        pin: String,
        fileType: String,
        options: PrintOptions,
        fileBytes: ByteArray
    ): Result<Int> = withContext(Dispatchers.IO) {
        try {
            val url = URL("http://$ip:$port/print")
            val conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                connectTimeout = 8000
                readTimeout = 120000
                setFixedLengthStreamingMode(fileBytes.size)
                setRequestProperty("X-Pin", pin)
                setRequestProperty("X-File-Type", fileType)
                setRequestProperty("X-Options", options.toJson())
                setRequestProperty("Content-Type", "application/octet-stream")
            }

            conn.outputStream.use { out ->
                out.write(fileBytes)
                out.flush()
            }

            val code = conn.responseCode
            val stream: InputStream? = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.bufferedReader()?.readText().orEmpty()
            conn.disconnect()

            if (code == 200) {
                val pages = JSONObject(body).optInt("pages", 1)
                Result.success(pages)
            } else {
                val err = runCatching { JSONObject(body).optString("error") }.getOrNull()
                    ?.takeIf { it.isNotBlank() } ?: "خطأ رقم $code"
                Result.failure(Exception(err))
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun discoverServerIp(context: Context): String? = withTimeoutOrNull(4500L) {
        suspendCancellableCoroutine { cont ->
            val nsd = context.getSystemService(Context.NSD_SERVICE) as NsdManager
            var finished = false
            var discoveryListener: NsdManager.DiscoveryListener? = null

            fun finish(ip: String?) {
                if (!finished) {
                    finished = true
                    try {
                        discoveryListener?.let { nsd.stopServiceDiscovery(it) }
                    } catch (_: Exception) {
                    }
                    if (cont.isActive) cont.resume(ip)
                }
            }

            val listener = object : NsdManager.DiscoveryListener {
                override fun onDiscoveryStarted(regType: String) {}
                override fun onServiceFound(service: NsdServiceInfo) {
                    if (service.serviceType.contains("laserjet")) {
                        nsd.resolveService(service, object : NsdManager.ResolveListener {
                            override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {}
                            override fun onServiceResolved(serviceInfo: NsdServiceInfo) {
                                val host = serviceInfo.host?.hostAddress
                                if (!host.isNullOrBlank()) finish(host)
                            }
                        })
                    }
                }
                override fun onServiceLost(service: NsdServiceInfo) {}
                override fun onDiscoveryStopped(serviceType: String) {}
                override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) { finish(null) }
                override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}
            }
            discoveryListener = listener
            nsd.discoverServices(PrintServerService.SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, listener)

            cont.invokeOnCancellation {
                try {
                    nsd.stopServiceDiscovery(listener)
                } catch (_: Exception) {
                }
            }
        }
    }
}
