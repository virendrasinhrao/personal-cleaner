package com.personal.cleaner

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.Settings
import android.util.SparseBooleanArray
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.slider.Slider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

class MainActivity : AppCompatActivity() {

    private lateinit var tvStats: TextView
    private lateinit var tvThresholdLabel: TextView
    private lateinit var tvLastAutoTrim: TextView
    private lateinit var sliderRamThreshold: Slider
    private lateinit var switchAutoTrim: MaterialSwitch
    private lateinit var btnDeleteSelected: Button
    private lateinit var lvResults: ListView

    private val junkFiles = mutableListOf<File>()
    private val listedFiles = mutableListOf<File>()
    private var scanJob: Job? = null

    private val notificationPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            val msg = if (granted) {
                "Notification permission granted"
            } else {
                "Notification off — auto-trim will still run silently"
            }
            Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        tvStats = findViewById(R.id.tvStats)
        tvThresholdLabel = findViewById(R.id.tvThresholdLabel)
        tvLastAutoTrim = findViewById(R.id.tvLastAutoTrim)
        sliderRamThreshold = findViewById(R.id.sliderRamThreshold)
        switchAutoTrim = findViewById(R.id.switchAutoTrim)
        btnDeleteSelected = findViewById(R.id.btnDeleteSelected)
        lvResults = findViewById(R.id.lvResults)

        lvResults.choiceMode = ListView.CHOICE_MODE_MULTIPLE

        val prefs = getSharedPreferences("cleaner_prefs", MODE_PRIVATE)
        val savedThreshold = prefs.getInt("ram_threshold_pct", 85).coerceIn(70, 95)
        val isWatchEnabled = prefs.getBoolean("ram_auto_watch", false)

        sliderRamThreshold.value = savedThreshold.toFloat()
        tvThresholdLabel.text = "Auto-Trim RAM Threshold: $savedThreshold%"
        switchAutoTrim.isChecked = isWatchEnabled
        updateLastAutoTrimText()

