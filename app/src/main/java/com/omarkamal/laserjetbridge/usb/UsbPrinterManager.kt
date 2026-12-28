package com.omarkamal.laserjetbridge.usb

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import android.os.Build

data class UsbDiagnosticReport(
    val deviceFound: Boolean,
    val hasPermission: Boolean,
    val deviceSummary: String,
    val ieee1284Id: String?,
    val portStatusText: String,
    val readyToPrint: Boolean
)

class UsbPrinterManager(private val context: Context) {

    companion object {
        const val ACTION_USB_PERMISSION = "com.omarkamal.laserjetbridge.USB_PERMISSION"
        private const val HP_VENDOR_ID = 0x03F0
        private const val HP_1010_PRODUCT_ID = 0x0C17
        private const val CHUNK_SIZE = 16384
        private const val TRANSFER_TIMEOUT_MS = 10000
    }

    private val usbManager = context.getSystemService(Context.USB_SERVICE) as UsbManager

    fun findPrinterDevice(): UsbDevice? {
        val devices = usbManager.deviceList.values
        devices.firstOrNull { it.vendorId == HP_VENDOR_ID && it.productId == HP_1010_PRODUCT_ID }?.let {
            return it
        }
        return devices.firstOrNull { device ->
            (0 until device.interfaceCount).any { idx ->
                device.getInterface(idx).interfaceClass == UsbConstants.USB_CLASS_PRINTER
            }
        }
    }

    fun hasPermission(device: UsbDevice): Boolean = usbManager.hasPermission(device)

