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
import java.io.FileOutputStream
import java.io.RandomAccessFile

class MainActivity : Activity() {
    private lateinit var web: WebView
    private var chooser: ValueCallback<Array<Uri>>? = null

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

        @JavascriptInterface
        fun write(p: String, data: String, append: Boolean): Boolean = try {
            val file = f(p)!!
            FileOutputStream(file, append).use { it.write(Base64.decode(data, Base64.DEFAULT)) }
            true
        } catch (e: Exception) { false }

        // tells Android's file index about a new or deleted file, so file manager apps (and a PC over USB) list it
        @JavascriptInterface
        fun scan(p: String) {
            f(p)?.let { MediaScannerConnection.scanFile(applicationContext, arrayOf(it.path), null, null) }
        }

        @JavascriptInterface fun remove(p: String): Boolean = try { f(p)?.delete() == true } catch (e: Exception) { false }
    }
}
