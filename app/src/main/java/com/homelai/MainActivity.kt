
package com.homelai.app

import android.app.Activity
import android.os.Bundle
import android.view.View
import android.view.inputmethod.EditorInfo
import android.webkit.*
import android.widget.*
import android.graphics.Color
import android.view.Gravity
import android.view.KeyEvent
import android.view.ViewGroup
import android.widget.LinearLayout.LayoutParams

class MainActivity : Activity() {
    private lateinit var root: FrameLayout
    private lateinit var appWeb: WebView
    private lateinit var browserPanel: LinearLayout
    private lateinit var browserWeb: WebView
    private lateinit var address: EditText
    private lateinit var backButton: Button

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        buildApp()
    }

    private fun buildApp() {
        root = FrameLayout(this)

        appWeb = WebView(this).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.allowFileAccess = true
            webViewClient = WebViewClient()
            webChromeClient = WebChromeClient()
            addJavascriptInterface(Bridge(), "HomelAI")
            loadUrl("file:///android_asset/index.html")
        }

        root.addView(appWeb, FrameLayout.LayoutParams(-1, -1))

        buildBrowser()
        root.addView(browserPanel, FrameLayout.LayoutParams(-1, -1))
        browserPanel.visibility = View.GONE

        setContentView(root)
    }

    private fun buildBrowser() {
        browserPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.rgb(16, 19, 27))
        }

        val toolbar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(6, 8, 6, 8)
            setBackgroundColor(Color.rgb(23, 28, 40))
        }

        fun button(label: String, action: () -> Unit): Button =
            Button(this).apply {
                text = label
                isAllCaps = false
                setOnClickListener { action() }
                minWidth = 42
                setPadding(4, 0, 4, 0)
            }

        backButton = button("‹") {
            if (browserWeb.canGoBack()) browserWeb.goBack()
        }

        toolbar.addView(backButton, LayoutParams(48, 48))

        address = EditText(this).apply {
            isSingleLine = true
            textSize = 14f
            hint = "Адрес или поисковый запрос"
            setTextColor(Color.WHITE)
            setHintTextColor(Color.LTGRAY)
            setPadding(10, 0, 10, 0)
            imeOptions = EditorInfo.IME_ACTION_GO
            setBackgroundColor(Color.rgb(38, 49, 70))

            setOnEditorActionListener { _, actionId, event ->
                if (
                    actionId == EditorInfo.IME_ACTION_GO ||
                    event?.keyCode == KeyEvent.KEYCODE_ENTER
                ) {
                    navigate(address.text.toString())
                    true
                } else {
                    false
                }
            }
        }

        toolbar.addView(address, LayoutParams(0, 48, 1f))

        toolbar.addView(
            button("Перейти") {
                navigate(address.text.toString())
            },
            LayoutParams(-2, 48)
        )

        toolbar.addView(
            button("⌂") {
                browserWeb.loadUrl("https://www.google.com")
            },
            LayoutParams(44, 48)
        )

        toolbar.addView(
            button("✕") {
                closeBrowser()
            },
            LayoutParams(44, 48)
        )

        browserPanel.addView(toolbar)

        browserWeb = WebView(this).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.loadsImagesAutomatically = true
            settings.javaScriptCanOpenWindowsAutomatically = false

            webViewClient = object : WebViewClient() {
                override fun onPageStarted(
                    view: WebView?,
                    url: String?,
                    favicon: android.graphics.Bitmap?
                ) {
                    address.setText(url ?: "")
                    backButton.isEnabled = canGoBack()
                }

                override fun onPageFinished(
                    view: WebView?,
                    url: String?
                ) {
                    address.setText(url ?: "")
                    backButton.isEnabled = canGoBack()
                }
            }

            webChromeClient = WebChromeClient()
        }

        browserPanel.addView(browserWeb, LayoutParams(-1, 0, 1f))
    }

    private fun navigate(raw: String) {
        val value = raw.trim()
        if (value.isEmpty()) return

        val url = when {
            value.startsWith("https://") ||
            value.startsWith("http://") -> value

            value.contains(".") && !value.contains(" ") ->
                "https://$value"

            else ->
                "https://www.google.com/search?q=" +
                java.net.URLEncoder.encode(value, "UTF-8")
        }

        browserWeb.loadUrl(url)
    }

    private fun openBrowser(query: String) {
        browserPanel.visibility = View.VISIBLE
        appWeb.visibility = View.GONE

        if (query.isNotBlank()) {
            navigate(query)
        } else {
            browserWeb.loadUrl("https://www.google.com")
        }
    }

    private fun closeBrowser() {
        browserPanel.visibility = View.GONE
        appWeb.visibility = View.VISIBLE
    }

    inner class Bridge {
        @JavascriptInterface
        fun appVersion() = "0.5"

        @JavascriptInterface
        fun openBrowser(query: String) {
            runOnUiThread { openBrowser(query) }
        }

        @JavascriptInterface
        fun searchWeb(query: String) {
            runOnUiThread { openBrowser(query) }
        }

        @JavascriptInterface
        fun sendMessage(text: String): String {
            val clean = text.trim().take(4000)

            if (clean.isEmpty()) return "Напиши сообщение."

            return "Запрос принят. Для ответа локальной языковой модели пока требуется подключить llama.cpp и GGUF. Интернет-поиск доступен через вкладку «Поиск»; найденные страницы можно читать во встроенном браузере."
        }

        @JavascriptInterface
        fun saveDrawing(dataUrl: String): String {
            return try {
                val prefix = "data:image/png;base64,"

                if (!dataUrl.startsWith(prefix)) {
                    return "Неверный формат изображения."
                }

                val bytes = android.util.Base64.decode(
                    dataUrl.removePrefix(prefix),
                    android.util.Base64.DEFAULT
                )

                val dir = getExternalFilesDir("drawings") ?: filesDir
                val file = java.io.File(
                    dir,
                    "HomelAI_${System.currentTimeMillis()}.png"
                )

                file.writeBytes(bytes)
                "PNG сохранён: ${file.name}"

            } catch (e: Exception) {
                "Не удалось сохранить PNG: ${e.message}"
            }
        }
    }

    @Deprecated("Deprecated in Android")
    override fun onBackPressed() {
        when {
            browserPanel.visibility == View.VISIBLE &&
            browserWeb.canGoBack() -> browserWeb.goBack()

            browserPanel.visibility == View.VISIBLE -> closeBrowser()

            else -> super.onBackPressed()
        }
    }
}
