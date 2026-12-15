package com.homelai

import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

data class ChatLine(val user: Boolean, val text: String)

class MainActivity : ComponentActivity() {
    private val modelFile by lazy { File(filesDir, "homelai-model.gguf") }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val prefs = getSharedPreferences("homelai", MODE_PRIVATE)
        setContent {
            var modelReady by remember { mutableStateOf(modelFile.exists()) }
            var busy by remember { mutableStateOf(false) }
            var input by remember { mutableStateOf("") }
            var status by remember { mutableStateOf(if (modelReady) "Модель найдена" else "Модель не выбрана") }
            val messages = remember { mutableStateListOf<ChatLine>() }

            val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
                if (uri != null) {
                    busy = true
                    status = "Копирование модели…"
                    lifecycleScope.launch {
                        val result = withContext(Dispatchers.IO) {
                            try {
                                contentResolver.openInputStream(uri)?.use { source ->
                                    modelFile.outputStream().use { target -> source.copyTo(target) }
                                } ?: error("Не удалось открыть файл")
                                if (modelFile.length() < 1_000_000) error("Файл слишком маленький")
                                true
                            } catch (e: Exception) {
                                modelFile.delete()
                                false
                            }
                        }
                        modelReady = result
                        busy = false
                        status = if (result) "Модель загружена: ${modelFile.length() / 1_000_000} МБ" else "Ошибка копирования модели"
                    }
                }
            }

            MaterialTheme(colorScheme = darkColorScheme(
                primary = Color(0xFF00D6B2),
                background = Color(0xFF090D12),
                surface = Color(0xFF111923)
            )) {
                Column(Modifier.fillMaxSize().background(Color(0xFF090D12)).padding(16.dp)) {
                    Text("HomelAI", color = Color(0xFF00D6B2), fontSize = 28.sp)
                    Text("Локальный ИИ • версия 0.1", color = Color.LightGray, fontSize = 13.sp)
                    Spacer(Modifier.height(12.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(status, color = Color.LightGray, modifier = Modifier.weight(1f), fontSize = 12.sp)
                        Button(onClick = { picker.launch(arrayOf("application/octet-stream", "*/*")) },
                            enabled = !busy) { Text("Выбрать GGUF") }
                    }
                    Text("Подходящая модель: Qwen2.5-0.5B-Instruct GGUF Q4_K_M",
                        color = Color.Gray, fontSize = 11.sp)
                    Spacer(Modifier.height(12.dp))
                    LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(messages) { line ->
                            Surface(
                                color = if (line.user) Color(0xFF173B3A) else Color(0xFF17212C),
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(Modifier.padding(12.dp)) {
                                    Text(if (line.user) "Ты" else "HomelAI",
                                        color = Color(0xFF00D6B2), fontSize = 12.sp)
                                    Spacer(Modifier.height(4.dp))
                                    Text(line.text, color = Color.White)
                                }
                            }
                        }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        BasicTextField(
                            value = input, onValueChange = { input = it },
                            modifier = Modifier.weight(1f).background(Color(0xFF17212C),
                                RoundedCornerShape(12.dp)).padding(12.dp),
                            textStyle = androidx.compose.ui.text.TextStyle(color = Color.White, fontSize = 16.sp),
                            decorationBox = { inner ->
                                if (input.isEmpty()) Text("Напиши сообщение…", color = Color.Gray)
                                inner()
                            }
                        )
                        Spacer(Modifier.width(8.dp))
                        Button(enabled = modelReady && !busy && input.isNotBlank(), onClick = {
                            val question = input.trim()
                            input = ""
                            messages.add(ChatLine(true, question))
                            busy = true
                            messages.add(ChatLine(false, "Думаю…"))
                            lifecycleScope.launch {
                                val answer = withContext(Dispatchers.IO) {
                                    try {
                                        val history = messages.dropLast(1).takeLast(8).joinToString("\n") {
                                            (if (it.user) "Пользователь: " else "Ассистент: ") + it.text
                                        }
                                        val prompt = "<|im_start|>system\nТы HomelAI, полезный локальный помощник. Отвечай по-русски, ясно и честно.<|im_end|>\n" +
                                            history + "\n<|im_start|>assistant\n"
                                        NativeLlm.generate(modelFile.absolutePath, prompt, 180).trim()
                                            .ifBlank { "Модель не вернула ответ." }
                                    } catch (e: Exception) { "Ошибка ИИ: ${e.message ?: "неизвестная ошибка"}" }
                                }
                                if (messages.isNotEmpty()) messages.removeAt(messages.lastIndex)
                                messages.add(ChatLine(false, answer))
                                busy = false
                            }
                        }) { Text("➤") }
                    }
                    if (busy) Text("Обработка… Не закрывай приложение.", color = Color.Gray, fontSize = 11.sp)
                }
            }
        }
    }
}
