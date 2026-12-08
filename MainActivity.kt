package com.doha.devilsarcade

import android.annotation.SuppressLint
import android.app.AlertDialog
import android.content.Context
import android.graphics.Color
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.text.InputType
import android.view.Gravity
import android.view.ViewGroup
import android.webkit.*
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import kotlin.concurrent.thread

class MainActivity : AppCompatActivity(), TextToSpeech.OnInitListener {

    private lateinit var webView: WebView
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var pendingSpeech: String? = null
    private val prefs by lazy { getSharedPreferences("devils_arcade_prefs", Context.MODE_PRIVATE) }
    private val syncDir by lazy { File(filesDir, "www_sync").apply { mkdirs() } }

    private fun getServerUrl(): String {
        val raw = prefs.getString("server_url", "") ?: ""
        return raw.trim().trimEnd('/')
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        tts = TextToSpeech(this, this)

        val rootLayout = FrameLayout(this).apply {
            setBackgroundColor(Color.parseColor("#0B0C10"))
        }

        webView = WebView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.allowFileAccess = true
            settings.allowFileAccessFromFileURLs = true
            settings.allowUniversalAccessFromFileURLs = true
            settings.mediaPlaybackRequiresUserGesture = false
            settings.mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW

            addJavascriptInterface(AndroidBridge(), "AndroidBridge")

            webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView?, url: String?) {
                    super.onPageFinished(view, url)
                    val base = getServerUrl()
                    val apiBase = if (base.isNotEmpty()) "$base/" else ""
                    evaluateJavascript("window.ARCADE_API_BASE = ${JSONObject.quote(apiBase)};", null)
                }
            }
            webChromeClient = WebChromeClient()
        }

        // Small floating server settings button at bottom-left
        val settingsBtn = Button(this).apply {
            text = "⚙ 서버"
            textSize = 11f
            setTextColor(Color.parseColor("#E5B84B"))
            setBackgroundColor(Color.parseColor("#CC141720"))
            setPadding(20, 8, 20, 8)
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM or Gravity.START
            ).apply {
                setMargins(18, 0, 0, 18)
            }
            setOnClickListener { showServerDialog() }
        }

        rootLayout.addView(webView)
        rootLayout.addView(settingsBtn)
        setContentView(rootLayout)

        loadLocalSite()
        syncContentFromServer()
    }

    private fun loadLocalSite() {
        val syncedIndex = File(syncDir, "index.html")
        val syncedGames = File(syncDir, "games.js")
        val syncedOnline = File(syncDir, "online.js")
        if (syncedIndex.exists() && syncedGames.exists() && syncedOnline.exists()) {
            webView.loadUrl("file://${syncedIndex.absolutePath}")
        } else {
            webView.loadUrl("file:///android_asset/www/index.html")
        }
    }

    private fun syncContentFromServer() {
        val base = getServerUrl()
        if (base.isEmpty()) return

        thread {
            try {
                val verJson = fetchText("$base/api/version") ?: return@thread
                val remoteVer = JSONObject(verJson).optString("app_version", "")
                if (remoteVer.isEmpty()) return@thread

                val localVer = prefs.getString("synced_version", "") ?: ""
                if (remoteVer == localVer) return@thread

                val files = listOf("index.html", "games.js", "online.js")
                val downloaded = mutableMapOf<String, String>()
                for (name in files) {
                    val content = fetchText("$base/$name") ?: return@thread
                    downloaded[name] = content
                }

                for ((name, content) in downloaded) {
                    File(syncDir, name).writeText(content, Charsets.UTF_8)
                }
                prefs.edit().putString("synced_version", remoteVer).apply()

                runOnUiThread {
                    Toast.makeText(this, "✨ 새 게임 콘텐츠 동기화 완료! 새로고침합니다.", Toast.LENGTH_SHORT).show()
                    loadLocalSite()
                }
            } catch (_: Exception) {
                // Offline or server sleeping: stay on built-in offline games seamlessly
            }
        }
    }

    private fun fetchText(urlStr: String): String? {
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            connectTimeout = 5000
            readTimeout = 8000
        }
        return try {
            if (conn.responseCode in 200..299) {
                conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            } else null
        } finally {
            conn.disconnect()
        }
    }

    private fun showServerDialog() {
        val input = EditText(this).apply {
            hint = "https://내서버주소.onrender.com"
            inputType = InputType.TYPE_TEXT_VARIATION_URI
            setText(getServerUrl())
        }
        AlertDialog.Builder(this)
            .setTitle("온라인 서버 주소 설정")
            .setMessage("기존 Render 사이트 주소를 입력하면 온라인 멀티플레이와 콘텐츠 자동 동기화가 연결됩니다.")
            .setView(input)
            .setPositiveButton("저장 및 동기화") { _, _ ->
                prefs.edit().putString("server_url", input.text.toString().trim().trimEnd('/')).apply()
                loadLocalSite()
                syncContentFromServer()
            }
            .setNegativeButton("취소", null)
            .show()
    }

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            tts?.language = Locale.US
            tts?.setPitch(0.62f)
            tts?.setSpeechRate(0.78f)
            ttsReady = true
            pendingSpeech?.let {
                tts?.speak(it, TextToSpeech.QUEUE_FLUSH, null, "intro")
                pendingSpeech = null
            }
        }
    }

    override fun onDestroy() {
        tts?.stop()
        tts?.shutdown()
        super.onDestroy()
    }

    inner class AndroidBridge {
        @JavascriptInterface
        fun openServerSettings() {
            runOnUiThread { showServerDialog() }
        }

        @JavascriptInterface
        fun speakIntro(text: String) {
            runOnUiThread {
                if (ttsReady) {
                    tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "intro")
                } else {
                    pendingSpeech = text
                }
            }
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (webView.canGoBack()) webView.goBack() else super.onBackPressed()
    }
}
