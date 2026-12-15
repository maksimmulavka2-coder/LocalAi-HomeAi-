package com.homelai

import android.graphics.BitmapFactory
import com.googlecode.tesseract.android.TessBaseAPI
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

private val Mint = Color(0xFF18D7B2)
private val Background = Color(0xFF080D13)
private val Panel = Color(0xFF121C26)
private val Muted = Color(0xFF91A0AE)

data class ChatLine(val user: Boolean, val text: String)
data class LibraryEntry(val name: String, val file: File, val image: Boolean)

class MainActivity : ComponentActivity() {
    private val modelFile by lazy { File(filesDir, "homelai-model.gguf") }
    private val libraryDir by lazy { File(filesDir, "library").apply { mkdirs() } }

    private fun recognizePhoto(uri: Uri): String {
        val dataDir = File(filesDir, "tessdata").apply { mkdirs() }
        for (lang in listOf("rus", "eng")) {
            val trained = File(dataDir, "$lang.traineddata")
            if (!trained.exists()) {
                assets.open("tessdata/$lang.traineddata").use { input ->
                    trained.outputStream().use { output -> input.copyTo(output) }
                }
            }
        }
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
        var sample = 1
        while (options.outWidth / sample > 1800 || options.outHeight / sample > 1800) sample *= 2
        val bitmapOptions = BitmapFactory.Options().apply { inSampleSize = sample.coerceAtLeast(1) }
        val bitmap = contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bitmapOptions) }
            ?: return "Не удалось открыть фотографию."
        val api = TessBaseAPI()
        return try {
            if (!api.init(filesDir.absolutePath, "rus+eng")) return "Не удалось запустить распознавание текста."
            api.setImage(bitmap)
            api.getUTF8Text()?.trim()?.take(3000).orEmpty().ifBlank { "На фото не удалось распознать текст. Попробуй сделать снимок ровнее и ближе." }
        } finally {
            api.end()
            bitmap.recycle()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            var tab by remember { mutableIntStateOf(0) }
            var modelReady by remember { mutableStateOf(modelFile.exists()) }
            var status by remember { mutableStateOf(if (modelReady) "Локальная модель готова" else "Модель ещё не выбрана") }
            var busy by remember { mutableStateOf(false) }
            var input by remember { mutableStateOf("") }
            var attachedPhoto by remember { mutableStateOf<Uri?>(null) }
            var attachedBitmap by remember { mutableStateOf<android.graphics.Bitmap?>(null) }
            val messages = remember { mutableStateListOf<ChatLine>() }
            val library = remember { mutableStateListOf<LibraryEntry>() }

            fun refreshLibrary() {
                library.clear()
                libraryDir.listFiles()?.filter { it.isFile }?.sortedBy { it.name.lowercase() }?.forEach {
                    library.add(LibraryEntry(it.name, it, it.extension.lowercase() in listOf("jpg","jpeg","png","webp")))
                }
            }
            LaunchedEffect(Unit) { refreshLibrary() }

            fun displayName(uri: Uri): String {
                var name = "document_${System.currentTimeMillis()}"
                contentResolver.query(uri, null, null, null, null)?.use { c ->
                    if (c.moveToFirst()) {
                        val i = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        if (i >= 0) name = c.getString(i) ?: name
                    }
                }
                return name
            }
            suspend fun saveUri(uri: Uri): File? = withContext(Dispatchers.IO) {
                try {
                    val rawName = displayName(uri).replace(Regex("[^A-Za-zА-Яа-яЁё0-9._ -]"), "_")
                    val out = File(libraryDir, "${System.currentTimeMillis()}_$rawName")
                    contentResolver.openInputStream(uri)?.use { src ->
                        out.outputStream().use { dst -> src.copyTo(dst) }
                    } ?: return@withContext null
                    out
                } catch (_: Exception) { null }
            }

            val modelPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
                if (uri != null) {
                    busy = true
                    status = "Копирую модель…"
                    lifecycleScope.launch {
                        val ok = withContext(Dispatchers.IO) {
                            try {
                                contentResolver.openInputStream(uri)?.use { src ->
                                    modelFile.outputStream().use { dst -> src.copyTo(dst) }
                                } ?: error("Не удалось открыть файл")
                                modelFile.length() > 1_000_000
                            } catch (_: Exception) { modelFile.delete(); false }
                        }
                        modelReady = ok
                        status = if (ok) "Модель загружена • ${modelFile.length()/1_000_000} МБ" else "Не удалось загрузить GGUF"
                        busy = false
                    }
                }
            }
            val photoPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
                if (uri != null) {
                    attachedPhoto = uri
                    lifecycleScope.launch {
                        attachedBitmap = withContext(Dispatchers.IO) {
                            try { contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it) } }
                            catch (_: Exception) { null }
                        }
                    }
                }
            }
            val libraryPhotoPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
                if (uri != null) lifecycleScope.launch {
                    val saved = saveUri(uri); refreshLibrary()
                    status = if (saved != null) "Фото сохранено в библиотеку" else "Не удалось сохранить фото"
                }
            }
            val documentPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
                if (uri != null) lifecycleScope.launch {
                    val saved = saveUri(uri); refreshLibrary()
                    status = if (saved != null) "Файл добавлен: ${saved.name}" else "Не удалось добавить файл"
                }
            }

            MaterialTheme(colorScheme = darkColorScheme(
                primary = Mint, onPrimary = Color(0xFF00382F),
                background = Background, surface = Panel, onBackground = Color.White,
                onSurface = Color.White, secondary = Color(0xFF75E7D0)
            )) {
                Scaffold(containerColor = Background, bottomBar = {
                    NavigationBar(containerColor = Color(0xFF101923), contentColor = Mint) {
                        NavigationBarItem(tab == 0, { tab = 0 }, icon = { Icon(Icons.Default.ChatBubbleOutline, null) }, label = { Text("Чат") })
                        NavigationBarItem(tab == 1, { tab = 1 }, icon = { Icon(Icons.Default.MenuBook, null) }, label = { Text("Библиотека") })
                        NavigationBarItem(tab == 2, { tab = 2 }, icon = { Icon(Icons.Default.School, null) }, label = { Text("Обучение") })
                    }
                }) { padding ->
                    Column(Modifier.fillMaxSize().padding(padding)) {
                        Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.size(44.dp).clip(RoundedCornerShape(14.dp)).background(Color(0xFF123B38)), contentAlignment = Alignment.Center) {
                                Icon(Icons.Default.SmartToy, null, tint = Mint, modifier = Modifier.size(27.dp))
                            }
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text("HomelAI", color = Mint, fontSize = 25.sp, fontWeight = FontWeight.Bold)
                                Text("Твой локальный помощник", color = Muted, fontSize = 12.sp)
                            }
                            Surface(color = Color(0xFF12352F), shape = RoundedCornerShape(50)) {
                                Text("OFFLINE", color = Mint, fontSize = 10.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 11.dp, vertical = 7.dp))
                            }
                        }
                        when (tab) {
                            0 -> {
                                Row(Modifier.fillMaxWidth().padding(horizontal = 18.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Column(Modifier.weight(1f)) {
                                        Text("Локальный чат", fontSize = 19.sp, fontWeight = FontWeight.SemiBold)
                                        Text(status, color = Muted, fontSize = 11.sp)
                                    }
                                    OutlinedButton(onClick = { modelPicker.launch(arrayOf("*/*")) }, contentPadding = PaddingValues(horizontal = 12.dp, vertical = 7.dp)) {
                                        Text(if (modelReady) "Сменить модель" else "Добавить модель", fontSize = 11.sp)
                                    }
                                }
                                if (!modelReady) Surface(color = Panel, shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth().padding(18.dp)) {
                                    Column(Modifier.padding(16.dp)) {
                                        Text("Сначала выбери GGUF-модель", fontWeight = FontWeight.SemiBold)
                                        Text("Подойдёт Qwen2.5-0.5B-Instruct Q4_K_M.", color = Muted, fontSize = 12.sp)
                                    }
                                }
                                LazyColumn(Modifier.weight(1f).fillMaxWidth().padding(horizontal = 16.dp), contentPadding = PaddingValues(vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                    if (messages.isEmpty()) item {
                                        Column(Modifier.fillMaxWidth().padding(top = 36.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                                            Box(Modifier.size(76.dp).clip(CircleShape).background(Color(0xFF123B38)), contentAlignment = Alignment.Center) {
                                                Icon(Icons.Default.SmartToy, null, tint = Mint, modifier = Modifier.size(40.dp))
                                            }
                                            Spacer(Modifier.height(14.dp))
                                            Text("Привет! Я HomelAI", fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
                                            Text("Работаю локально на твоём телефоне.", color = Muted, fontSize = 13.sp)
                                            Text("Задай вопрос или открой библиотеку.", color = Muted, fontSize = 12.sp)
                                        }
                                    }
                                    items(messages) { line ->
                                        Row(Modifier.fillMaxWidth(), horizontalArrangement = if (line.user) Arrangement.End else Arrangement.Start) {
                                            Surface(color = if (line.user) Color(0xFF12433D) else Panel, shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth(.91f)) {
                                                Column(Modifier.padding(14.dp)) {
                                                    Text(if (line.user) "ТЫ" else "HOMELAI", color = Mint, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                                                    Spacer(Modifier.height(5.dp))
                                                    Text(line.text, color = Color.White, fontSize = 15.sp)
                                                }
                                            }
                                        }
                                    }
                                }
                                attachedBitmap?.let { bitmap ->
                                    Row(Modifier.padding(horizontal = 16.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                                        Image(bitmap.asImageBitmap(), null, modifier = Modifier.size(58.dp).clip(RoundedCornerShape(10.dp)))
                                        Spacer(Modifier.width(8.dp))
                                        Text("Фото прикреплено", color = Muted, modifier = Modifier.weight(1f), fontSize = 12.sp)
                                        TextButton(onClick = { attachedPhoto = null; attachedBitmap = null }) { Text("Убрать") }
                                    }
                                }
                                Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                                    IconButton(onClick = { photoPicker.launch("image/*") }) { Icon(Icons.Default.AddPhotoAlternate, "Добавить фото", tint = Mint) }
                                    BasicTextField(value = input, onValueChange = { input = it }, modifier = Modifier.weight(1f).clip(RoundedCornerShape(16.dp)).background(Panel).padding(horizontal = 14.dp, vertical = 15.dp),
                                        textStyle = androidx.compose.ui.text.TextStyle(color = Color.White, fontSize = 15.sp),
                                        decorationBox = { inner -> if (input.isEmpty()) Text("Напиши сообщение…", color = Muted); inner() })
                                    Spacer(Modifier.width(8.dp))
                                    FilledIconButton(onClick = {
                                        val question = input.trim()
                                        if (question.isNotEmpty() && modelReady && !busy) {
                                            input = ""
                                            val photoForMessage = attachedPhoto
                                            messages.add(ChatLine(true, question + if (photoForMessage != null) "\n[Фото прикреплено]" else ""))
                                            attachedPhoto = null; attachedBitmap = null
                                            busy = true; messages.add(ChatLine(false, if (photoForMessage != null) "Распознаю фото и думаю…" else "Думаю…"))
                                            lifecycleScope.launch {
                                                val answer = withContext(Dispatchers.IO) {
                                                    try {
                                                        val recognized = photoForMessage?.let { recognizePhoto(it) }
                                                        val history = messages.dropLast(1).takeLast(8).joinToString("\n") { (if (it.user) "Пользователь: " else "Ассистент: ") + it.text }
                                                        val photoContext = recognized?.let { "\nТекст, распознанный на прикреплённом фото (возможны ошибки OCR):\n$it\nИспользуй этот текст как содержание изображения." } ?: ""
                                                        val prompt = "<|im_start|>system\nТы HomelAI, полезный локальный помощник. Отвечай по-русски, ясно и честно. Если текст распознан с ошибками, предупреди об этом.<|im_end|>\n$history$photoContext\n<|im_start|>assistant\n"
                                                        NativeLlm.generate(modelFile.absolutePath, prompt, 180).trim().ifBlank { "Модель не вернула ответ." }
                                                    } catch (e: Exception) { "Ошибка ИИ: ${e.message ?: "неизвестная ошибка"}" }
                                                }
                                                if (messages.isNotEmpty()) messages.removeAt(messages.lastIndex)
                                                messages.add(ChatLine(false, answer)); busy = false
                                            }
                                        }
                                    }, enabled = modelReady && !busy && input.isNotBlank(), colors = IconButtonDefaults.filledIconButtonColors(containerColor = Mint, contentColor = Color.Black)) {
                                        Icon(Icons.Default.Send, "Отправить")
                                    }
                                }
                            }
                            1 -> Column(Modifier.fillMaxSize().padding(horizontal = 18.dp)) {
                                Text("Твоя библиотека", fontSize = 23.sp, fontWeight = FontWeight.Bold)
                                Text("Материалы хранятся на этом телефоне", color = Muted, fontSize = 12.sp)
                                Spacer(Modifier.height(16.dp))
                                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                    Button(onClick = { documentPicker.launch(arrayOf("application/pdf","text/plain","application/epub+zip")) }, modifier = Modifier.weight(1f)) {
                                        Icon(Icons.Default.Description, null); Spacer(Modifier.width(6.dp)); Text("Добавить файл")
                                    }
                                    OutlinedButton(onClick = { libraryPhotoPicker.launch("image/*") }, modifier = Modifier.weight(1f)) {
                                        Icon(Icons.Default.AddPhotoAlternate, null); Spacer(Modifier.width(6.dp)); Text("Фото")
                                    }
                                }
                                Spacer(Modifier.height(14.dp))
                                if (library.isEmpty()) Surface(color = Panel, shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth()) {
                                    Column(Modifier.padding(22.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                                        Icon(Icons.Default.Book, null, tint = Mint, modifier = Modifier.size(38.dp))
                                        Spacer(Modifier.height(8.dp))
                                        Text("Пока здесь пусто", fontWeight = FontWeight.SemiBold)
                                        Text("Добавь учебник PDF или фотографию страницы.", color = Muted, fontSize = 12.sp)
                                    }
                                } else LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    items(library) { entry ->
                                        Surface(color = Panel, shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
                                            Row(Modifier.padding(13.dp), verticalAlignment = Alignment.CenterVertically) {
                                                Icon(if (entry.image) Icons.Default.AddPhotoAlternate else Icons.Default.Description, null, tint = Mint, modifier = Modifier.size(27.dp))
                                                Spacer(Modifier.width(12.dp))
                                                Column(Modifier.weight(1f)) {
                                                    Text(entry.name, fontWeight = FontWeight.Medium, maxLines = 2)
                                                    Text(if (entry.image) "Изображение" else "Документ • ${entry.file.length()/1024} КБ", color = Muted, fontSize = 11.sp)
                                                }
                                                IconButton(onClick = { entry.file.delete(); refreshLibrary() }) { Icon(Icons.Default.DeleteOutline, "Удалить", tint = Muted) }
                                            }
                                        }
                                    }
                                }
                                Spacer(Modifier.height(10.dp))
                                Text("Файлы и фотографии хранятся на телефоне. Текст с фотографий можно распознавать офлайн и отправлять локальной модели.", color = Muted, fontSize = 11.sp)
                            }
                            else -> Column(Modifier.fillMaxSize().padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                Text("Обучение", fontSize = 23.sp, fontWeight = FontWeight.Bold)
                                Text("Подготовка HomelAI к учебным заданиям", color = Muted, fontSize = 12.sp)
                                Surface(color = Panel, shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth()) {
                                    Column(Modifier.padding(16.dp)) {
                                        Icon(Icons.Default.School, null, tint = Mint, modifier = Modifier.size(32.dp))
                                        Spacer(Modifier.height(8.dp))
                                        Text("Контрольные и практика", fontWeight = FontWeight.SemiBold, fontSize = 17.sp)
                                        Text("Можно сфотографировать страницу: HomelAI распознает русский текст офлайн и передаст его локальной модели для объяснения и составления заданий.", color = Muted, fontSize = 13.sp)
                                    }
                                }
                                Surface(color = Panel, shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth()) {
                                    Column(Modifier.padding(16.dp)) {
                                        Text("Следующие функции", fontWeight = FontWeight.SemiBold)
                                        Text("• Извлечение текста из PDF\n• Распознавание текста на фото (OCR)\n• Поиск по учебникам\n• Генератор контрольных\n• Проверка твоих ответов", color = Muted, fontSize = 13.sp, lineHeight = 22.sp)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
