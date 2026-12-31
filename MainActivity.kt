package com.mutap.saga

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.Settings
import android.util.Base64
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.webkit.JavascriptInterface
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebView
import org.json.JSONArray
import java.io.File
import java.util.ArrayList
import java.io.FileOutputStream
import java.io.RandomAccessFile

class MainActivity : Activity() {
    private lateinit var web: WebView
    private var chooser: ValueCallback<Array<Uri>>? = null

    // files the player opened with "Open with" / share (.mts mutaps, .msr replays): copied here, then the game reads them through the bridge
    private class Inc(val name: String, val f: File)
    private val pend = ArrayList<Inc>()

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        // use the area beside the camera notch / punch hole too
        if (Build.VERSION.SDK_INT >= 28) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        fastestScreen()
        web = WebView(this)
        setContentView(web)
        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true
        web.settings.mediaPlaybackRequiresUserGesture = false
        web.addJavascriptInterface(Bridge(), "MutapNative")
        web.webChromeClient = object : WebChromeClient() {
            // lets the game's "Import music", "Background" and "Import" buttons open the file picker
            override fun onShowFileChooser(w: WebView, cb: ValueCallback<Array<Uri>>, p: FileChooserParams): Boolean {
                chooser?.onReceiveValue(null)
                chooser = cb
                return try { startActivityForResult(p.createIntent(), 7); true } catch (e: Exception) { chooser = null; false }
            }
        }
        web.loadUrl("file:///android_asset/mutap-saga.html")
        goFullScreen()
        try { File(cacheDir, "incoming").listFiles()?.forEach { it.delete() } } catch (e: Exception) { }
        takeIntent(intent)
    }

    // the app is already open and the player taps another .mts / .msr file
    override fun onNewIntent(intent: Intent?) {
        if (intent == null) return
        super.onNewIntent(intent)
        setIntent(intent)
        takeIntent(intent)
    }

    // copies the file of an "Open with" (view) or share (send) intent into the app's cache, then tells the game to pick it up
    @Suppress("DEPRECATION")
    private fun takeIntent(i: Intent?) {
        if (i == null) return
        val act = i.action
        if (act != Intent.ACTION_VIEW && act != Intent.ACTION_SEND) return
        val u: Uri? = if (act == Intent.ACTION_VIEW) i.data else i.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)
        if (u == null) return
        i.action = null
        Thread {
            try {
                var name = ""
                if (u.scheme == "content") {
                    try {
                        contentResolver.query(u, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                            if (c.moveToFirst()) { name = c.getString(0) ?: "" }
                        }
                    } catch (e: Exception) { }
                }
                if (name.isEmpty()) name = u.lastPathSegment ?: "incoming"
                name = name.substringAfterLast('/').replace(Regex("[\\\\/:*?\"<>|]"), "_")
                if (name.isEmpty()) name = "incoming"
                val dir = File(cacheDir, "incoming")
                dir.mkdirs()
                val f = File(dir, System.currentTimeMillis().toString() + "_" + name)
                val ins = contentResolver.openInputStream(u) ?: throw java.io.IOException("no data")
                ins.use { s -> FileOutputStream(f).use { o -> s.copyTo(o) } }
                synchronized(pend) { pend.add(Inc(name, f)) }
                runOnUiThread {
                    try { web.evaluateJavascript("window.mtIncoming&&window.mtIncoming()", null) } catch (e: Exception) { }
                }
            } catch (e: Throwable) {
            }
        }.start()
    }

    // asks Android to run this app at the screen's fastest refresh rate (90, 120, 144 Hz...) instead of the usual 60 Hz.
    // Only modes with the same resolution as now are considered, so the picture never changes size.
    @Suppress("DEPRECATION")
    private fun fastestScreen() {
        if (Build.VERSION.SDK_INT < 23) return
        try {
            val d = windowManager.defaultDisplay
            val cur = d.mode
            var best: android.view.Display.Mode? = null
            for (m in d.supportedModes) {
                if (m.physicalWidth == cur.physicalWidth && m.physicalHeight == cur.physicalHeight &&
                    (best == null || m.refreshRate > best.refreshRate)) best = m
            }
            val b = best ?: return
            window.attributes = window.attributes.apply {
                preferredDisplayModeId = b.modeId
                preferredRefreshRate = b.refreshRate
            }
        } catch (e: Throwable) {
        }
    }

    // the bars can come back after the keyboard, file picker or Settings, so hide them again each time the game regains focus
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) goFullScreen()
    }

    // hides the status and navigation bars; a swipe from the edge shows them for a moment
    @Suppress("DEPRECATION")
    private fun goFullScreen() {
        if (Build.VERSION.SDK_INT >= 30) {
            window.setDecorFitsSystemWindows(false)
            window.insetsController?.let {
                it.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                it.hide(WindowInsets.Type.systemBars())
            }
        } else {
            window.decorView.systemUiVisibility = (View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                or View.SYSTEM_UI_FLAG_FULLSCREEN
                or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION)
        }
    }

    @Suppress("DEPRECATION")
    override fun onActivityResult(rc: Int, res: Int, d: Intent?) {
        if (rc == 7) {
            chooser?.onReceiveValue(WebChromeClient.FileChooserParams.parseResult(res, d))
            chooser = null
        } else super.onActivityResult(rc, res, d)
    }

    inner class Bridge {
        // only paths under /storage/ are allowed (/sdcard resolves to /storage/emulated/0)
        private fun f(p: String): File? = try {
            val c = File(p).canonicalFile
            if (c.path.startsWith("/storage/")) c else null
        } catch (e: Exception) { null }

        @JavascriptInterface
        fun hasAccess(): Boolean =
            if (Build.VERSION.SDK_INT >= 30) Environment.isExternalStorageManager()
            else checkSelfPermission(android.Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED

        // opens Settings > All files access for this app
        @JavascriptInterface
        fun requestAccess() {
            runOnUiThread {
                if (Build.VERSION.SDK_INT >= 30) {
                    try {
                        startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$packageName")))
                    } catch (e: Exception) {
                        startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
                    }
                } else {
                    requestPermissions(arrayOf(
                        android.Manifest.permission.READ_EXTERNAL_STORAGE,
                        android.Manifest.permission.WRITE_EXTERNAL_STORAGE), 8)
                }
            }
        }

        // the game's Exit button: closes the app and removes it from the recent apps list
        @JavascriptInterface fun exitApp() { runOnUiThread { finishAndRemoveTask() } }

        @JavascriptInterface fun root(): String = Environment.getExternalStorageDirectory().canonicalPath

        @JavascriptInterface
        fun ensure(p: String): Boolean = try {
            val d = f(p); d != null && (d.isDirectory || d.mkdirs()) && d.isDirectory
        } catch (e: Exception) { false }

        @JavascriptInterface fun isDir(p: String): Boolean = f(p)?.isDirectory == true

        @JavascriptInterface
        fun list(p: String): String {
            val a = JSONArray()
            f(p)?.listFiles()?.sortedBy { it.name }?.forEach { a.put(JSONArray().put(it.name).put(it.isDirectory)) }
            return a.toString()
        }

        @JavascriptInterface fun size(p: String): String = (f(p)?.length() ?: 0L).toString()

        @JavascriptInterface
        fun read(p: String, off: Double, len: Double): String = try {
            val file = f(p)!!
            RandomAccessFile(file, "r").use { r ->
                r.seek(off.toLong())
                val buf = ByteArray(len.toInt())
                val n = r.read(buf)
                if (n <= 0) "" else Base64.encodeToString(buf, 0, n, Base64.NO_WRAP)
            }
        } catch (e: Exception) { "" }

        // the reason the last write failed, so the game can show it instead of just "failed"
        @Volatile private var lastErr = ""
        @JavascriptInterface fun lastError(): String = lastErr

        // free space on the phone, in bytes
        @JavascriptInterface fun free(): String = Environment.getExternalStorageDirectory().usableSpace.toString()

        @JavascriptInterface
        fun write(p: String, data: String, append: Boolean): Boolean = try {
            val file = f(p) ?: throw java.io.IOException("path not allowed: $p")
            file.parentFile?.let { if (!it.isDirectory) it.mkdirs() }
            val bytes = Base64.decode(data, Base64.DEFAULT)
            try {
                FileOutputStream(file, append).use { it.write(bytes) }
            } catch (e: java.io.FileNotFoundException) {
                // an old file left by an earlier install may refuse to be overwritten: replace it
                if (!append && file.exists() && file.delete()) FileOutputStream(file, false).use { it.write(bytes) } else throw e
            }
            lastErr = ""
            true
        } catch (e: Throwable) {
            lastErr = e.message ?: e.javaClass.simpleName
            false
        }

        // tells Android's file index about a new or deleted file, so file manager apps (and a PC over USB) list it
        @JavascriptInterface
        fun scan(p: String) {
            f(p)?.let { MediaScannerConnection.scanFile(applicationContext, arrayOf(it.path), null, null) }
        }

        // moves or renames a file or folder (used to rename the old Mutap:Saga folder to Mutap)
        @JavascriptInterface
        fun move(from: String, to: String): Boolean = try {
            val a = f(from)
            val b = f(to)
            a != null && b != null && a.exists() && !b.exists() &&
                (b.parentFile?.let { it.isDirectory || it.mkdirs() } ?: true) && a.renameTo(b)
        } catch (e: Exception) { false }

        @JavascriptInterface fun remove(p: String): Boolean = try { f(p)?.delete() == true } catch (e: Exception) { false }

        // files opened from outside (Open with / share): a list of [name, size], then the bytes in pieces as base64, then "done" for the ones that were read
        @JavascriptInterface
        fun incoming(): String {
            val a = JSONArray()
            synchronized(pend) { for (x in pend) a.put(JSONArray().put(x.name).put(x.f.length())) }
            return a.toString()
        }

        @JavascriptInterface
        fun incomingRead(i: Double, off: Double, len: Double): String = try {
            val inc = synchronized(pend) { pend[i.toInt()] }
            RandomAccessFile(inc.f, "r").use { r ->
                r.seek(off.toLong())
                val buf = ByteArray(len.toInt())
                val n = r.read(buf)
                if (n <= 0) "" else Base64.encodeToString(buf, 0, n, Base64.NO_WRAP)
            }
        } catch (e: Exception) { "" }

        @JavascriptInterface
        fun incomingDone(n: Double) {
            synchronized(pend) {
                var k = n.toInt()
                while (k > 0 && pend.isNotEmpty()) {
                    try { pend[0].f.delete() } catch (e: Exception) { }
                    pend.removeAt(0)
                    k--
                }
            }
        }

        // update: downloads the new APK with Android's download manager (it shows a notification, the player taps it to install)
        @JavascriptInterface
        fun downloadUpdate(url: String, name: String): Boolean {
            if (!(url.startsWith("http://") || url.startsWith("https://"))) return false
            return try {
                val safe = name.replace(Regex("[^A-Za-z0-9._-]"), "_").ifEmpty { "MutapSaga-update.apk" }
                val req = android.app.DownloadManager.Request(Uri.parse(url))
                req.setTitle(safe)
                req.setMimeType("application/vnd.android.package-archive")
                req.setNotificationVisibility(android.app.DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                req.setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, safe)
                val dm = getSystemService(android.content.Context.DOWNLOAD_SERVICE) as android.app.DownloadManager
                dm.enqueue(req)
                true
            } catch (e: Exception) { false }
        }

        // update: opens a web link (the GitHub page) in the phone's browser
        @JavascriptInterface
        fun openUrl(url: String): Boolean {
            if (!(url.startsWith("http://") || url.startsWith("https://"))) return false
            return try {
                runOnUiThread {
                    try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) } catch (e: Exception) { }
                }
                true
            } catch (e: Exception) { false }
        }
    }
}
