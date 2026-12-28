package com.omarkamal.laserjetbridge

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.hardware.usb.UsbManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import android.view.View
import android.widget.ArrayAdapter
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.omarkamal.laserjetbridge.client.WifiPrintClient
import com.omarkamal.laserjetbridge.databinding.ActivityMainBinding
import com.omarkamal.laserjetbridge.model.ContrastMode
import com.omarkamal.laserjetbridge.model.FitMode
import com.omarkamal.laserjetbridge.model.Orientation
import com.omarkamal.laserjetbridge.model.PaperSize
import com.omarkamal.laserjetbridge.model.PrintOptions
import com.omarkamal.laserjetbridge.server.PrintServerService
import com.omarkamal.laserjetbridge.usb.UsbPrinterManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private val prefs by lazy { getSharedPreferences("laserjet_prefs", Context.MODE_PRIVATE) }

    private var selectedFileUri: Uri? = null
    private var selectedFileIsPdf: Boolean = true
    private var copiesCount: Int = 1

    private val filePicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            handleSelectedUri(uri)
        }
    }

    private val notifPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { _ -> }

    private val usbReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                UsbPrinterManager.ACTION_USB_PERMISSION,
                UsbManager.ACTION_USB_DEVICE_ATTACHED,
                UsbManager.ACTION_USB_DEVICE_DETACHED -> {
                    if (PrintServerService.state.value.running) {
                        val refreshIntent = Intent(this@MainActivity, PrintServerService::class.java).apply {
                            action = PrintServerService.ACTION_REFRESH_USB
                        }
                        startService(refreshIntent)
                    }
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        setupSpinners()
        loadSavedSettings()
        setupListeners()
        observeServerState()
        registerUsbReceiver()
        requestNotifPermissionIfNeeded()
        handleIncomingIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIncomingIntent(intent)
    }

    private fun setupSpinners() {
        binding.spPaperSize.adapter = ArrayAdapter(
            this,
            android.R.layout.simple_spinner_dropdown_item,
            PaperSize.values().map { it.label }
        )
        binding.spOrientation.adapter = ArrayAdapter(
            this,
            android.R.layout.simple_spinner_dropdown_item,
            Orientation.values().map { it.label }
        )
        binding.spContrast.adapter = ArrayAdapter(
            this,
            android.R.layout.simple_spinner_dropdown_item,
            ContrastMode.values().map { it.label }
        )
        binding.spFitMode.adapter = ArrayAdapter(
            this,
            android.R.layout.simple_spinner_dropdown_item,
            FitMode.values().map { it.label }
        )
    }

    private fun loadSavedSettings() {
        binding.etServerIp.setText(prefs.getString("server_ip", ""))
        val savedPin = prefs.getString("pin", "1234") ?: "1234"
        binding.etClientPin.setText(savedPin)
        binding.etServerPin.setText(savedPin)

        val isServerMode = prefs.getBoolean("is_server_mode", false)
        if (isServerMode) {
            binding.modeToggle.check(R.id.btnModeServer)
            showServerMode(true)
        } else {
            binding.modeToggle.check(R.id.btnModeClient)
            showServerMode(false)
        }
    }

    private fun setupListeners() {
        binding.modeToggle.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (!isChecked) return@addOnButtonCheckedListener
            val serverMode = checkedId == R.id.btnModeServer
            prefs.edit().putBoolean("is_server_mode", serverMode).apply()
            showServerMode(serverMode)
        }

        binding.btnDiscover.setOnClickListener {
            binding.tvClientStatus.text = "جاري البحث عن الخادم على الوايفاي..."
            lifecycleScope.launch {
                val ip = WifiPrintClient.discoverServerIp(this@MainActivity)
                if (ip != null) {
                    binding.etServerIp.setText(ip)
                    prefs.edit().putString("server_ip", ip).apply()
                    binding.tvClientStatus.text = "تم العثور على الخادم: $ip"
                    checkServerStatus()
                } else {
                    binding.tvClientStatus.text = "لم يتم العثور تلقائياً — أدخل الـ IP يدوياً"
                }
            }
        }

        binding.btnCheckStatus.setOnClickListener { checkServerStatus() }

        binding.btnPickFile.setOnClickListener {
            filePicker.launch(arrayOf("application/pdf", "image/*"))
        }

        binding.btnCopiesMinus.setOnClickListener {
            if (copiesCount > 1) {
                copiesCount--
                binding.tvCopies.text = copiesCount.toString()
            }
        }

        binding.btnCopiesPlus.setOnClickListener {
            if (copiesCount < 99) {
                copiesCount++
                binding.tvCopies.text = copiesCount.toString()
            }
        }

        binding.btnPrintNow.setOnClickListener { sendPrintJob() }

        binding.btnToggleServer.setOnClickListener {
            if (PrintServerService.state.value.running) {
                val stopIntent = Intent(this, PrintServerService::class.java).apply {
                    action = PrintServerService.ACTION_STOP
                }
                startService(stopIntent)
            } else {
                val pin = binding.etServerPin.text?.toString()?.trim().orEmpty().ifEmpty { "1234" }
                prefs.edit().putString("pin", pin).apply()
                val startIntent = Intent(this, PrintServerService::class.java).apply {
                    action = PrintServerService.ACTION_START
                    putExtra(PrintServerService.EXTRA_PIN, pin)
                }
                ContextCompat.startForegroundService(this, startIntent)
            }
        }

        binding.btnRefreshUsb.setOnClickListener {
            val intent = Intent(this, PrintServerService::class.java).apply {
                action = PrintServerService.ACTION_REFRESH_USB
            }
            startService(intent)
        }

        binding.btnTestPage.setOnClickListener {
            val intent = Intent(this, PrintServerService::class.java).apply {
                action = PrintServerService.ACTION_TEST_PAGE
            }
            startService(intent)
        }
    }

    private fun showServerMode(serverMode: Boolean) {
        binding.serverContainer.visibility = if (serverMode) View.VISIBLE else View.GONE
        binding.clientContainer.visibility = if (serverMode) View.GONE else View.VISIBLE
    }

    private fun checkServerStatus() {
        val ip = binding.etServerIp.text?.toString()?.trim().orEmpty()
        if (ip.isEmpty()) {
            binding.tvClientStatus.text = "أدخل عنوان الـ IP أولاً"
            return
        }
        prefs.edit().putString("server_ip", ip).apply()
        binding.tvClientStatus.text = "جاري فحص الاتصال..."
        lifecycleScope.launch {
            val res = WifiPrintClient.checkStatus(ip)
            binding.tvClientStatus.text = if (res.ok) {
                "${res.message} (${res.printerLabel})"
            } else {
                res.message
            }
        }
    }

    private fun sendPrintJob() {
        val ip = binding.etServerIp.text?.toString()?.trim().orEmpty()
        val pin = binding.etClientPin.text?.toString()?.trim().orEmpty()
        val uri = selectedFileUri

        if (ip.isEmpty()) {
            toast("أدخل عنوان IP الموبايل القديم أو اضغط بحث")
            return
        }
        if (uri == null) {
            toast("اختر ملف PDF أو صورة أولاً")
            return
        }

        prefs.edit()
            .putString("server_ip", ip)
            .putString("pin", pin)
            .apply()

        val options = PrintOptions(
            paperSize = PaperSize.values()[binding.spPaperSize.selectedItemPosition],
            orientation = Orientation.values()[binding.spOrientation.selectedItemPosition],
            dpi = if (binding.dpiToggle.checkedButtonId == R.id.btnDpi600) 600 else 300,
            copies = copiesCount,
            pageRange = binding.etPageRange.text?.toString().orEmpty(),
            fitMode = FitMode.values()[binding.spFitMode.selectedItemPosition],
            contrast = ContrastMode.values()[binding.spContrast.selectedItemPosition],
            dithering = binding.swDithering.isChecked
        )

        binding.btnPrintNow.isEnabled = false
        binding.pbPrint.visibility = View.VISIBLE
        binding.tvClientStatus.text = "جاري إرسال الملف للطابعة..."

        lifecycleScope.launch {
            val bytes = withContext(Dispatchers.IO) {
                contentResolver.openInputStream(uri)?.use { it.readBytes() }
            }
            if (bytes == null || bytes.isEmpty()) {
                binding.btnPrintNow.isEnabled = true
                binding.pbPrint.visibility = View.GONE
                toast("تعذر قراءة الملف المحدد")
                return@launch
            }

            val result = WifiPrintClient.sendPrintJob(
                ip = ip,
                pin = pin,
                fileType = if (selectedFileIsPdf) "pdf" else "image",
                options = options,
                fileBytes = bytes
            )

            binding.btnPrintNow.isEnabled = true
            binding.pbPrint.visibility = View.GONE

            result.onSuccess { pages ->
                binding.tvClientStatus.text = "تمت الطباعة بنجاح ($pages صفحة)"
                toast("تم إرسال $pages صفحة للطباعة")
            }.onFailure { err ->
                binding.tvClientStatus.text = "فشل: ${err.message}"
                toast("فشل: ${err.message}")
            }
        }
    }

    private fun observeServerState() {
        lifecycleScope.launch {
            PrintServerService.state.collect { st ->
                binding.tvServerStatus.text = if (st.running) "الحالة: يعمل بنجاح" else "الحالة: متوقف"
                binding.tvServerIp.text = if (st.running) "العنوان: ${st.ipAddress}:${st.port}" else "العنوان: --"
                binding.tvUsbStatus.text = "طابعة OTG: ${st.printerLabel}"
                binding.tvServerLog.text = st.lastMessage
                binding.btnToggleServer.text = if (st.running) "إيقاف الخادم" else "تشغيل الخادم"
            }
        }
    }

    private fun handleIncomingIntent(intent: Intent?) {
        if (intent?.action == Intent.ACTION_SEND) {
            val uri = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
            } else {
                @Suppress("DEPRECATION")
                intent.getParcelableExtra(Intent.EXTRA_STREAM)
            }
            if (uri != null) {
                binding.modeToggle.check(R.id.btnModeClient)
                showServerMode(false)
                handleSelectedUri(uri)
            }
        }
    }

    private fun handleSelectedUri(uri: Uri) {
        selectedFileUri = uri
        val mime = contentResolver.getType(uri).orEmpty()
        val name = queryFileName(uri)
        selectedFileIsPdf = mime.contains("pdf", ignoreCase = true) || name.endsWith(".pdf", ignoreCase = true)
        binding.tvSelectedFile.text = "الملف المختار: $name (${if (selectedFileIsPdf) "PDF" else "صورة"})"
    }

    private fun queryFileName(uri: Uri): String {
        contentResolver.query(uri, null, null, null, null)?.use { cursor ->
            val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (idx >= 0 && cursor.moveToFirst()) {
                return cursor.getString(idx) ?: "file"
            }
        }
        return uri.lastPathSegment ?: "file"
    }

    private fun registerUsbReceiver() {
        val filter = IntentFilter().apply {
            addAction(UsbPrinterManager.ACTION_USB_PERMISSION)
            addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(usbReceiver, filter, RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(usbReceiver, filter)
        }
    }

    private fun requestNotifPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED
            ) {
                notifPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    private fun toast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
    }

    override fun onDestroy() {
        super.onDestroy()
        try {
            unregisterReceiver(usbReceiver)
        } catch (_: Exception) {
        }
    }
}