    fun requestPermission(device: UsbDevice) {
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        } else {
            PendingIntent.FLAG_UPDATE_CURRENT
        }
        val intent = PendingIntent.getBroadcast(context, 0, Intent(ACTION_USB_PERMISSION), flags)
        usbManager.requestPermission(device, intent)
    }

    fun getDeviceLabel(device: UsbDevice): String {
        val name = device.productName?.takeIf { it.isNotBlank() } ?: "USB Printer"
        return "$name (${String.format("0x%04X:0x%04X", device.vendorId, device.productId)})"
    }

    /**
     * Queries the printer directly via USB control transfers (IEEE 1284 Device ID & Port Status)
     * to verify physical connection, USB driver/interface binding, and readiness.
     */
    fun runDiagnostics(): UsbDiagnosticReport {
        val allCount = usbManager.deviceList.size
        val device = findPrinterDevice()
            ?: return UsbDiagnosticReport(
                deviceFound = false,
                hasPermission = false,
                deviceSummary = if (allCount == 0) {
                    "لا يوجد أي جهاز USB متصل عبر OTG (تأكد من تفعيل OTG في إعدادات الهاتف)"
                } else {
                    "يوجد $allCount جهاز USB متصل لكن لا توجد طابعة (Class 7)"
                },
                ieee1284Id = null,
                portStatusText = "غير متصل",
                readyToPrint = false
            )

        val perm = hasPermission(device)
        if (!perm) {
            requestPermission(device)
            return UsbDiagnosticReport(
                deviceFound = true,
                hasPermission = false,
                deviceSummary = "${getDeviceLabel(device)} — بانتظار موافقة إذن USB",
                ieee1284Id = null,
                portStatusText = "اضغط موافقة على نافذة USB ثم أعد الفحص",
                readyToPrint = false
            )
        }

        val epInfo = findPrinterEndpoint(device)
            ?: return UsbDiagnosticReport(
                deviceFound = true,
                hasPermission = true,
                deviceSummary = "${getDeviceLabel(device)} — لم يتم العثور على منفذ Bulk OUT",
                ieee1284Id = null,
                portStatusText = "واجهة الطابعة غير مدعومة",
                readyToPrint = false
            )

        val (usbInterface, _) = epInfo
        val connection = usbManager.openDevice(device)
            ?: return UsbDiagnosticReport(
                deviceFound = true,
                hasPermission = true,
                deviceSummary = "${getDeviceLabel(device)} — فشل فتح اتصال USB",
                ieee1284Id = null,
                portStatusText = "تعذر فتح الجهاز",
                readyToPrint = false
            )

        return try {
            connection.claimInterface(usbInterface, true)
            try {
                connection.setInterface(usbInterface)
            } catch (_: Exception) {
            }

            // IEEE 1284 GET_DEVICE_ID (bmRequestType=0xA1, bRequest=0, wValue=0, wIndex=interfaceId)
            val idBuf = ByteArray(1024)
            val idLen = connection.controlTransfer(0xA1, 0, 0, usbInterface.id, idBuf, idBuf.size, 3000)
            val ieeeId = if (idLen > 2) {
                String(idBuf, 2, idLen - 2, Charsets.US_ASCII).trim('\u0000', ' ')
            } else {
                null
            }

            // IEEE 1284 GET_PORT_STATUS (bmRequestType=0xA1, bRequest=1)
            val statusBuf = ByteArray(1)
            val stLen = connection.controlTransfer(0xA1, 1, 0, usbInterface.id, statusBuf, 1, 3000)
            val portStatus = if (stLen == 1) {
                val b = statusBuf[0].toInt() and 0xFF
                val paperEmpty = (b and 0x20) != 0
                val selected = (b and 0x10) != 0
                val noError = (b and 0x08) != 0
                buildString {
                    append(if (selected) "Online" else "Offline")
                    append(if (paperEmpty) " | لا يوجد ورق!" else " | الورق جاهز")
                    append(if (noError) " | لا توجد أخطاء" else " | يوجد خطأ بالطابعة")
                }
            } else {
                "متصلة (Protocol=${usbInterface.interfaceProtocol})"
            }

            UsbDiagnosticReport(
                deviceFound = true,
                hasPermission = true,
                deviceSummary = "${getDeviceLabel(device)} | Interface #${usbInterface.id} (Proto ${usbInterface.interfaceProtocol})",
                ieee1284Id = ieeeId,
                portStatusText = portStatus,
                readyToPrint = true
            )
        } finally {
            try {
                connection.releaseInterface(usbInterface)
            } catch (_: Exception) {
            }
            connection.close()
        }
    }

    @Synchronized
    fun sendRawData(device: UsbDevice, data: ByteArray) {
        if (!usbManager.hasPermission(device)) {
            throw SecurityException("لا توجد صلاحية للوصول إلى الطابعة عبر USB")
        }

        val (usbInterface, outEndpoint) = findPrinterEndpoint(device)
            ?: throw IllegalStateException("لم يتم العثور على منفذ الطباعة (Bulk OUT) في الطابعة")

        val connection = usbManager.openDevice(device)
            ?: throw IllegalStateException("فشل فتح الاتصال مع الطابعة عبر OTG")

        try {
            if (!connection.claimInterface(usbInterface, true)) {
                throw IllegalStateException("فشل حجز واجهة الطابعة USB")
            }
            try {
                connection.setInterface(usbInterface)
            } catch (_: Exception) {
            }

            var offset = 0
            while (offset < data.size) {
                val len = minOf(CHUNK_SIZE, data.size - offset)
                val slice = if (offset == 0 && len == data.size) data else data.copyOfRange(offset, offset + len)
                val transferred = connection.bulkTransfer(outEndpoint, slice, len, TRANSFER_TIMEOUT_MS)
                if (transferred < 0) {
                    throw IllegalStateException("انقطع إرسال البيانات للطابعة عند البايت $offset (تأكد من كابل OTG)")
                }
                offset += transferred
            }
        } finally {
            try {
                connection.releaseInterface(usbInterface)
            } catch (_: Exception) {
            }
            connection.close()
        }
    }

    private fun findPrinterEndpoint(device: UsbDevice): Pair<UsbInterface, UsbEndpoint>? {
        val candidates = mutableListOf<Pair<UsbInterface, UsbEndpoint>>()
        for (i in 0 until device.interfaceCount) {
            val intf = device.getInterface(i)
            if (intf.interfaceClass == UsbConstants.USB_CLASS_PRINTER || device.vendorId == HP_VENDOR_ID) {
                for (j in 0 until intf.endpointCount) {
                    val ep = intf.getEndpoint(j)
                    if (ep.type == UsbConstants.USB_ENDPOINT_XFER_BULK && ep.direction == UsbConstants.USB_DIR_OUT) {
                        candidates.add(intf to ep)
                    }
                }
            }
        }
        // Prefer Bidirectional (2) or Unidirectional (1) raw printer interface over DOT4 (3)
        return candidates.firstOrNull { it.first.interfaceProtocol == 2 }
            ?: candidates.firstOrNull { it.first.interfaceProtocol == 1 }
            ?: candidates.firstOrNull()
    }
}