        findViewById<Button>(R.id.btnPermission).setOnClickListener {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && !Environment.isExternalStorageManager()) {
                val intent = Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION)
                intent.data = Uri.parse("package:$packageName")
                startActivity(intent)
            } else {
                Toast.makeText(this, "Permission already granted", Toast.LENGTH_SHORT).show()
            }
        }

        findViewById<Button>(R.id.btnScan).setOnClickListener {
            runBackgroundScan("Scanning junk files...") {
                val found = mutableListOf<File>()
                collectJunk(Environment.getExternalStorageDirectory(), found)
                junkFiles.clear()
                junkFiles.addAll(found)
                found
            }
        }

        findViewById<Button>(R.id.btnClean).setOnClickListener {
            if (junkFiles.isEmpty()) {
                Toast.makeText(this, "પહેલાં Scan Junk કરો", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            setBusy(true, "Cleaning junk files...")
            lifecycleScope.launch {
                val deleted = withContext(Dispatchers.IO) {
                    var count = 0
                    for (f in junkFiles) {
                        if (f.exists() && f.delete()) count++
                    }
                    count
                }
                junkFiles.clear()
                listedFiles.clear()
                refreshList()
                updateStats()
                setBusy(false)
                Toast.makeText(this@MainActivity, "Deleted $deleted items", Toast.LENGTH_SHORT).show()
            }
        }

        findViewById<Button>(R.id.btnTrimRam).setOnClickListener {
            RamMonitor.safeTrim(this, packageName)
            Toast.makeText(this, "Background RAM trimmed", Toast.LENGTH_SHORT).show()
            updateStats()
        }

        findViewById<Button>(R.id.btnStorageSettings).setOnClickListener {
            startActivity(Intent(Settings.ACTION_INTERNAL_STORAGE_SETTINGS))
        }

        findViewById<Button>(R.id.btnWaTgJunk).setOnClickListener {
            runBackgroundScan("Scanning WA/TG junk...") {
                val root = Environment.getExternalStorageDirectory()
                val targets = listOf(
                    File(root, "Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Animated Gifs"),
                    File(root, "Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Video/Sent"),
                    File(root, "WhatsApp/Media/.Statuses"),
                    File(root, "Android/media/org.telegram.messenger/Telegram/Telegram Video"),
                    File(root, "Telegram/Telegram Cache")
                )
                val out = mutableListOf<File>()
                for (dir in targets) {
                    if (dir.exists()) collectFiles(dir, out)
                }
                out
            }
        }

        findViewById<Button>(R.id.btnLargeFiles).setOnClickListener {
            runBackgroundScan("Scanning 100MB+ files...") {
                val minBytes = 100L * 1024L * 1024L
                val out = mutableListOf<File>()
                collectLargeFiles(Environment.getExternalStorageDirectory(), minBytes, out)
                out
            }
        }

        sliderRamThreshold.addOnChangeListener { _, value, fromUser ->
            val pct = value.toInt()
            tvThresholdLabel.text = "Auto-Trim RAM Threshold: $pct%"
            if (fromUser) {
                prefs.edit().putInt("ram_threshold_pct", pct).apply()
                if (switchAutoTrim.isChecked) {
                    scheduleRamWatch(enabled = true, thresholdPercent = pct)
                }
            }
        }

        switchAutoTrim.setOnCheckedChangeListener { _, isChecked ->
            val currentPct = sliderRamThreshold.value.toInt()
            scheduleRamWatch(enabled = isChecked, thresholdPercent = currentPct)
            val msg = if (isChecked) {
                "Auto-Trim ON (Threshold: $currentPct%)"
            } else {
                "Auto-Trim OFF"
            }
            Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
        }

        findViewById<Button>(R.id.btnTestNotify).setOnClickListener {
            ensureNotificationPermission()
            val snap = RamMonitor.read(this)
            Notifier.showAutoTrimNotification(
                context = this,
                usedPercent = snap.usedPercent,
                thresholdPercent = sliderRamThreshold.value.toInt(),
                availMb = snap.availMb
            )
            Toast.makeText(this, "Test notification sent", Toast.LENGTH_SHORT).show()
        }

        btnDeleteSelected.setOnClickListener {
            confirmAndDeleteSelected()
        }

        updateStats()
    }

    override fun onResume() {
        super.onResume()
        updateStats()
        updateLastAutoTrimText()
    }

    private fun ensureNotificationPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val ok = checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED
            if (!ok) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    private fun scheduleRamWatch(enabled: Boolean, thresholdPercent: Int = 85) {
        val prefs = getSharedPreferences("cleaner_prefs", MODE_PRIVATE)
        prefs.edit()
            .putBoolean("ram_auto_watch", enabled)
            .putInt("ram_threshold_pct", thresholdPercent)
            .apply()

        val wm = WorkManager.getInstance(this)
        if (!enabled) {
            wm.cancelUniqueWork("ram_watch_work")
            return
        }

        ensureNotificationPermission()

        val request = PeriodicWorkRequestBuilder<RamWatchWorker>(15, TimeUnit.MINUTES).build()
        wm.enqueueUniquePeriodicWork(
            "ram_watch_work",
            ExistingPeriodicWorkPolicy.UPDATE,
            request
        )
    }

    private fun updateStats() {
        val snap = RamMonitor.read(this)
        val root = Environment.getExternalStorageDirectory()
        val freeGb = root.freeSpace / (1024 * 1024 * 1024)
        val totalGb = root.totalSpace / (1024 * 1024 * 1024)

        tvStats.text = """
            RAM: ${snap.availMb} MB free / ${snap.totalMb} MB total (${snap.usedPercent}% used)
            Storage: $freeGb GB free / $totalGb GB total
            Scanned Junk: ${junkFiles.size}  |  Listed: ${listedFiles.size}
        """.trimIndent()
    }

    private fun updateLastAutoTrimText() {
        val prefs = getSharedPreferences("cleaner_prefs", MODE_PRIVATE)
        val lastMs = prefs.getLong("last_ram_trim_ms", 0L)
        tvLastAutoTrim.text = if (lastMs <= 0L) {
            "Last Auto-Trim: Never"
        } else {
            val sdf = SimpleDateFormat("dd MMM yyyy, hh:mm a", Locale.getDefault())
            "Last Auto-Trim: ${sdf.format(Date(lastMs))}"
        }
    }

    private fun runBackgroundScan(statusText: String, collector: () -> List<File>) {
        scanJob?.cancel()
        setBusy(true, statusText)

        scanJob = lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                collector()
                    .distinctBy { it.absolutePath }
                    .sortedByDescending { it.length() }
            }
            listedFiles.clear()
            listedFiles.addAll(result)
            refreshList()
            updateStats()
            setBusy(false)

            val totalMb = listedFiles.sumOf { if (it.isFile) it.length() else 0L } / (1024.0 * 1024.0)
            Toast.makeText(
                this@MainActivity,
                "${listedFiles.size} items (${String.format("%.1f", totalMb)} MB)",
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    private fun collectJunk(dir: File, out: MutableList<File>) {
        val children = dir.listFiles() ?: return
        for (file in children) {
            if (file.name == "Android") continue
            if (file.isDirectory) {
                collectJunk(file, out)
                if (file.listFiles()?.isEmpty() == true) {
                    out.add(file)
                }
            } else {
                val name = file.name.lowercase(Locale.ROOT)
                if (name.endsWith(".apk") || name.endsWith(".tmp") || name.endsWith(".log")) {
                    out.add(file)
                }
            }
        }
    }

    private fun collectFiles(dir: File, out: MutableList<File>) {
        val files = dir.listFiles() ?: return
        for (f in files) {
            if (f.isDirectory) collectFiles(f, out)
            else if (f.length() > 0L) out.add(f)
        }
    }

    private fun collectLargeFiles(dir: File, minBytes: Long, out: MutableList<File>) {
        val files = dir.listFiles() ?: return
        for (f in files) {
            if (f.name == "Android") continue
            if (f.isDirectory) collectLargeFiles(f, minBytes, out)
            else if (f.length() >= minBytes) out.add(f)
        }
    }

    private fun refreshList() {
        val labels = listedFiles.map { f ->
            if (f.isDirectory) {
                "DIR  •  ${f.name}"
            } else {
                val mb = f.length() / (1024.0 * 1024.0)
                "${String.format("%.1f", mb)} MB  •  ${f.name}"
            }
        }
        lvResults.adapter = ArrayAdapter(
            this,
            android.R.layout.simple_list_item_multiple_choice,
            labels
        )
        lvResults.clearChoices()
    }

    private fun confirmAndDeleteSelected() {
        val checked: SparseBooleanArray = lvResults.checkedItemPositions
        val selectedFiles = mutableListOf<File>()
        for (i in 0 until listedFiles.size) {
            if (checked.get(i, false)) {
                selectedFiles.add(listedFiles[i])
            }
        }

        if (selectedFiles.isEmpty()) {
            Toast.makeText(this, "પહેલાં list માંથી files select કરો", Toast.LENGTH_SHORT).show()
            return
        }

        val totalMb = selectedFiles.sumOf { if (it.isFile) it.length() else 0L } / (1024.0 * 1024.0)
        AlertDialog.Builder(this)
            .setTitle("Delete ${selectedFiles.size} Items?")
            .setMessage("કુલ ${String.format("%.1f", totalMb)} MB files permanent delete થશે.")
            .setPositiveButton("Delete All") { _, _ ->
                setBusy(true, "Deleting selected items...")
                lifecycleScope.launch {
                    val deletedPaths = withContext(Dispatchers.IO) {
                        val deleted = mutableSetOf<String>()
                        for (file in selectedFiles) {
                            if (file.exists() && file.delete()) {
                                deleted.add(file.absolutePath)
                            }
                        }
                        deleted
                    }
                    listedFiles.removeAll { it.absolutePath in deletedPaths }
                    refreshList()
                    updateStats()
                    setBusy(false)
                    Toast.makeText(
                        this@MainActivity,
                        "${deletedPaths.size} / ${selectedFiles.size} items deleted",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun setBusy(busy: Boolean, message: String? = null) {
        val ids = listOf(
            R.id.btnPermission,
            R.id.btnScan,
            R.id.btnClean,
            R.id.btnTrimRam,
            R.id.btnStorageSettings,
            R.id.btnWaTgJunk,
            R.id.btnLargeFiles,
            R.id.btnTestNotify,
            R.id.btnDeleteSelected
        )
        ids.forEach { findViewById<Button>(it).isEnabled = !busy }
        sliderRamThreshold.isEnabled = !busy
        switchAutoTrim.isEnabled = !busy
        if (message != null) {
            tvStats.text = message
        }
    }
}
