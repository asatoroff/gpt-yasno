package ru.zhivoydialog.app

import android.Manifest
import android.content.Intent
import android.content.Context
import android.media.AudioManager
import android.content.pm.PackageManager
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.os.Bundle
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.speech.ModelDownloadListener
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Brightness4
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.FullscreenExit
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.TextFields
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import org.vosk.Model
import org.vosk.Recognizer
import org.vosk.android.SpeechService
import org.vosk.android.RecognitionListener as VoskRecognitionListener
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.URL
import java.util.zip.ZipInputStream

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { DialogApp() }
    }
}

@Composable
private fun DialogApp() {
    val context = androidx.compose.ui.platform.LocalContext.current
    val clipboardManager = LocalClipboardManager.current
    val activity = context as? ComponentActivity
    val prefs = remember { context.getSharedPreferences("dialog_settings", 0) }
    var dark by remember { mutableStateOf(prefs.getBoolean("dark_theme", false)) }
    var tab by remember { mutableIntStateOf(0) }
    var listening by remember { mutableStateOf(false) }
    var paused by remember { mutableStateOf(false) }
    var fullScreen by remember { mutableStateOf(false) }
    var fontSize by remember { mutableFloatStateOf(prefs.getFloat("font_size", 32f).coerceIn(20f, 56f)) }
    var autoScroll by remember { mutableStateOf(prefs.getBoolean("auto_scroll", true)) }
    var onlineMode by remember { mutableStateOf(prefs.getBoolean("online_mode", Build.VERSION.SDK_INT < Build.VERSION_CODES.S)) }
    var transcript by remember { mutableStateOf("") }
    var partialText by remember { mutableStateOf("") }
    val recognitionHandler = remember { Handler(Looper.getMainLooper()) }
    var restartPending by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("Нажмите «Начать», чтобы распознать речь") }
    var recognizer by remember { mutableStateOf<SpeechRecognizer?>(null) }
    var downloader by remember { mutableStateOf<SpeechRecognizer?>(null) }
    var downloadProgress by remember { mutableStateOf<Int?>(null) }
    var downloadInProgress by remember { mutableStateOf(false) }
    var downloadMessage by remember { mutableStateOf("") }
    val voskModelDir = remember { File(context.filesDir, "vosk-model-ru") }
    var voskModelReady by remember { mutableStateOf(File(voskModelDir, "am/final.mdl").exists()) }
    var voskDownloading by remember { mutableStateOf(false) }
    var voskDownloadPercent by remember { mutableIntStateOf(0) }
    var voskModel by remember { mutableStateOf<Model?>(null) }
    var voskRecognizer by remember { mutableStateOf<Recognizer?>(null) }
    var voskService by remember { mutableStateOf<SpeechService?>(null) }
    val audioManager = remember { context.getSystemService(Context.AUDIO_SERVICE) as AudioManager }
    val savedMutedVolumes = remember { mutableMapOf<Int, Int>() }
    val restoreMutedVolumes = remember {
        Runnable {
            savedMutedVolumes.toMap().forEach { (stream, volume) ->
                try { audioManager.setStreamVolume(stream, volume, AudioManager.FLAG_REMOVE_SOUND_AND_VIBRATE) }
                catch (_: Exception) {}
            }
            savedMutedVolumes.clear()
        }
    }
    val scroll = rememberScrollState()

    LaunchedEffect(dark, fontSize, autoScroll, onlineMode) {
        prefs.edit()
            .putBoolean("dark_theme", dark)
            .putFloat("font_size", fontSize)
            .putBoolean("auto_scroll", autoScroll)
            .putBoolean("online_mode", onlineMode)
            .apply()
    }

    LaunchedEffect(fullScreen) {
        val window = activity?.window ?: return@LaunchedEffect
        WindowCompat.setDecorFitsSystemWindows(window, !fullScreen)
        val controller = WindowInsetsControllerCompat(window, window.decorView)
        if (fullScreen) {
            controller.hide(WindowInsetsCompat.Type.systemBars())
            controller.systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        } else {
            controller.show(WindowInsetsCompat.Type.systemBars())
        }
    }

    DisposableEffect(Unit) {
        activity?.window?.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onDispose {
            listening = false
            paused = false
            activity?.window?.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            recognitionHandler.removeCallbacksAndMessages(null)
            restoreMutedVolumes.run()
            recognizer?.destroy()
            downloader?.destroy()
            try { voskService?.cancel(); voskService?.shutdown() } catch (_: Exception) {}
            try { voskRecognizer?.close(); voskModel?.close() } catch (_: Exception) {}
            activity?.window?.let {
                WindowCompat.setDecorFitsSystemWindows(it, true)
                WindowInsetsControllerCompat(it, it.decorView).show(WindowInsetsCompat.Type.systemBars())
            }
        }
    }

    BackHandler(enabled = fullScreen) { fullScreen = false }

    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) status = "Доступ к микрофону получен. Нажмите «Начать»."
        else status = "Для распознавания речи нужен доступ к микрофону."
    }

    fun restoreSystemSounds() {
        recognitionHandler.removeCallbacks(restoreMutedVolumes)
        restoreMutedVolumes.run()
    }

    fun startListeningQuietly(speech: SpeechRecognizer, intent: Intent) {
        val streams = intArrayOf(AudioManager.STREAM_SYSTEM, AudioManager.STREAM_NOTIFICATION)
        streams.forEach { stream ->
            if (!savedMutedVolumes.containsKey(stream)) savedMutedVolumes[stream] = audioManager.getStreamVolume(stream)
            try { audioManager.setStreamVolume(stream, 0, AudioManager.FLAG_REMOVE_SOUND_AND_VIBRATE) }
            catch (_: Exception) {}
        }
        recognitionHandler.removeCallbacks(restoreMutedVolumes)
        recognitionHandler.postDelayed({
            if (listening && recognizer === speech) {
                try { speech.startListening(intent) }
                catch (_: Exception) {
                    status = "Не удалось перезапустить распознавание"
                    restoreSystemSounds()
                }
            } else restoreSystemSounds()
        }, 220L)
        recognitionHandler.postDelayed(restoreMutedVolumes, 1400L)
    }

    fun stop() {
        listening = false
        paused = false
        restoreSystemSounds()
        restartPending = false
        recognitionHandler.removeCallbacksAndMessages(null)
        partialText = ""
        recognizer?.cancel()
        recognizer?.destroy()
        recognizer = null
        try { voskService?.cancel(); voskService?.shutdown() } catch (_: Exception) {}
        voskService = null
        try { voskRecognizer?.close() } catch (_: Exception) {}
        voskRecognizer = null
        status = "Распознавание остановлено"
    }

    fun downloadRussianLanguage() {
        val languageIntent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ru-RU")
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "ru-RU")
            putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
        }
        downloadProgress = null
        downloadInProgress = false
        downloadMessage = ""
        if (Build.VERSION.SDK_INT >= 34) {
            if (!SpeechRecognizer.isRecognitionAvailable(context)) {
                status = "Системный сервис распознавания речи не найден на устройстве."
                downloadMessage = status
                return
            }
            val requestRecognizer = SpeechRecognizer.createSpeechRecognizer(context)
            downloader?.destroy()
            downloader = requestRecognizer
            downloadInProgress = true
            downloadMessage = "Подключение к сервису загрузки…"
            try {
                requestRecognizer.triggerModelDownload(languageIntent, context.mainExecutor,
                    object : ModelDownloadListener {
                        override fun onProgress(completedPercent: Int) {
                            downloadProgress = completedPercent.coerceIn(0, 100)
                            downloadInProgress = true
                            downloadMessage = "Загрузка русского языкового пакета: ${downloadProgress}%"
                            status = downloadMessage
                        }
                        override fun onSuccess() {
                            downloadProgress = 100
                            downloadInProgress = false
                            downloadMessage = "Русский языковой пакет готов к использованию."
                            status = downloadMessage
                            requestRecognizer.destroy()
                            if (downloader === requestRecognizer) downloader = null
                        }
                        override fun onScheduled() {
                            downloadInProgress = false
                            downloadMessage = "Загрузка поставлена в очередь Android. Для отложенной загрузки система не сообщает процент."
                            status = downloadMessage
                            requestRecognizer.destroy()
                            if (downloader === requestRecognizer) downloader = null
                        }
                        override fun onError(error: Int) {
                            downloadInProgress = false
                            downloadMessage = "Не удалось загрузить языковой пакет (ошибка $error). Проверьте интернет и настройки распознавания речи."
                            status = downloadMessage
                            requestRecognizer.destroy()
                            if (downloader === requestRecognizer) downloader = null
                        }
                    })
                status = "Запрос на загрузку русского языка отправлен."
            } catch (_: Exception) {
                downloadInProgress = false
                downloadMessage = "Не удалось запросить загрузку. Откройте настройки распознавания речи Android."
                status = downloadMessage
                requestRecognizer.destroy()
                if (downloader === requestRecognizer) downloader = null
            }
        } else if (Build.VERSION.SDK_INT >= 33) {
            if (!SpeechRecognizer.isRecognitionAvailable(context)) {
                status = "Системный сервис распознавания речи не найден на устройстве."
                downloadMessage = status
                return
            }
            val requestRecognizer = SpeechRecognizer.createSpeechRecognizer(context)
            try {
                requestRecognizer.triggerModelDownload(languageIntent)
                status = "Запрос отправлен. Android 13 не передаёт приложению процент загрузки."
                downloadMessage = status
            } catch (_: Exception) {
                status = "Не удалось запросить загрузку. Откройте настройки распознавания речи Android."
                downloadMessage = status
            } finally {
                requestRecognizer.destroy()
            }
        } else {
            try {
                context.startActivity(Intent(Settings.ACTION_VOICE_INPUT_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                status = "Откройте настройки распознавания речи и загрузите русский офлайн-пакет, если он доступен."
                downloadMessage = status
            } catch (_: Exception) {
                status = "Откройте настройки Android → Язык и ввод → Распознавание речи."
                downloadMessage = status
            }
        }
    }

    fun downloadVoskModel() {
        if (voskDownloading || voskModelReady) return
        voskDownloading = true
        voskDownloadPercent = 0
        status = "Загружаю встроенную русскую модель…"
        Thread {
            val archive = File(context.cacheDir, "vosk-ru-model.zip")
            try {
                val connection = URL("https://alphacephei.com/vosk/models/vosk-model-small-ru-0.22.zip").openConnection()
                connection.connectTimeout = 20000
                connection.readTimeout = 30000
                connection.getInputStream().use { input ->
                    FileOutputStream(archive).use { output ->
                        val buffer = ByteArray(65536)
                        var total = 0L
                        val length = connection.contentLengthLong
                        while (true) {
                            val count = input.read(buffer)
                            if (count < 0) break
                            output.write(buffer, 0, count)
                            total += count
                            if (length > 0) {
                                val percent = ((total * 100) / length).toInt().coerceIn(0, 99)
                                recognitionHandler.post { voskDownloadPercent = percent }
                            }
                        }
                    }
                }
                val tempDir = File(context.filesDir, "vosk-model-temp")
                tempDir.deleteRecursively()
                tempDir.mkdirs()
                ZipInputStream(archive.inputStream().buffered()).use { zip ->
                    while (true) {
                        val entry = zip.nextEntry ?: break
                        val name = entry.name.substringAfter('/', "")
                        if (name.isNotBlank()) {
                            val out = File(tempDir, name)
                            if (!out.canonicalPath.startsWith(tempDir.canonicalPath + File.separator)) error("Некорректный архив модели")
                            if (entry.isDirectory) out.mkdirs() else {
                                out.parentFile?.mkdirs()
                                FileOutputStream(out).use { zip.copyTo(it) }
                            }
                        }
                        zip.closeEntry()
                    }
                }
                if (!File(tempDir, "am/final.mdl").exists()) error("Архив модели повреждён")
                voskModelDir.deleteRecursively()
                if (!tempDir.renameTo(voskModelDir)) error("Не удалось установить модель")
                archive.delete()
                recognitionHandler.post {
                    voskModelReady = true
                    voskDownloading = false
                    voskDownloadPercent = 100
                    status = "Встроенная русская модель установлена. Можно нажать «Начать»."
                }
            } catch (e: Exception) {
                archive.delete()
                recognitionHandler.post {
                    voskDownloading = false
                    status = "Не удалось загрузить модель: ${e.localizedMessage ?: "ошибка сети"}"
                }
            }
        }.start()
    }

    fun startVosk() {
        if (!voskModelReady) {
            status = "Сначала загрузите встроенную русскую модель во вкладке «Настройки»."
            return
        }
        listening = true
        paused = false
        partialText = ""
        status = "Запускаю встроенное распознавание…"
        Thread {
            try {
                val model = voskModel ?: Model(voskModelDir.absolutePath).also { voskModel = it }
                val rec = Recognizer(model, 16000.0f)
                val service = SpeechService(rec, 16000.0f)
                voskRecognizer = rec
                voskService = service
                recognitionHandler.post {
                    if (listening) {
                        status = "Встроенный микрофон активен · слушаю…"
                        service.startListening(object : VoskRecognitionListener {
                            override fun onPartialResult(hypothesis: String) {
                                try { partialText = JSONObject(hypothesis).optString("partial") } catch (_: Exception) {}
                            }
                            override fun onResult(hypothesis: String) {
                                try {
                                    val value = JSONObject(hypothesis).optString("text").trim()
                                    if (value.isNotBlank()) transcript = listOf(transcript, value).filter { it.isNotBlank() }.joinToString("\\n")
                                    partialText = ""
                                    status = "Фраза добавлена · продолжаю слушать"
                                } catch (_: Exception) {}
                            }
                            override fun onFinalResult(hypothesis: String) { onResult(hypothesis) }
                            override fun onError(exception: Exception) {
                                listening = false
                                status = "Ошибка встроенного распознавания: ${exception.localizedMessage}"
                            }
                            override fun onTimeout() {}
                        })
                    } else {
                        service.shutdown()
                        rec.close()
                    }
                }
            } catch (e: Exception) {
                recognitionHandler.post {
                    listening = false
                    status = "Не удалось запустить встроенный движок: ${e.localizedMessage}"
                }
            }
        }.start()
    }

    fun start() {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            permission.launch(Manifest.permission.RECORD_AUDIO)
            return
        }
        startVosk()
        return
        if (!SpeechRecognizer.isRecognitionAvailable(context)) {
            status = "На устройстве не найден системный сервис распознавания речи."
            return
        }
        if (!onlineMode && Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
            status = "Офлайн-режим доступен начиная с Android 12. Выберите онлайн-режим."
            return
        }
        if (!onlineMode && !SpeechRecognizer.isOnDeviceRecognitionAvailable(context)) {
            status = "Локальный движок недоступен. Установите офлайн-пакет русского языка или выберите онлайн-режим."
            return
        }

        recognizer?.cancel()
        recognizer?.destroy()
        val speech = if (onlineMode) SpeechRecognizer.createSpeechRecognizer(context)
            else SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
        recognizer = speech
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ru-RU")
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "ru-RU")
            putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, !onlineMode)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
            if (Build.VERSION.SDK_INT >= 33) {
                putExtra(RecognizerIntent.EXTRA_ENABLE_FORMATTING, RecognizerIntent.FORMATTING_OPTIMIZE_QUALITY)
                putExtra(RecognizerIntent.EXTRA_ENABLE_BIASING_DEVICE_CONTEXT, true)
                putStringArrayListExtra(RecognizerIntent.EXTRA_BIASING_STRINGS, arrayListOf(
                    "Живой диалог", "слабослышащий", "слабослышащие", "глухой", "глухие",
                    "распознавание речи", "русский язык", "переводчик", "сурдопереводчик",
                    "Здравствуйте", "пожалуйста", "спасибо"
                ))
            }
        }

        fun scheduleNext(delayMs: Long = 450L) {
            if (!listening || restartPending) return
            restartPending = true
            recognitionHandler.postDelayed({
                restartPending = false
                if (listening && recognizer === speech) {
                    try {
                        startListeningQuietly(speech, intent)
                    } catch (_: Exception) {
                        scheduleNext(900L)
                    }
                }
            }, delayMs)
        }

        speech.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) { status = "Микрофон активен · слушаю…" }
            override fun onBeginningOfSpeech() { status = "Речь обнаружена" }
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() { status = "Распознаю фразу…" }
            override fun onError(error: Int) {
                partialText = ""
                if (listening && error != SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS &&
                    error != SpeechRecognizer.ERROR_CLIENT) {
                    status = "Продолжаю слушать…"
                    scheduleNext(if (error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY) 1000L else 550L)
                } else if (listening) {
                    listening = false
                    status = "Распознавание остановлено: ошибка $error"
                }
            }
            override fun onResults(results: Bundle?) {
                val line = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.trim().orEmpty()
                if (line.isNotBlank()) {
                    transcript = listOf(transcript, line).filter { it.isNotBlank() }.joinToString("\n")
                }
                partialText = ""
                if (listening) {
                    status = "Фраза добавлена · продолжаю слушать"
                    scheduleNext(350L)
                }
            }
            override fun onPartialResults(partialResults: Bundle?) {
                val line = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.trim().orEmpty()
                if (line.isNotBlank()) {
                    partialText = line
                    status = "Распознаю: $line"
                }
            }
            override fun onEvent(eventType: Int, params: Bundle?) {}
        })
        listening = true
        paused = false
        partialText = ""
        status = if (onlineMode) "Запускаю онлайн-распознавание…" else "Запускаю локальное распознавание…"
        try {
            startListeningQuietly(speech, intent)
        } catch (_: Exception) {
            status = "Не удалось запустить распознавание речи"
            listening = false
        }
    }

    LaunchedEffect(transcript, partialText, autoScroll) {
        if (autoScroll) scroll.animateScrollTo(scroll.maxValue)
    }

    val scheme = if (dark) darkColorScheme(
        primary = Color(0xFF9CCBFF),
        secondary = Color(0xFFB7C9E2),
        background = Color(0xFF101820),
        surface = Color(0xFF19232D)
    ) else lightColorScheme(
        primary = Color(0xFF245B9A),
        secondary = Color(0xFF52749B),
        background = Color(0xFFF3F6FA),
        surface = Color(0xFFFFFFFF)
    )

    MaterialTheme(colorScheme = scheme) {
        Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(
                modifier = Modifier.fillMaxSize().padding(horizontal = if (fullScreen) 0.dp else 18.dp)
                    .padding(top = if (fullScreen) 0.dp else 14.dp, bottom = if (fullScreen) 0.dp else 14.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                if (!fullScreen) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Живой диалог", fontSize = 27.sp, fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onBackground)
                            Text("Общение без барьеров", fontSize = 14.sp,
                                color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.65f))
                        }
                        IconButton(onClick = { tab = if (tab == 0) 1 else 0 }) {
                            Icon(Icons.Default.Settings, contentDescription = "Настройки")
                        }
                    }
                    SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                        SegmentedButton(selected = tab == 0, onClick = { tab = 0 }, shape = SegmentedButtonDefaults.itemShape(0, 2)) {
                            Text("Диалог")
                        }
                        SegmentedButton(selected = tab == 1, onClick = { tab = 1 }, shape = SegmentedButtonDefaults.itemShape(1, 2)) {
                            Text("Настройки")
                        }
                    }
                }

                if (tab == 0 || fullScreen) {
                    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        if (!fullScreen) {
                            Surface(color = if (listening) Color(0xFFDCF5E5) else MaterialTheme.colorScheme.surfaceVariant,
                                shape = RoundedCornerShape(50)) {
                                Text(if (listening) "●  Микрофон включён" else "●  Готов к работе",
                                    modifier = Modifier.padding(horizontal = 13.dp, vertical = 8.dp),
                                    color = if (listening) Color(0xFF176B3A) else MaterialTheme.colorScheme.onSurfaceVariant,
                                    fontSize = 12.sp, fontWeight = FontWeight.Medium)
                            }
                        }
                        Spacer(Modifier.weight(1f))
                        OutlinedButton(onClick = {
                            val currentlyLandscape = context.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
                            activity?.requestedOrientation = if (currentlyLandscape) ActivityInfo.SCREEN_ORIENTATION_PORTRAIT else ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
                        }) { Text("Поворот") }
                        IconButton(onClick = { fullScreen = !fullScreen }) {
                            Icon(if (fullScreen) Icons.Default.FullscreenExit else Icons.Default.Fullscreen,
                                contentDescription = if (fullScreen) "Выйти из полного экрана" else "Полный экран")
                        }
                    }

                    Card(
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                        shape = RoundedCornerShape(if (fullScreen) 0.dp else 26.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                        elevation = CardDefaults.cardElevation(defaultElevation = if (dark) 0.dp else 3.dp)
                    ) {
                        Box(modifier = Modifier.fillMaxSize()) {
                            if (transcript.isBlank() && partialText.isBlank()) {
                                Column(
                                    modifier = Modifier.align(Alignment.Center).padding(28.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(12.dp)
                                ) {
                                    Icon(Icons.Default.TextFields, contentDescription = null,
                                        tint = MaterialTheme.colorScheme.primary.copy(alpha = 0.65f),
                                        modifier = Modifier.size(46.dp))
                                    Text("Здесь появится речь собеседника",
                                        fontSize = 19.sp, fontWeight = FontWeight.SemiBold,
                                        textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurface)
                                    Text("Нажмите «Начать», и приложение преобразует речь в текст",
                                        fontSize = 14.sp, textAlign = TextAlign.Center,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            } else {
                                Column(Modifier.fillMaxSize().verticalScroll(scroll).padding(if (fullScreen) 22.dp else 24.dp)) {
                                    Text(listOf(transcript, partialText).filter { it.isNotBlank() }.joinToString(" "), fontSize = fontSize.sp,
                                        lineHeight = (fontSize * 1.35f).sp,
                                        color = MaterialTheme.colorScheme.onSurface)
                                }
                            }
                        }
                    }

                    if (!fullScreen) {
                        val textToCopy = listOf(transcript, partialText).filter { it.isNotBlank() }.joinToString(" ")
                        Text(status, fontSize = 13.sp, color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.65f))
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(9.dp)
                        ) {
                            Button(
                                onClick = { if (paused) { paused = false; start() } else if (listening) stop() else start() },
                                modifier = Modifier.fillMaxWidth().height(58.dp),
                                shape = RoundedCornerShape(18.dp)
                            ) {
                                Icon(if (listening) Icons.Default.Stop else Icons.Default.Mic, contentDescription = null)
                                Spacer(Modifier.width(9.dp))
                                Text(if (paused) "Продолжить" else if (listening) "Остановить" else "Начать", fontSize = 17.sp)
                            }
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                if (listening || paused) {
                                    OutlinedButton(
                                        onClick = {
                                            if (paused) {
                                                paused = false
                                                start()
                                            } else {
                                                listening = false
                                                paused = true
                                                restartPending = false
                                                recognitionHandler.removeCallbacksAndMessages(null)
                                                restoreSystemSounds()
                                                partialText = ""
                                                recognizer?.cancel()
                                                recognizer?.destroy()
                                                recognizer = null
                                                try { voskService?.cancel(); voskService?.shutdown() } catch (_: Exception) {}
                                                voskService = null
                                                try { voskRecognizer?.close() } catch (_: Exception) {}
                                                voskRecognizer = null
                                                status = "Пауза · микрофон отключён"
                                            }
                                        },
                                        modifier = Modifier.weight(1f).height(52.dp),
                                        shape = RoundedCornerShape(16.dp)
                                    ) { Text(if (paused) "Продолжить" else "Пауза") }
                                }
                                OutlinedButton(
                                    onClick = {
                                        if (textToCopy.isNotBlank()) {
                                            clipboardManager.setText(AnnotatedString(textToCopy))
                                            status = "Текст скопирован в буфер обмена"
                                        } else {
                                            status = "Пока нечего копировать"
                                        }
                                    },
                                    enabled = textToCopy.isNotBlank(),
                                    modifier = Modifier.weight(1f).height(52.dp),
                                    shape = RoundedCornerShape(16.dp)
                                ) {
                                    Icon(Icons.Default.ContentCopy, contentDescription = "Копировать текст")
                                    Spacer(Modifier.width(5.dp))
                                    Text("Копировать", maxLines = 1)
                                }
                                OutlinedButton(
                                    onClick = { transcript = ""; partialText = ""; status = "Текст очищен" },
                                    modifier = Modifier.weight(1f).height(52.dp),
                                    shape = RoundedCornerShape(16.dp)
                                ) {
                                    Icon(Icons.Default.DeleteOutline, contentDescription = null)
                                    Spacer(Modifier.width(5.dp))
                                    Text("Очистить", maxLines = 1)
                                }
                            }
                        }
                    }
                } else {
                    Column(
                        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(16.dp)
                    ) {
                        SettingsCard(title = "Внешний вид", subtitle = "Настройте отображение под себя") {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Default.Brightness4, contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary)
                                Spacer(Modifier.width(12.dp))
                                Column(Modifier.weight(1f)) {
                                    Text("Тёмная тема", fontWeight = FontWeight.Medium)
                                    Text("Комфортно при слабом освещении", fontSize = 12.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                Switch(checked = dark, onCheckedChange = { dark = it })
                            }
                            HorizontalDivider()
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Default.TextFields, contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary)
                                Spacer(Modifier.width(12.dp))
                                Column(Modifier.weight(1f)) {
                                    Text("Размер текста", fontWeight = FontWeight.Medium)
                                    Text("${fontSize.toInt()} sp", fontSize = 13.sp,
                                        color = MaterialTheme.colorScheme.primary)
                                }
                            }
                            Slider(value = fontSize, onValueChange = { fontSize = it },
                                valueRange = 20f..56f, steps = 17)
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                Text("Меньше", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                Text("Больше", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            Surface(color = MaterialTheme.colorScheme.surfaceVariant,
                                shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
                                Text("Пример отображения текста",
                                    modifier = Modifier.padding(14.dp), fontSize = fontSize.sp,
                                    lineHeight = (fontSize * 1.25f).sp,
                                    color = MaterialTheme.colorScheme.onSurface)
                            }
                        }

                        SettingsCard(title = "Удобство", subtitle = "Поведение окна диалога") {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text("Автопрокрутка", fontWeight = FontWeight.Medium)
                                    Text("Новый текст будет автоматически появляться внизу",
                                        fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                Switch(checked = autoScroll, onCheckedChange = { autoScroll = it })
                            }
                            HorizontalDivider()
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text("Полноэкранный режим", fontWeight = FontWeight.Medium)
                                    Text("Скрывает системные панели Android",
                                        fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                OutlinedButton(onClick = { tab = 0; fullScreen = true }) {
                                    Icon(Icons.Default.Fullscreen, contentDescription = null)
                                }
                            }
                        }

                        SettingsCard(title = "Распознавание речи", subtitle = "Встроенное распознавание без системного сервиса") {
                            Text("Встроенный русский движок", fontWeight = FontWeight.SemiBold)
                            Text(if (voskModelReady) "Модель установлена. Распознавание работает внутри приложения без Google Speech Services и без интернета." else "Загрузите русскую модель один раз (около 45 МБ). После установки распознавание будет работать офлайн.", fontSize = 13.sp, lineHeight = 19.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Button(onClick = { downloadVoskModel() }, enabled = !voskDownloading && !voskModelReady, modifier = Modifier.fillMaxWidth().height(52.dp), shape = RoundedCornerShape(16.dp)) {
                                Text(when { voskModelReady -> "Русская модель установлена"; voskDownloading -> "Загрузка модели: $voskDownloadPercent%"; else -> "Загрузить встроенную модель (45 МБ)" })
                            }
                            if (voskDownloading) LinearProgressIndicator(progress = { voskDownloadPercent / 100f }, modifier = Modifier.fillMaxWidth())
                            HorizontalDivider()
                            Text("Режим работы", fontWeight = FontWeight.Medium)
                            SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                                SegmentedButton(
                                    selected = onlineMode,
                                    onClick = {
                                        if (!onlineMode) {
                                            if (listening || paused) stop()
                                            onlineMode = true
                                            status = "Выбран онлайн-режим. Для распознавания потребуется интернет."
                                        }
                                    },
                                    shape = SegmentedButtonDefaults.itemShape(0, 2)
                                ) { Text("Онлайн") }
                                SegmentedButton(
                                    selected = !onlineMode,
                                    onClick = {
                                        if (onlineMode) {
                                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                                                if (listening || paused) stop()
                                                onlineMode = false
                                                status = "Выбран офлайн-режим."
                                            } else {
                                                status = "Офлайн-режим требует Android 12 или новее. На Android 10 используйте онлайн."
                                            }
                                        }
                                    },
                                    shape = SegmentedButtonDefaults.itemShape(1, 2)
                                ) { Text("Офлайн") }
                            }
                            Text(
                                if (onlineMode)
                                    "Онлайн-режим использует системный сервис распознавания речи и интернет. Поддерживается на Android 10 и новее; качество и доступность зависят от сервиса и сети."
                                else
                                    "Офлайн-режим использует локальный движок Android 12+ и установленный языковой пакет. Интернет для распознавания не требуется.",
                                fontSize = 13.sp, lineHeight = 19.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                "Русский языковой пакет нужен только для автономного распознавания. Загрузка выполняется системным сервисом Android; доступность зависит от устройства и установленного сервиса.",
                                fontSize = 14.sp, lineHeight = 20.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Button(
                                onClick = { downloadRussianLanguage() },
                                modifier = Modifier.fillMaxWidth().height(52.dp),
                                shape = RoundedCornerShape(16.dp),
                                enabled = !downloadInProgress && !onlineMode && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                            ) {
                                Text(if (downloadInProgress) "Загрузка…" else "Скачать русский язык")
                            }
                            if (downloadProgress != null) {
                                LinearProgressIndicator(
                                    progress = { (downloadProgress ?: 0) / 100f },
                                    modifier = Modifier.fillMaxWidth()
                                )
                                Text("${downloadProgress}% загружено", fontSize = 13.sp,
                                    color = MaterialTheme.colorScheme.primary,
                                    fontWeight = FontWeight.SemiBold)
                            } else if (downloadInProgress) {
                                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                            }
                            if (downloadMessage.isNotBlank()) {
                                Text(downloadMessage, fontSize = 12.sp, lineHeight = 17.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            if (!onlineMode && Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                                Text(
                                    "На этой версии Android загрузка пакета управляется в системных настройках распознавания речи.",
                                    fontSize = 12.sp, lineHeight = 17.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            } else if (!onlineMode) {
                                Text(
                                    "После загрузки нажмите «Начать» на вкладке «Диалог».",
                                    fontSize = 12.sp, lineHeight = 17.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            HorizontalDivider()
                            Text(
                                "Выделение только одного выбранного голоса среди нескольких говорящих пока не поддерживается надёжно и требует отдельной технологии разделения голосов.",
                                fontSize = 13.sp, lineHeight = 19.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingsCard(
    title: String,
    subtitle: String,
    content: @Composable ColumnScope.() -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(22.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
    ) {
        Column(
            modifier = Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(title, fontSize = 18.sp, fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface)
                Text(subtitle, fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            content()
        }
    }
}
