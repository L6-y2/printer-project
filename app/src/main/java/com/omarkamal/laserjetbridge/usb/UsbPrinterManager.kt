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
        // Prioritize HP LaserJet 1010
        devices.firstOrNull { it.vendorId == HP_VENDOR_ID && it.productId == HP_1010_PRODUCT_ID }?.let {
            return it
        }
        // Fallback to any USB Printer class (Class 7)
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

            var offset = 0
            while (offset < data.size) {
                val len = minOf(CHUNK_SIZE, data.size - offset)
                val slice = if (offset == 0 && len == data.size) data else data.copyOfRange(offset, offset + len)
                val transferred = connection.bulkTransfer(outEndpoint, slice, len, TRANSFER_TIMEOUT_MS)
                if (transferred < 0) {
                    throw IllegalStateException("انقطع إرسال البيانات للطابعة عند البايت $offset")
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
        for (i in 0 until device.interfaceCount) {
            val intf = device.getInterface(i)
            if (intf.interfaceClass == UsbConstants.USB_CLASS_PRINTER || device.vendorId == HP_VENDOR_ID) {
                for (j in 0 until intf.endpointCount) {
                    val ep = intf.getEndpoint(j)
                    if (ep.type == UsbConstants.USB_ENDPOINT_XFER_BULK && ep.direction == UsbConstants.USB_DIR_OUT) {
                        return intf to ep
                    }
                }
            }
        }
        return null
    }
}
