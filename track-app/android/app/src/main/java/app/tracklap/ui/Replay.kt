package app.tracklap.ui

import android.annotation.SuppressLint
import android.app.Activity
import android.content.ContentValues
import android.content.Context
import android.content.pm.ActivityInfo
import android.os.Environment
import android.provider.MediaStore
import android.util.Base64
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.webkit.WebViewAssetLoader
import java.io.File
import java.io.OutputStream

/**
 * The 3D replay, full screen and sideways. It is the same web page as on a computer, served from the app's own files, so it works without
 * internet once the session's data is here. [data]: the replay JSON file.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun ReplayScreen(data: File, onBack: () -> Unit) {
    val ctx = LocalContext.current
    val activity = ctx as Activity
    DisposableEffect(Unit) {
        val before = activity.requestedOrientation
        activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        val bars = WindowCompat.getInsetsController(activity.window, activity.window.decorView)
        bars.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        bars.hide(WindowInsetsCompat.Type.systemBars())
        onDispose {
            activity.requestedOrientation = before
            bars.show(WindowInsetsCompat.Type.systemBars())
        }
    }
    Box(Modifier.fillMaxSize().background(Ax.Ink)) {
        AndroidView(
            { c ->
                val loader =
                    WebViewAssetLoader.Builder()
                        .addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(c))
                        .addPathHandler("/data/", { _ -> WebResourceResponse("application/json", "utf-8", data.inputStream()) })
                        .build()
                // a test build can be inspected from a computer (chrome://inspect) when the 3D looks wrong on a phone
                if (0 != (c.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE)) WebView.setWebContentsDebuggingEnabled(true)
                WebView(c).apply {
                    // the page's own report (the ground check, a shader that did not compile) goes to the phone's log
                    webChromeClient =
                        object : android.webkit.WebChromeClient() {
                            override fun onConsoleMessage(m: android.webkit.ConsoleMessage): Boolean {
                                android.util.Log.i("Replay", "${m.messageLevel()}: ${m.message()}")
                                return true
                            }
                        }
                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = true
                    settings.mediaPlaybackRequiresUserGesture = false
                    setBackgroundColor(android.graphics.Color.parseColor("#070A1C"))
                    webViewClient =
                        object : WebViewClient() {
                            override fun shouldInterceptRequest(v: WebView, r: WebResourceRequest) = loader.shouldInterceptRequest(r.url)
                        }
                    addJavascriptInterface(VideoSaver(c), "AxiomApp")
                    loadUrl("https://appassets.androidplatform.net/assets/replay/index.html?data=/data/replay.json&app=1")
                }
            },
            Modifier.fillMaxSize(),
        )
        IconButton(
            onBack,
            Modifier.align(Alignment.TopStart)
                .padding(start = 14.dp, top = 18.dp)
                .background(Color(0x99000000), androidx.compose.foundation.shape.CircleShape),
        ) {
            Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back", tint = Color.White)
        }
    }
}

/** Receives the exported MP4 from the page in pieces and saves it to Movies/Axiom. */
private class VideoSaver(private val c: Context) {
    private var out: OutputStream? = null
    private var name = ""

    @JavascriptInterface
    fun startVideo(fileName: String) {
        name = fileName
        val v =
            ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, fileName)
                put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                if (android.os.Build.VERSION.SDK_INT >= 29)
                    put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/Axiom")
            }
        out = c.contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, v)?.let { c.contentResolver.openOutputStream(it) }
    }

    @JavascriptInterface
    fun saveVideo(part: String) {
        out?.write(Base64.decode(part, Base64.DEFAULT))
    }

    @JavascriptInterface
    fun endVideo() {
        out?.close()
        out = null
        android.os.Handler(c.mainLooper).post { Toast.makeText(c, "Saved to Movies/Axiom", Toast.LENGTH_LONG).show() }
    }
}
