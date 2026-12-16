package com.example.myempty.usbfiletransfer

import android.content.ComponentName
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.google.android.material.textfield.TextInputEditText
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {

    private lateinit var engine: TransferEngine
    private lateinit var tvUsbIp: TextView
    private lateinit var etTargetIp: TextInputEditText
    private lateinit var btnToggleServer: MaterialButton
    private lateinit var btnPickFiles: MaterialButton
    private lateinit var btnPickFolder: MaterialButton
    private lateinit var btnCancelTransfer: MaterialButton
    private lateinit var progressBar: LinearProgressIndicator
    private lateinit var tvStatus: TextView
    private lateinit var tvSpeed: TextView

    private var serverJob: Job? = null
    private var sendJob: Job? = null

    private val multiFilePicker =
        registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
            if (uris.isNullOrEmpty()) return@registerForActivityResult
            val targetIp = etTargetIp.text?.toString()?.trim().orEmpty()
            if (targetIp.isEmpty()) {
                tvStatus.text = "Tap Auto-Find or enter the receiver's USB IP first."
                return@registerForActivityResult
            }

            sendJob = lifecycleScope.launch {
                try {
                    engine.sendFiles(
                        targetIp = targetIp,
                        uris = uris,
                        onStatus = { msg -> runOnUiThread { tvStatus.text = msg } },
                        onTransferState = { active -> setTransferActive(active) },
                        onProgress = { p -> updateProgress(p) }
                    )
                } catch (e: Exception) {
                    tvStatus.text = "Send failed: ${e.message}"
                }
            }
        }

    private val folderPicker =
        registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { treeUri ->
            if (treeUri == null) return@registerForActivityResult
            val targetIp = etTargetIp.text?.toString()?.trim().orEmpty()
            if (targetIp.isEmpty()) {
                tvStatus.text = "Tap Auto-Find or enter the receiver's USB IP first."
                return@registerForActivityResult
            }

            sendJob = lifecycleScope.launch {
                try {
                    engine.sendFolder(
                        targetIp = targetIp,
                        treeUri = treeUri,
                        onStatus = { msg -> runOnUiThread { tvStatus.text = msg } },
                        onTransferState = { active -> setTransferActive(active) },
                        onProgress = { p -> updateProgress(p) }
                    )
                } catch (e: Exception) {
                    tvStatus.text = "Folder send failed: ${e.message}"
                }
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        engine = TransferEngine(this)
        tvUsbIp = findViewById(R.id.tvUsbIp)
        etTargetIp = findViewById(R.id.etTargetIp)
        btnToggleServer = findViewById(R.id.btnToggleServer)
        btnPickFiles = findViewById(R.id.btnPickFiles)
        btnPickFolder = findViewById(R.id.btnPickFolder)
        btnCancelTransfer = findViewById(R.id.btnCancelTransfer)
        progressBar = findViewById(R.id.progressBar)
        tvStatus = findViewById(R.id.tvStatus)
        tvSpeed = findViewById(R.id.tvSpeed)

        findViewById<MaterialButton>(R.id.btnRefreshIp).setOnClickListener { refreshUsbIp() }
        findViewById<MaterialButton>(R.id.btnTetherSettings).setOnClickListener { openTetherSettings() }

        findViewById<MaterialButton>(R.id.btnAutoFind).setOnClickListener {
            tvStatus.text = "Searching for receiver over USB..."
            lifecycleScope.launch {
                val found = engine.discoverReceiver()
                if (found != null) {
                    etTargetIp.setText(found.first)
                    tvStatus.text = "Found ${found.second} at ${found.first}"
                } else {
                    tvStatus.text = "No receiver found. Make sure Start Receiving is ON."
                }
            }
        }

        btnPickFiles.setOnClickListener { multiFilePicker.launch(arrayOf("*/*")) }
        btnPickFolder.setOnClickListener { folderPicker.launch(null) }

        btnCancelTransfer.setOnClickListener {
            engine.cancelActiveTransfer()
            sendJob?.cancel()
            progressBar.progress = 0
            tvSpeed.text = ""
        }

        btnToggleServer.setOnClickListener {
            if (serverJob?.isActive == true) {
                engine.stopServer()
                serverJob?.cancel()
                btnToggleServer.text = "Start Receiving"
            } else {
                btnToggleServer.text = "Stop Receiving"
                serverJob = lifecycleScope.launch {
                    engine.startReceiver(
                        onStatus = { msg -> runOnUiThread { tvStatus.text = msg } },
                        onTransferState = { active -> setTransferActive(active) },
                        onProgress = { p -> updateProgress(p) }
                    )
                }
            }
        }

        refreshUsbIp()
    }

    private fun setTransferActive(active: Boolean) {
        runOnUiThread {
            btnCancelTransfer.visibility = if (active) View.VISIBLE else View.GONE
            btnPickFiles.isEnabled = !active
            btnPickFolder.isEnabled = !active
            if (!active) {
                tvSpeed.text = ""
            }
        }
    }

    private fun refreshUsbIp() {
        val ip = NetworkUtils.getUsbTetherIp()
        tvUsbIp.text = if (ip != null) "USB IP: $ip" else "USB IP: Not detected (enable USB Tethering)"
    }

    private fun openTetherSettings() {
        try {
            startActivity(Intent().apply {
                component = ComponentName("com.android.settings", "com.android.settings.TetherSettings")
            })
        } catch (_: Exception) {
            startActivity(Intent(Settings.ACTION_WIRELESS_SETTINGS))
        }
    }

    private fun updateProgress(p: TransferProgress) {
        val percent = if (p.totalBytes > 0) ((p.bytesTransferred * 100) / p.totalBytes).toInt() else 100
        val transferredMB = p.bytesTransferred / (1024.0 * 1024.0)
        val totalMB = p.totalBytes / (1024.0 * 1024.0)

        runOnUiThread {
            progressBar.progress = percent
            tvSpeed.text = String.format("%.1f MB/s", p.speedMBs)
            tvStatus.text = String.format(
                "[%d/%d] %s — %.1f / %.1f MB (%d%%)",
                p.fileIndex,
                p.totalFiles,
                p.fileName,
                transferredMB,
                totalMB,
                percent
            )
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        engine.stopServer()
    }
}
