package com.homelai.app

import android.app.Activity
import android.app.AlarmManager
import android.app.PendingIntent
import android.app.NotificationChannel
import android.app.NotificationManager
import android.os.Build
import android.os.Bundle
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.view.View
import android.view.inputmethod.EditorInfo
import android.webkit.*
import android.widget.*
import android.graphics.Color
import android.view.Gravity
import android.view.KeyEvent
import android.widget.LinearLayout.LayoutParams
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

class MainActivity : Activity() {
    private lateinit var root: FrameLayout
    private lateinit var appWeb: WebView
    private lateinit var browserPanel: LinearLayout
    private lateinit var browserWeb: WebView
    private lateinit var address: EditText
    private lateinit var backButton: Button
    private val pickModelRequest = 701
    private val prefs by lazy { getSharedPreferences("homelai", MODE_PRIVATE) }
    @Volatile private var nativeReady = false
    @Volatile private var nativeLoading = false
    private val nativeLock = Any()

    private external fun nativeLoadModel(path: String): String
    private external fun nativeGenerate(prompt: String, maxTokens: Int): String
    private external fun nativeUnloadModel()

    companion object {
        private var nativeLibraryLoaded = false
        init {
            try {
                System.loadLibrary("homelai")
                nativeLibraryLoaded = true
            } catch (_: UnsatisfiedLinkError) {
                nativeLibraryLoaded = false
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        buildApp()
        val savedModel = prefs.getString("active_model", "") ?: ""
        if (savedModel.isNotBlank()) {
            Thread {
                val file = File(modelsDir(), savedModel)
                if (file.exists()) {
                    val result = loadNativeModel(file)
                    runOnUiThread {
                        appWeb.evaluateJavascript(
                            "window.onModelsChanged && window.onModelsChanged('${jsEscape(result)}')", null
                        )
                    }
                }
            }.start()
        }
    }

    private fun buildApp() {
        root = FrameLayout(this)
        appWeb = WebView(this).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.allowFileAccess = true
            settings.allowContentAccess = true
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
        backButton = button("‹") { if (browserWeb.canGoBack()) browserWeb.goBack() }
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
                if (actionId == EditorInfo.IME_ACTION_GO || event?.keyCode == KeyEvent.KEYCODE_ENTER) {
                    navigate(address.text.toString()); true
                } else false
            }
        }
        toolbar.addView(address, LayoutParams(0, 48, 1f))
        toolbar.addView(button("Перейти") { navigate(address.text.toString()) }, LayoutParams(-2, 48))
        toolbar.addView(button("⌂") { browserWeb.loadUrl("https://www.google.com") }, LayoutParams(44, 48))
        toolbar.addView(button("✕") { closeBrowser() }, LayoutParams(44, 48))
        browserPanel.addView(toolbar)
        browserWeb = WebView(this).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.loadsImagesAutomatically = true
            settings.javaScriptCanOpenWindowsAutomatically = false
            webViewClient = object : WebViewClient() {
                override fun onPageStarted(view: WebView?, url: String?, favicon: android.graphics.Bitmap?) {
                    address.setText(url ?: "")
                    backButton.isEnabled = canGoBack()
                }
                override fun onPageFinished(view: WebView?, url: String?) {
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
            value.startsWith("https://") || value.startsWith("http://") -> value
            value.contains(".") && !value.contains(" ") -> "https://$value"
            else -> "https://www.google.com/search?q=" + URLEncoder.encode(value, "UTF-8")
        }
        browserWeb.loadUrl(url)
    }

    private fun openBrowser(query: String) {
        browserPanel.visibility = View.VISIBLE
        appWeb.visibility = View.GONE
        if (query.isNotBlank()) navigate(query) else browserWeb.loadUrl("https://www.google.com")
    }

    private fun closeBrowser() {
        browserPanel.visibility = View.GONE
        appWeb.visibility = View.VISIBLE
    }

    private fun loadNativeModel(file: File): String {
        return synchronized(nativeLock) {
            nativeLoading = true
            try {
                if (!nativeLibraryLoaded) {
                    nativeReady = false
                    return "Нативный движок не загрузился. Проверь сборку APK с NDK."
                }
                if (nativeReady) nativeUnloadModel()
                nativeReady = false
                val result = nativeLoadModel(file.absolutePath)
                if (result.startsWith("OK:")) {
                    nativeReady = true
                    "Модель загружена в память: ${file.name}"
                } else {
                    "Не удалось загрузить модель: $result"
                }
            } catch (e: Exception) {
                nativeReady = false
                "Ошибка llama.cpp: ${e.message ?: "неизвестно"}"
            } finally {
                nativeLoading = false
            }
        }
    }

    private fun cloudGenerate(prompt: String): String {
        val base = prefs.getString("cloud_base", "")?.trim().orEmpty().trimEnd('/')
        val key = prefs.getString("cloud_key", "")?.trim().orEmpty()
        val model = prefs.getString("cloud_model", "")?.trim().orEmpty()
        if (base.isBlank() || model.isBlank()) throw IllegalStateException("Укажи адрес API и модель в Настройках.")
        if (!base.startsWith("https://")) throw IllegalArgumentException("Для API используй HTTPS.")
        val endpoint = if (base.endsWith("/v1")) "$base/chat/completions" else "$base/v1/chat/completions"
        val body = JSONObject().put("model", model).put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", prompt))).put("temperature", 0.7).put("max_tokens", 700)
        val conn = URL(endpoint).openConnection() as HttpURLConnection
        try {
            conn.requestMethod = "POST"; conn.connectTimeout = 20000; conn.readTimeout = 90000; conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json")
            if (key.isNotBlank()) conn.setRequestProperty("Authorization", "Bearer $key")
            conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val raw = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            if (code !in 200..299) throw IllegalStateException("API HTTP $code: ${raw.take(250)}")
            val answer = JSONObject(raw).optJSONArray("choices")?.optJSONObject(0)?.optJSONObject("message")?.optString("content").orEmpty()
            if (answer.isBlank()) throw IllegalStateException("Облачный API вернул пустой ответ.")
            return answer
        } finally { conn.disconnect() }
    }
    private fun localGenerate(prompt: String): String = synchronized(nativeLock) {
        val active = prefs.getString("active_model", "") ?: ""
        if (active.isBlank()) return@synchronized "Локальная модель не выбрана. Открой «Модели» и выбери GGUF."
        val file = File(modelsDir(), active)
        if (!file.exists()) return@synchronized "Файл локальной модели не найден. Выбери GGUF заново."
        try {
            if (!nativeReady) { val result = loadNativeModel(file); if (!nativeReady) return@synchronized result }
            nativeGenerate(prompt, 192).ifBlank { "Модель не вернула ответ." }
        } catch (e: Exception) { "Ошибка локальной модели: ${e.message ?: "неизвестно"}" }
    }
    private fun hybridGenerate(prompt: String): String {
        val mode = prefs.getString("ai_mode", "auto") ?: "auto"
        if (mode == "offline") return localGenerate(prompt)
        if (mode == "online") return try { cloudGenerate(prompt) } catch (e: Exception) { "Ошибка облачного ИИ: ${e.message ?: "неизвестно"}. Попробуй Auto или Offline." }
        return try { cloudGenerate(prompt) } catch (_: Exception) { localGenerate(prompt) }
    }
    private fun modelsDir(): File = File(filesDir, "models").apply { mkdirs() }

    private fun modelFiles(): List<File> =
        modelsDir().listFiles()?.filter { it.isFile && it.extension.equals("gguf", true) }?.sortedBy { it.name } ?: emptyList()

    private fun modelsJson(): String {
        val active = prefs.getString("active_model", "") ?: ""
        val arr = JSONArray()
        modelFiles().forEach { f ->
            arr.put(JSONObject().put("name", f.name).put("bytes", f.length()).put("active", f.name == active))
        }
        return arr.toString()
    }

    private fun chooseModelFile() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("application/octet-stream", "application/x-gguf"))
        }
        startActivityForResult(intent, pickModelRequest)
    }

    @Deprecated("Deprecated in Android")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != pickModelRequest || resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        Thread {
            try {
                val name = queryDisplayName(uri).ifBlank { "imported_model.gguf" }
                if (!name.lowercase().endsWith(".gguf")) throw IllegalArgumentException("Выбери файл с расширением .gguf")
                val safeName = name.replace(Regex("[^A-Za-z0-9._() -]"), "_")
                val dest = File(modelsDir(), safeName)
                contentResolver.openInputStream(uri).use { input ->
                    if (input == null) throw IllegalStateException("Не удалось открыть файл")
                    dest.outputStream().use { output -> input.copyTo(output) }
                }
                prefs.edit().putString("active_model", dest.name).apply()
                val loadResult = loadNativeModel(dest)
                runOnUiThread {
                    appWeb.evaluateJavascript(
                        "window.onModelsChanged && window.onModelsChanged('${jsEscape("Модель импортирована. $loadResult")}')", null
                    )
                }
            } catch (e: Exception) {
                runOnUiThread { appWeb.evaluateJavascript("window.onModelsChanged && window.onModelsChanged('Ошибка: ${jsEscape(e.message ?: "импорт")}')", null) }
            }
        }.start()
    }

    private fun queryDisplayName(uri: Uri): String {
        var result = ""
        contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) result = c.getString(0) ?: ""
        }
        return result
    }

    private fun jsEscape(value: String): String =
        value.replace("\\", "\\\\").replace("'", "\\'").replace("\n", " ")

    private fun downloadModel(rawUrl: String) {
        val url = rawUrl.trim()
        if (!url.startsWith("https://", true)) {
            appWeb.evaluateJavascript("window.onModelsChanged && window.onModelsChanged('Для загрузки нужна HTTPS-ссылка.')", null)
            return
        }
        Thread {
            var conn: HttpURLConnection? = null
            try {
                conn = URL(url).openConnection() as HttpURLConnection
                conn.connectTimeout = 20000
                conn.readTimeout = 60000
                conn.instanceFollowRedirects = true
                conn.connect()
                if (conn.responseCode !in 200..299) throw IllegalStateException("HTTP ${conn.responseCode}")
                val fileName = URL(url).path.substringAfterLast('/').ifBlank { "download.gguf" }
                if (!fileName.lowercase().endsWith(".gguf")) throw IllegalArgumentException("Ссылка должна вести на .gguf файл")
                val dest = File(modelsDir(), fileName.replace(Regex("[^A-Za-z0-9._()-]"), "_"))
                conn.inputStream.use { input -> dest.outputStream().use { output -> input.copyTo(output) } }
                prefs.edit().putString("active_model", dest.name).apply()
                val loadResult = loadNativeModel(dest)
                runOnUiThread {
                    appWeb.evaluateJavascript(
                        "window.onModelsChanged && window.onModelsChanged('${jsEscape("Загрузка завершена. $loadResult")}')", null
                    )
                }
            } catch (e: Exception) {
                runOnUiThread { appWeb.evaluateJavascript("window.onModelsChanged && window.onModelsChanged('Ошибка загрузки: ${jsEscape(e.message ?: "неизвестно")}')", null) }
            } finally { conn?.disconnect() }
        }.start()
        appWeb.evaluateJavascript("window.onModelsChanged && window.onModelsChanged('Загрузка началась. Большой GGUF-файл может загружаться долго; не закрывай приложение.')", null)
    }

    inner class Bridge {
        @JavascriptInterface fun appVersion() = "0.9"
        @JavascriptInterface fun getAiConfig(): String = JSONObject().put("mode", prefs.getString("ai_mode", "auto")).put("base", prefs.getString("cloud_base", "")).put("model", prefs.getString("cloud_model", "")).toString()
        @JavascriptInterface fun saveAiConfig(mode: String, base: String, key: String, model: String): String {
            val safeMode = if (mode in listOf("auto", "offline", "online")) mode else "auto"
            prefs.edit().putString("ai_mode", safeMode).putString("cloud_base", base.trim()).apply { if (key.isNotBlank()) putString("cloud_key", key.trim()) }.putString("cloud_model", model.trim()).apply()
            return "Настройки ИИ сохранены. Режим: $safeMode"
        }
        @JavascriptInterface fun openBrowser(query: String) { runOnUiThread { openBrowser(query) } }
        @JavascriptInterface fun searchWeb(query: String) { runOnUiThread { openBrowser(query) } }
        @JavascriptInterface fun sendMessage(text: String) {
            val clean = text.trim().take(4000)
            if (clean.isEmpty()) {
                runOnUiThread { appWeb.evaluateJavascript("window.onAssistantReply && window.onAssistantReply('Напиши сообщение.')", null) }
                return
            }
            if (nativeLoading) {
                runOnUiThread { appWeb.evaluateJavascript("window.onAssistantReply && window.onAssistantReply('Модель ещё загружается. Подожди сообщения о готовности и отправь запрос снова.')", null) }
                return
            }
            Thread {
                val response = hybridGenerate(clean)
                val safeResponse = JSONObject.quote(response)
                runOnUiThread {
                    appWeb.evaluateJavascript("window.onAssistantReply && window.onAssistantReply($safeResponse)", null)
                }
            }.start()
        }
        @JavascriptInterface fun generateDrawing(description: String) {
            val clean = description.trim().take(500)
            if (clean.isEmpty()) return
            if (nativeLoading) {
                runOnUiThread { appWeb.evaluateJavascript("window.onDrawingGenerated && window.onDrawingGenerated('Модель ещё загружается. Подожди её готовности.')", null) }
                return
            }
            Thread {
                val result = synchronized(nativeLock) {
                    val active = prefs.getString("active_model", "") ?: ""
                    val file = File(modelsDir(), active)
                    if (active.isBlank() || !file.exists()) {
                        "Сначала загрузи GGUF-модель во вкладке «Модели»."
                    } else {
                        try {
                            if (!nativeReady) {
                                val loadResult = loadNativeModel(file)
                                if (!nativeReady) return@synchronized loadResult
                            }
                            val drawingPrompt = "Создай рисунок по описанию: $clean. Верни ТОЛЬКО JSON без markdown в формате {\"commands\":[...]}. Координаты x,y и размеры используй от 0 до 1000. Разрешены команды: line с x1,y1,x2,y2,color,width; rect с x,y,w,h,color,fill (true/false); circle с x,y,r,color,fill (true/false); text с x,y,text,color,size. До 45 команд. Цвет только #RRGGBB. Рисуй подробно, но экономно."
                            nativeGenerate(drawingPrompt, 384).ifBlank { "Модель не создала команды рисунка." }
                        } catch (e: Exception) {
                            "Ошибка рисования: ${e.message ?: "неизвестно"}"
                        }
                    }
                }
                val quoted = JSONObject.quote(result)
                runOnUiThread { appWeb.evaluateJavascript("window.onDrawingGenerated && window.onDrawingGenerated($quoted)", null) }
            }.start()
        }

        @JavascriptInterface fun scheduleWhatsAppMessage(phoneRaw: String, messageRaw: String, hour: Int, minute: Int): String {
            val phone = phoneRaw.filter { it.isDigit() }
            val message = messageRaw.trim().take(1000)
            if (phone.length !in 8..15) return "Укажи номер WhatsApp в международном формате, только цифры."
            if (message.isBlank()) return "Напиши текст сообщения."
            if (hour !in 0..23 || minute !in 0..59) return "Проверь время."
            return try {
                val whenToSend = java.util.Calendar.getInstance().apply {
                    set(java.util.Calendar.HOUR_OF_DAY, hour)
                    set(java.util.Calendar.MINUTE, minute)
                    set(java.util.Calendar.SECOND, 0)
                    set(java.util.Calendar.MILLISECOND, 0)
                    if (timeInMillis <= System.currentTimeMillis()) add(java.util.Calendar.DAY_OF_YEAR, 1)
                }
                val alarmIntent = Intent(this@MainActivity, WhatsAppReminderReceiver::class.java).apply {
                    putExtra("phone", phone)
                    putExtra("message", message)
                }
                val pending = PendingIntent.getBroadcast(
                    this@MainActivity, 8040, alarmIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
                val alarm = getSystemService(Context.ALARM_SERVICE) as AlarmManager
                alarm.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, whenToSend.timeInMillis, pending)
                if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                    runOnUiThread { requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 902) }
                }
                "Напоминание создано на ${String.format("%02d:%02d", hour, minute)}. В это время HomelAI откроет WhatsApp с готовым текстом; отправку нужно подтвердить нажатием кнопки."
            } catch (e: Exception) {
                "Не удалось создать напоминание: ${e.message ?: "ошибка"}"
            }
        }

        @JavascriptInterface fun chooseModel() { runOnUiThread { chooseModelFile() } }
        @JavascriptInterface fun getModels(): String = modelsJson()
        @JavascriptInterface fun selectModel(name: String): String {
            val file = File(modelsDir(), name)
            if (!file.exists() || file.extension.lowercase() != "gguf") return "Файл не найден."
            prefs.edit().putString("active_model", file.name).apply()
            Thread {
                val result = loadNativeModel(file)
                val message = JSONObject.quote("Модель: $result")
                runOnUiThread {
                    appWeb.evaluateJavascript("window.onModelsChanged && window.onModelsChanged($message)", null)
                }
            }.start()
            return "Запуск модели начался. Это может занять некоторое время."
        }
        @JavascriptInterface fun deleteModel(name: String): String {
            val file = File(modelsDir(), name)
            if (!file.exists()) return "Файл не найден."
            val deleted = file.delete()
            if (prefs.getString("active_model", "") == name) {
                synchronized(nativeLock) {
                    if (nativeReady && nativeLibraryLoaded) nativeUnloadModel()
                    nativeReady = false
                    prefs.edit().remove("active_model").apply()
                }
            }
            return if (deleted) "Удалена: $name" else "Не удалось удалить файл."
        }
        @JavascriptInterface fun downloadModel(url: String) { runOnUiThread { downloadModel(url) } }
        @JavascriptInterface fun saveDrawing(dataUrl: String): String {
            return try {
                val prefix = "data:image/png;base64,"
                if (!dataUrl.startsWith(prefix)) return "Неверный формат изображения."
                val bytes = android.util.Base64.decode(dataUrl.removePrefix(prefix), android.util.Base64.DEFAULT)
                val dir = getExternalFilesDir("drawings") ?: filesDir
                val file = File(dir, "HomelAI_${System.currentTimeMillis()}.png")
                file.writeBytes(bytes)
                "PNG сохранён: ${file.name}"
            } catch (e: Exception) { "Не удалось сохранить PNG: ${e.message}" }
        }
    }

    @Deprecated("Deprecated in Android")
    override fun onBackPressed() {
        when {
            browserPanel.visibility == View.VISIBLE && browserWeb.canGoBack() -> browserWeb.goBack()
            browserPanel.visibility == View.VISIBLE -> closeBrowser()
            else -> super.onBackPressed()
        }
    }
}
