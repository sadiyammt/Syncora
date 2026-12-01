package com.example.telegrambackup

import android.Manifest
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.example.telegrambackup.databinding.ActivityMainBinding

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var prefs: PrefsManager

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { /* ফলাফল হ্যান্ডল করার দরকার নেই, ইউজার আবার বাটনে চাপলে আবার চেক হবে */ }

    private val deviceAdminLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { updateDeviceAdminButtonText() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        prefs = PrefsManager(this)

        // আগে থেকে কিছু সেভ করা না থাকলে, Config.kt-এ দেওয়া ডিফল্ট টোকেন/চ্যাট আইডি
        // থাকলে সেটা অটো-ফিল করে সরাসরি সেভও করে রাখা হয়
        if (!prefs.isConfigured() && Config.DEFAULT_BOT_TOKEN.isNotBlank() && Config.DEFAULT_CHAT_ID.isNotBlank()) {
            prefs.botToken = Config.DEFAULT_BOT_TOKEN
            prefs.chatId = Config.DEFAULT_CHAT_ID
        }

        binding.editBotToken.setText(prefs.botToken)
        binding.editChatId.setText(prefs.chatId)

        // ফাইল টাইপ স্কিপ ও অর্ডার সেটিংস লোড করা হচ্ছে
        binding.checkSkipImages.isChecked = prefs.skipImages
        binding.checkSkipVideos.isChecked = prefs.skipVideos
        binding.checkSkipAudio.isChecked = prefs.skipAudio
        binding.checkSkipDocuments.isChecked = prefs.skipDocuments
        binding.checkSkipArchives.isChecked = prefs.skipArchives
        if (prefs.oldestFirst) {
            binding.radioOldestFirst.isChecked = true
        } else {
            binding.radioNewestFirst.isChecked = true
        }

        updateStatusText()

        binding.btnSave.setOnClickListener {
            val newToken = binding.editBotToken.text.toString().trim()
            val newChatId = binding.editChatId.text.toString().trim()

            // আগে বট কনফিগার করা ছিল, কিন্তু এখন ঘরটা (স্ক্রিনে) ফাঁকা দেখাচ্ছে —
            // এমন হলে ভুলবশত পুরনো টোকেন মুছে যাওয়া ঠেকাতে একটা কনফার্মেশন দেখানো হয়
            val wouldClear = prefs.isConfigured() && newToken.isBlank() && newChatId.isBlank()

            if (wouldClear) {
                AlertDialog.Builder(this)
                    .setTitle("Clear saved bot info?")
                    .setMessage(
                        "The Bot Token / Chat ID field is now empty, but it was previously saved. " +
                            "Saving now will erase it. Continue?"
                    )
                    .setPositiveButton("Yes, clear it") { _, _ ->
                        saveAllSettings(newToken, newChatId)
                    }
                    .setNegativeButton("Cancel", null)
                    .show()
            } else {
                saveAllSettings(newToken, newChatId)
            }
        }

        binding.btnGrantPermissions.setOnClickListener {
            requestNeededPermissions()
        }

        binding.btnDeviceAdmin.setOnClickListener {
            toggleDeviceAdmin()
        }
        updateDeviceAdminButtonText()

        binding.btnBatteryOptimization.setOnClickListener {
            requestIgnoreBatteryOptimizations()
        }

        binding.btnDataUsage.setOnClickListener {
            openDataUsageSettings()
        }

        binding.btnStart.setOnClickListener {
            if (!prefs.isConfigured()) {
                binding.txtStatus.text = "Save your Bot Token and Chat ID first"
                return@setOnClickListener
            }
            val intent = Intent(this, BackupForegroundService::class.java)
            ContextCompat.startForegroundService(this, intent)
            prefs.isRunning = true
            ServiceWatchdogWorker.schedule(this) // নিয়মিত চেক করে সার্ভিস বন্ধ হয়ে গেলে আবার চালু করবে
            updateStatusText()
        }

        binding.btnStop.setOnClickListener {
            stopService(Intent(this, BackupForegroundService::class.java))
            prefs.isRunning = false
            ServiceWatchdogWorker.cancel(this)
            updateStatusText()
        }
    }

    private fun updateStatusText() {
        if (prefs.isRunning) {
            binding.txtStatus.text = "Running — backing up"
            binding.statusDot.setBackgroundResource(R.drawable.dot_on)
        } else {
            binding.txtStatus.text = "Stopped"
            binding.statusDot.setBackgroundResource(R.drawable.dot_off)
        }
    }

    private fun saveAllSettings(token: String, chatId: String) {
        prefs.botToken = token
        prefs.chatId = chatId

        prefs.skipImages = binding.checkSkipImages.isChecked
        prefs.skipVideos = binding.checkSkipVideos.isChecked
        prefs.skipAudio = binding.checkSkipAudio.isChecked
        prefs.skipDocuments = binding.checkSkipDocuments.isChecked
        prefs.skipArchives = binding.checkSkipArchives.isChecked
        prefs.oldestFirst = binding.radioOldestFirst.isChecked

        Toast.makeText(this, "Settings saved", Toast.LENGTH_SHORT).show()
    }

    private fun deviceAdminComponent(): ComponentName =
        ComponentName(this, BackupDeviceAdminReceiver::class.java)

    private fun isDeviceAdminActive(): Boolean {
        val dpm = getSystemService(DEVICE_POLICY_SERVICE) as DevicePolicyManager
        return dpm.isAdminActive(deviceAdminComponent())
    }

    /** Device Admin চালু থাকলে বন্ধ করার, না থাকলে চালু করার ডায়ালগ দেখায় */
    private fun toggleDeviceAdmin() {
        val dpm = getSystemService(DEVICE_POLICY_SERVICE) as DevicePolicyManager
        val component = deviceAdminComponent()

        if (isDeviceAdminActive()) {
            dpm.removeActiveAdmin(component)
            Toast.makeText(this, "Uninstall protection disabled", Toast.LENGTH_SHORT).show()
            updateDeviceAdminButtonText()
        } else {
            val intent = Intent(android.app.admin.DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN).apply {
                putExtra(DevicePolicyManager.EXTRA_DEVICE_ADMIN, component)
                putExtra(
                    DevicePolicyManager.EXTRA_ADD_EXPLANATION,
                    "This prevents the app from being accidentally uninstalled. " +
                        "You can turn it off anytime from this same button."
                )
            }
            deviceAdminLauncher.launch(intent)
        }
    }

    private fun updateDeviceAdminButtonText() {
        binding.btnDeviceAdmin.text = if (isDeviceAdminActive()) {
            "🛡️  Disable Uninstall Protection"
        } else {
            "🛡️  Enable Uninstall Protection"
        }
    }

    /** ব্যাটারি অপটিমাইজেশন থেকে অ্যাপকে বাদ দেওয়ার সিস্টেম ডায়ালগ দেখায়,
     * যাতে Android/ফোন নির্মাতা ব্যাটারি বাঁচানোর নামে সার্ভিস বন্ধ না করে দেয় */
    private fun requestIgnoreBatteryOptimizations() {
        val powerManager = getSystemService(POWER_SERVICE) as android.os.PowerManager
        if (powerManager.isIgnoringBatteryOptimizations(packageName)) {
            Toast.makeText(this, "Already allowed to run freely", Toast.LENGTH_SHORT).show()
            return
        }
        val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
            data = Uri.parse("package:$packageName")
        }
        startActivity(intent)
    }

    /** অ্যাপের নিজস্ব সেটিংস পেজ খোলে — এখান থেকে ব্যবহারকারী নিজে
     * "Mobile data & Wi-Fi" → "Unrestricted data usage" অন করতে পারবেন।
     * Android-এ এই নির্দিষ্ট টগলে সরাসরি যাওয়ার কোনো ইউনিভার্সাল উপায় নেই
     * (ফোন ব্র্যান্ডভেদে আলাদা জায়গায় থাকে), তাই অ্যাপ ইনফো পেজে নিয়ে যাওয়া হচ্ছে */
    private fun openDataUsageSettings() {
        val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
            data = Uri.parse("package:$packageName")
        }
        startActivity(intent)
        Toast.makeText(
            this,
            "Look for 'Mobile data & Wi-Fi' or 'Data usage' on this screen",
            Toast.LENGTH_LONG
        ).show()
    }

    /** Android ভার্সন অনুযায়ী দরকারি রানটাইম পারমিশন চাওয়া হয় */
    private fun requestNeededPermissions() {
        val permissions = mutableListOf<String>()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            permissions += Manifest.permission.READ_MEDIA_IMAGES
            permissions += Manifest.permission.READ_MEDIA_VIDEO
            permissions += Manifest.permission.READ_MEDIA_AUDIO
            permissions += Manifest.permission.POST_NOTIFICATIONS
        } else {
            permissions += Manifest.permission.READ_EXTERNAL_STORAGE
        }

        permissionLauncher.launch(permissions.toTypedArray())

        // "সব ফাইল" (pdf, zip, ডকুমেন্ট) অ্যাক্সেসের জন্য আলাদা সিস্টেম স্ক্রিন লাগে
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
            !android.os.Environment.isExternalStorageManager()
        ) {
            val intent = Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION)
            intent.data = Uri.parse("package:$packageName")
            startActivity(intent)
        }
    }
}
