package com.example.telegrambackup

import android.app.*
import android.content.pm.ServiceInfo
import android.content.Intent
import android.database.ContentObserver
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.MediaStore
import androidx.core.app.NotificationCompat
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.Executors

/**
 * এই সার্ভিসটা ব্যাকগ্রাউন্ডে সবসময় চলে এবং MediaStore-এ নতুন কোনো ফাইল
 * (ছবি, ভিডিও, ডকুমেন্ট ইত্যাদি) যোগ হলেই সেটা ডিটেক্ট করে Telegram-এ পাঠায়।
 */
class BackupForegroundService : Service() {

    private lateinit var prefs: PrefsManager
    private lateinit var observer: ContentObserver
    private val workExecutor = Executors.newSingleThreadExecutor()
    private var networkCallback: ConnectivityManager.NetworkCallback? = null

    companion object {
        const val CHANNEL_ID = "backup_channel"
        const val NOTIF_ID = 1001
    }

    override fun onCreate() {
        super.onCreate()
        prefs = PrefsManager(this)
        prefs.lastHeartbeat = System.currentTimeMillis()
        startForeground(NOTIF_ID, buildNotification("Backup service is running"))

        // নতুন ফাইল এলে Android এই observer-কে নোটিফাই করবে
        observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean, uri: Uri?) {
                super.onChange(selfChange, uri)
                workExecutor.execute { scanForNewFiles() }
            }
        }

        // সব ধরনের ফাইল (ছবি, ভিডিও, ডকুমেন্ট) কভার করতে external files URI তে observer বসানো হলো
        contentResolver.registerContentObserver(
            MediaStore.Files.getContentUri("external"),
            true,
            observer
        )

        // সার্ভিস চালু হওয়ার সাথে সাথে একবার পুরনো/মিস হওয়া ফাইলও চেক করে নেওয়া হলো
        workExecutor.execute { scanForNewFiles() }

        // ইন্টারনেট ফিরে এলে সাথে সাথে বকেয়া ফাইলগুলো আপলোড করার জন্য শোনা হচ্ছে।
        // এতে নতুন কোনো ফাইল আসার জন্য অপেক্ষা করতে হয় না, নেট ফিরলেই আপলোড শুরু হয়ে যায়।
        val connectivityManager = getSystemService(ConnectivityManager::class.java)
        val request = NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .build()
        networkCallback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                super.onAvailable(network)
                workExecutor.execute { scanForNewFiles() }
            }
        }
        connectivityManager.registerNetworkCallback(request, networkCallback!!)
    }

    /** ইন্টারনেট সংযোগ আছে কিনা চেক করে — না থাকলে অকারণে আপলোড চেষ্টা করা হয় না */
    private fun isInternetAvailable(): Boolean {
        val connectivityManager = getSystemService(ConnectivityManager::class.java)
        val network = connectivityManager.activeNetwork ?: return false
        val capabilities = connectivityManager.getNetworkCapabilities(network) ?: return false
        return capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // সিস্টেম মেমোরির চাপে সার্ভিস কিল করলে, এটা শেষবার দেওয়া ইন্টেন্ট সহ আবার চালু হবে
        return START_REDELIVER_INTENT
    }

    override fun onDestroy() {
        super.onDestroy()
        contentResolver.unregisterContentObserver(observer)
        networkCallback?.let {
            try {
                getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(it)
            } catch (e: Exception) {
                // সার্ভিস আগেই বন্ধ হয়ে গেলে callback আনরেজিস্টার করতে গিয়ে এরর হতে পারে, উপেক্ষা করা হলো
            }
        }
        workExecutor.shutdown()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    /**
     * MediaStore-এ থাকা সব ফাইল দেখে, যেগুলো এখনো আপলোড হয়নি সেগুলো আপলোড করে।
     */
    private fun scanForNewFiles() {
        // সার্ভিস যে এখনো বেঁচে আছে ও কাজ করছে, তার প্রমাণ হিসেবে সময় লিখে রাখা হলো।
        // Watchdog Worker এটা দেখে বুঝবে সার্ভিস নিঃশব্দে বন্ধ হয়ে গেছে কিনা।
        prefs.lastHeartbeat = System.currentTimeMillis()

        // ইন্টারনেট না থাকলে এখানেই থেমে যাওয়া হচ্ছে — অকারণে ফাইল কপি/আপলোড
        // চেষ্টা করে ব্যাটারি/স্টোরেজ নষ্ট করবে না। নেট ফিরলে networkCallback
        // (onCreate-এ রেজিস্টার করা) নিজে থেকেই আবার স্ক্যান চালাবে।
        if (!isInternetAvailable()) {
            updateNotification("Waiting for internet connection…")
            return
        }

        // পুরো স্ক্যানটা try-catch এ মোড়ানো হলো, যাতে কোনো একটা ফাইলে
        // অপ্রত্যাশিত সমস্যা হলেও (করাপ্ট ফাইল, নেটওয়ার্ক এক্সসেপশন ইত্যাদি)
        // পুরো সার্ভিস ক্র্যাশ করে বন্ধ হয়ে না যায়
        try {
            doScanForNewFiles()
        } catch (e: Exception) {
            updateNotification("Backup running (recovered from an error)")
        }
    }

    private fun doScanForNewFiles() {
        if (!prefs.isConfigured()) return

        // একটামাত্র বট — জটিলতা এড়াতে দ্বিতীয় বট ফিচার সরিয়ে ফেলা হয়েছে
        val destinations = listOf(1 to TelegramUploader(prefs.botToken, prefs.chatId))

        val collection = MediaStore.Files.getContentUri("external")
        val projection = arrayOf(
            MediaStore.Files.FileColumns._ID,
            MediaStore.Files.FileColumns.DISPLAY_NAME,
            MediaStore.Files.FileColumns.DATE_ADDED,
            MediaStore.Files.FileColumns.MEDIA_TYPE,
            MediaStore.Files.FileColumns.MIME_TYPE
        )

        // শুধু ফাইল টাইপ (ফোল্ডার নয়) এবং সাইজ ০ এর বেশি এমন রেকর্ড —
        // টাইপ-ভিত্তিক স্কিপ ফিল্টারিং এখানে না করে কোডে প্রতিটা রো-এর জন্য
        // আলাদাভাবে করা হচ্ছে (shouldSkipFile ফাংশনে), জটিল SQL এড়াতে ও নির্ভুলতার জন্য
        val selection = "${MediaStore.Files.FileColumns.SIZE} > 0"

        val idCol = MediaStore.Files.FileColumns._ID
        val nameCol = MediaStore.Files.FileColumns.DISPLAY_NAME

        // ---------- ধাপ ১: একদম নতুন ফাইল (আগের সর্বোচ্চ ID-এর চেয়ে বড়) সবার আগে ----------
        val previousHighestId = prefs.highestKnownMediaId
        var newHighestId = previousHighestId

        contentResolver.query(
            collection, projection,
            "$selection AND ${MediaStore.Files.FileColumns._ID} > ?",
            arrayOf(previousHighestId.toString()),
            "${MediaStore.Files.FileColumns._ID} ASC"
        )?.use { cursor ->
            val idColIdx = cursor.getColumnIndexOrThrow(idCol)
            val nameColIdx = cursor.getColumnIndexOrThrow(nameCol)
            val mimeColIdx = cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns.MIME_TYPE)
            while (cursor.moveToNext()) {
                val id = cursor.getLong(idColIdx)
                if (id > newHighestId) newHighestId = id
                val name = cursor.getString(nameColIdx) ?: "file_$id"
                val mimeType = cursor.getString(mimeColIdx)
                if (shouldSkipFile(mimeType, name)) continue
                if (uploadToAllPending(collection, id, name, destinations)) {
                    sleepBetweenUploads() // Telegram-এর রেট-লিমিট এড়াতে প্রতি ফাইলের পর বিরতি
                }
            }
        }
        // পরের বারের জন্য "নতুন ফাইলের সীমানা" আপডেট করে রাখা হলো, ব্যর্থ হলেও —
        // ব্যর্থ ফাইলগুলো নিচের ধাপ ২-এর ব্যাকলগ থেকে ঠিকই আবার চেষ্টা হবে
        if (newHighestId > previousHighestId) {
            prefs.highestKnownMediaId = newHighestId
        }

        // ---------- ধাপ ২: বাকি ব্যাকলগ, ব্যবহারকারীর বাছাই করা অর্ডারে ----------
        val backlogOrder = if (prefs.oldestFirst) "ASC" else "DESC"
        contentResolver.query(
            collection, projection,
            "$selection AND ${MediaStore.Files.FileColumns._ID} <= ?",
            arrayOf(newHighestId.toString()),
            "${MediaStore.Files.FileColumns.DATE_ADDED} $backlogOrder"
        )?.use { cursor ->
            val idColIdx = cursor.getColumnIndexOrThrow(idCol)
            val nameColIdx = cursor.getColumnIndexOrThrow(nameCol)
            val mimeColIdx = cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns.MIME_TYPE)
            while (cursor.moveToNext()) {
                val id = cursor.getLong(idColIdx)
                val name = cursor.getString(nameColIdx) ?: "file_$id"
                val mimeType = cursor.getString(mimeColIdx)
                if (shouldSkipFile(mimeType, name)) continue
                if (uploadToAllPending(collection, id, name, destinations)) {
                    sleepBetweenUploads()
                }
            }
        }
    }

    /** Telegram-এর API পলিসি অনুযায়ী সেকেন্ডে ১টার বেশি মেসেজ পাঠানো উচিত না —
     * তাই প্রতিটা সফল আপলোডের পর ১ সেকেন্ড বিরতি দেওয়া হয়, যাতে রেট-লিমিটে
     * (429 Too Many Requests) না পড়ে */
    private fun sleepBetweenUploads() {
        try {
            Thread.sleep(1000)
        } catch (e: InterruptedException) {
            // কিছু করার দরকার নেই
        }
    }

    /** mime type ও এক্সটেনশন দেখে, ইউজারের সেটিংস অনুযায়ী এই ফাইল স্কিপ করা উচিত কিনা তা ঠিক করে */
    private fun shouldSkipFile(mimeType: String?, fileName: String): Boolean {
        val mime = mimeType ?: ""
        val ext = fileName.substringAfterLast('.', "").lowercase()

        return when {
            prefs.skipImages && mime.startsWith("image/") -> true
            prefs.skipVideos && mime.startsWith("video/") -> true
            prefs.skipAudio && mime.startsWith("audio/") -> true
            prefs.skipArchives && ext in setOf("zip", "rar", "7z", "tar", "gz") -> true
            prefs.skipDocuments && (
                mime.startsWith("application/pdf") ||
                    mime.startsWith("text/") ||
                    mime.contains("document") ||
                    ext in setOf("pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "txt")
                ) -> true
            else -> false
        }
    }

    /** একটা নির্দিষ্ট ফাইল, যেসব ডেস্টিনেশনে এখনো যায়নি সেখানে পাঠায়।
     * রিটার্ন করে true যদি অন্তত একবার আপলোডের চেষ্টা হয় (তখনই বিরতি দেওয়ার দরকার হয়) */
    private fun uploadToAllPending(
        collection: Uri,
        id: Long,
        name: String,
        destinations: List<Pair<Int, TelegramUploader>>
    ): Boolean {
        val pendingDestinations = destinations.filter { (channelIndex, _) ->
            !prefs.isAlreadyUploaded(id, channelIndex)
        }
        if (pendingDestinations.isEmpty()) return false // সবগুলোতেই আগে পাঠানো হয়ে গেছে

        val fileUri = Uri.withAppendedPath(collection, id.toString())
        val localCopy = copyToCache(fileUri, name) ?: return false

        var attempted = false
        for ((channelIndex, uploader) in pendingDestinations) {
            val success = uploader.uploadFile(localCopy, name)
            attempted = true
            if (success) {
                prefs.markUploaded(id, channelIndex)
                updateNotification("Last uploaded: $name")
            }
            // ব্যর্থ হলে মার্ক করা হচ্ছে না, পরের স্ক্যানে শুধু এই চ্যানেলেই আবার চেষ্টা হবে
        }

        localCopy.delete() // ক্যাশ থেকে মুছে ফেলা, ফোনের আসল ফাইল অক্ষত থাকে
        return attempted
    }

    /** কনটেন্ট URI থেকে ফাইলটা অ্যাপের ক্যাশে কপি করে, কারণ আপলোডের জন্য একটা real File লাগে */
    private fun copyToCache(uri: Uri, displayName: String): File? {
        return try {
            val outFile = File(cacheDir, displayName)
            contentResolver.openInputStream(uri)?.use { input ->
                FileOutputStream(outFile).use { output ->
                    input.copyTo(output)
                }
            }
            outFile
        } catch (e: Exception) {
            null
        }
    }

    private fun buildNotification(text: String): Notification {
        val channel = NotificationChannel(
            CHANNEL_ID, "Backup Service", NotificationManager.IMPORTANCE_LOW
        )
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Syncora")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.stat_sys_upload)
            .setOngoing(true)
            .build()
    }

    private fun updateNotification(text: String) {
        val notification = buildNotification(text)
        getSystemService(NotificationManager::class.java).notify(NOTIF_ID, notification)
    }
}
