package ru.zhivoydialog.app

import android.Manifest
import android.content.Intent
import android.content.Context
import android.media.AudioManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.NoiseSuppressor
import java.text.DateFormat
import java.util.Date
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
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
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
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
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
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineTransducerModelConfig
import kotlin.math.sqrt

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
    var dark by remember { mutableStateOf(prefs.getBoolean("dark_theme", true)) }
    var tab by remember { mutableIntStateOf(0) }
    var listening by remember { mutableStateOf(false) }
    var paused by remember { mutableStateOf(false) }
    var fullScreen by remember { mutableStateOf(true) }
    var backgrounded by remember { mutableStateOf(false) }
    var userPaused by remember { mutableStateOf(false) }
    var startAfterPermission by remember { mutableStateOf(false) }
    var fontSize by remember { mutableFloatStateOf(prefs.getFloat("font_size", 32f).coerceIn(20f, 56f)) }
    var autoScroll by remember { mutableStateOf(prefs.getBoolean("auto_scroll", true)) }
    var onlineMode by remember { mutableStateOf(prefs.getBoolean("online_mode", false)) }
    var transcript by remember { mutableStateOf("") }
    var vocabulary by remember { mutableStateOf(prefs.getString("custom_vocabulary", "") ?: "") }
    var replyDraft by remember { mutableStateOf("") }
    var historyEntries by remember { mutableStateOf(prefs.getString("history_entries", "") ?: "") }
    var showHistory by remember { mutableStateOf(false) }
    var highContrast by remember { mutableStateOf(prefs.getBoolean("high_contrast", false)) }
    var partialText by remember { mutableStateOf("") }
    val recognitionHandler = remember { Handler(Looper.getMainLooper()) }
    var restartPending by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("Нажмите «Начать», чтобы распознать речь") }
    var recognizer by remember { mutableStateOf<SpeechRecognizer?>(null) }
    var downloader by remember { mutableStateOf<SpeechRecognizer?>(null) }
    var downloadProgress by remember { mutableStateOf<Int?>(null) }
    var downloadInProgress by remember { mutableStateOf(false) }
    var downloadMessage by remember { mutableStateOf("") }
    var gigaAmModelReady by remember { mutableStateOf(context.assets.list("gigaam-v3")?.contains("tokens.txt") == true) }
    var sherpaRecognizer by remember { mutableStateOf<OfflineRecognizer?>(null) }
    var audioRecord by remember { mutableStateOf<AudioRecord?>(null) }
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

    LaunchedEffect(historyEntries, highContrast) {
        prefs.edit().putString("history_entries", historyEntries).putBoolean("high_contrast", highContrast).apply()
    }

    LaunchedEffect(transcript) {
        val lastLine = transcript.lineSequence().lastOrNull()?.trim().orEmpty()
        if (lastLine.isNotBlank() && !historyEntries.endsWith(lastLine)) {
            val entry = DateFormat.getDateTimeInstance().format(Date()) + "\n" + lastLine
            historyEntries = listOf(historyEntries, entry).filter { it.isNotBlank() }.takeLast(100).joinToString("\n\n──────────\n\n")
        }
    }

    LaunchedEffect(vocabulary) {
        prefs.edit().putString("custom_vocabulary", vocabulary).apply()
    }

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
            try { audioRecord?.stop() } catch (_: Exception) {}
            activity?.window?.let {
                WindowCompat.setDecorFitsSystemWindows(it, true)
                WindowInsetsControllerCompat(it, it.decorView).show(WindowInsetsCompat.Type.systemBars())
            }
        }
    }

    BackHandler(enabled = fullScreen) { fullScreen = false }

    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) startAfterPermission = true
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
        try { audioRecord?.stop() } catch (_: Exception) {}
        audioRecord = null
        sherpaRecognizer = null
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

    fun startGigaAm() {
        if (!gigaAmModelReady) {
            status = "В APK не найдена модель GigaAM v3. Переустановите приложение."
            return
        }
        listening = true
        paused = false
        partialText = ""
        status = "Загружаю GigaAM v2…"
        Thread {
            var recorder: AudioRecord? = null
            var engine: OfflineRecognizer? = null
            var noiseSuppressor: NoiseSuppressor? = null
            try {
                val modelDir = "gigaam-v3"
                val modelConfig = OfflineModelConfig(
                    transducer = OfflineTransducerModelConfig(
                        encoder = "$modelDir/encoder.int8.onnx",
                        decoder = "$modelDir/decoder.onnx",
                        joiner = "$modelDir/joiner.onnx"
                    ),
                    tokens = "$modelDir/tokens.txt",
                    modelType = "nemo_transducer",
                    numThreads = 2,
                    provider = "cpu"
                )
                val activeEngine = OfflineRecognizer(
                    assetManager = context.assets,
                    config = OfflineRecognizerConfig(
                        featConfig = FeatureConfig(sampleRate = 16000, featureDim = 64),
                        modelConfig = modelConfig
                    )
                )
                engine = activeEngine
                val sampleRate = 16000
                val channelConfig = AudioFormat.CHANNEL_IN_MONO
                val audioFormat = AudioFormat.ENCODING_PCM_16BIT
                val minBuffer = AudioRecord.getMinBufferSize(sampleRate, channelConfig, audioFormat)
                if (minBuffer <= 0) error("Недоступен аудиовход 16 кГц")
                val activeRecorder = AudioRecord(
                    MediaRecorder.AudioSource.MIC,
                    sampleRate,
                    channelConfig,
                    audioFormat,
                    maxOf(minBuffer, 3200) * 2
                )
                recorder = activeRecorder
                if (activeRecorder.state != AudioRecord.STATE_INITIALIZED) error("Не удалось открыть микрофон")
                if (NoiseSuppressor.isAvailable()) {
                    noiseSuppressor = try { NoiseSuppressor.create(activeRecorder.audioSessionId)?.also { it.enabled = true } } catch (_: Exception) { null }
                }
                recognitionHandler.post {
                    audioRecord = activeRecorder
                    sherpaRecognizer = activeEngine
                    status = "GigaAM v2 готова · слушаю офлайн"
                }
                activeRecorder.startRecording()

                val frame = ShortArray(1600) // 100 ms
                val utterance = ArrayList<Float>(sampleRate * 8)
                var speechDetected = false
                var silenceSamples = 0
                var calibrationFrames = 0
                var ambientEnergy = 0.0
                var speechThreshold = 0.009
                fun decodeUtterance() {
                    if (utterance.size < sampleRate / 3) {
                        utterance.clear()
                        speechDetected = false
                        silenceSamples = 0
                        return
                    }
                    val stream = activeEngine.createStream()
                    try {
                        stream.acceptWaveform(utterance.toFloatArray(), sampleRate)
                        activeEngine.decode(stream)
                        val recognized = activeEngine.getResult(stream).text.trim()
                        if (recognized.isNotBlank()) {
                            recognitionHandler.post {
                                if (listening) {
                                    val corrected = applyVocabulary(recognized, vocabulary)
                                    transcript = listOf(transcript, formatSpeechText(corrected))
                                        .filter { it.isNotBlank() }
                                        .joinToString("\n")
                                    partialText = ""
                                    status = "Фраза распознана · продолжаю слушать"
                                }
                            }
                        }
                    } finally {
                        stream.release()
                    }
                    utterance.clear()
                    speechDetected = false
                    silenceSamples = 0
                }

                while (listening) {
                    val count = activeRecorder.read(frame, 0, frame.size)
                    if (count <= 0) continue
                    val samples = FloatArray(count)
                    var energy = 0.0
                    for (i in 0 until count) {
                        val value = frame[i] / 32768.0f
                        samples[i] = value
                        energy += value * value
                    }
                    val rms = sqrt(energy / count)
                    if (calibrationFrames < 15) {
                        ambientEnergy += rms
                        calibrationFrames++
                        if (calibrationFrames == 15) {
                            speechThreshold = maxOf(0.006, (ambientEnergy / calibrationFrames) * 2.8)
                            recognitionHandler.post { if (listening) status = "Микрофон откалиброван · слушаю офлайн" }
                        }
                    }
                    if (rms > speechThreshold) {
                        speechDetected = true
                        silenceSamples = 0
                        utterance.addAll(samples.toList())
                        recognitionHandler.post {
                            if (listening) {
                                partialText = "Слушаю фразу…"
                                status = "GigaAM v2 · идёт запись речи"
                            }
                        }
                    } else if (speechDetected) {
                        utterance.addAll(samples.toList())
                        silenceSamples += count
                    } else if (calibrationFrames >= 15) {
                        // Плавно подстраиваем порог под меняющийся фоновый шум.
                        speechThreshold = maxOf(0.006, speechThreshold * 0.995 + rms * 2.8 * 0.005)
                    }
                    if (speechDetected && (silenceSamples >= sampleRate * 0.9 || utterance.size >= sampleRate * 12)) {
                        decodeUtterance()
                    }
                }
                if (utterance.isNotEmpty()) decodeUtterance()
            } catch (e: Exception) {
                recognitionHandler.post {
                    listening = false
                    partialText = ""
                    status = "Ошибка GigaAM v2: ${e.localizedMessage ?: e.javaClass.simpleName}"
                }
            } finally {
                try { recorder?.stop() } catch (_: Exception) {}
                try { noiseSuppressor?.release() } catch (_: Exception) {}
                try { recorder?.release() } catch (_: Exception) {}
                try { engine?.release() } catch (_: Exception) {}
                recognitionHandler.post {
                    if (audioRecord === recorder) audioRecord = null
                    if (sherpaRecognizer === engine) sherpaRecognizer = null
                    if (!paused && !listening) status = "Распознавание остановлено"
                }
            }
        }.start()
    }

    fun start() {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            permission.launch(Manifest.permission.RECORD_AUDIO)
            return
        }
        if (!onlineMode) {
            startGigaAm()
            return
        }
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
                if (!listening) return
                val line = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.trim().orEmpty()
                if (listening && line.isNotBlank()) {
                    val corrected = applyVocabulary(line, vocabulary)
                    transcript = listOf(transcript, formatSpeechText(corrected)).filter { it.isNotBlank() }.joinToString("\n")
                }
                partialText = ""
                if (listening) {
                    status = "Фраза добавлена · продолжаю слушать"
                    scheduleNext(350L)
                }
            }
            override fun onPartialResults(partialResults: Bundle?) {
                if (!listening) return
                val line = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.trim().orEmpty()
                if (listening && line.isNotBlank()) {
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

    // Stop microphone capture whenever the app leaves the foreground.
    // Resume automatically on return only if the user did not press Pause.
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_STOP -> {
                    if (listening) {
                        backgrounded = true
                        stop()
                        status = "Распознавание приостановлено · приложение свёрнуто"
                    }
                }
                Lifecycle.Event.ON_START -> {
                    if (backgrounded && !userPaused) {
                        backgrounded = false
                        startAfterPermission = true
                    }
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(startAfterPermission) {
        if (startAfterPermission) {
            startAfterPermission = false
            start()
        }
    }

    LaunchedEffect(Unit) {
        fullScreen = true
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            start()
        } else permission.launch(Manifest.permission.RECORD_AUDIO)
    }

    LaunchedEffect(transcript, partialText, autoScroll) {
        if (autoScroll) scroll.animateScrollTo(scroll.maxValue)
    }

    val scheme = if (highContrast) darkColorScheme(
        primary = Color(0xFFFFFF00), secondary = Color(0xFFFFFF00),
        background = Color.Black, surface = Color(0xFF101010),
        onBackground = Color.White, onSurface = Color.White,
        onSurfaceVariant = Color(0xFFE0E0E0)
    ) else if (dark) darkColorScheme(
        primary = Color(0xFF9CCBFF),
        secondary = Color(0xFFB7C9E2),
        background = Color.Black,
        surface = Color.Black,
        onBackground = Color.White,
        onSurface = Color.White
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
                if (fullScreen) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.End
                    ) {
                        Icon(
                            Icons.Default.Mic,
                            contentDescription = if (listening) "Микрофон включён" else if (paused) "Микрофон на паузе" else "Микрофон выключен",
                            tint = if (listening) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(24.dp)
                        )
                        IconButton(
                            onClick = {
                                if (listening) {
                                    listening = false
                                    paused = true
                                    userPaused = true
                                    restartPending = false
                                    recognitionHandler.removeCallbacksAndMessages(null)
                                    restoreSystemSounds()
                                    partialText = ""
                                    recognizer?.cancel()
                                    recognizer?.destroy()
                                    recognizer = null
                                    try { audioRecord?.stop() } catch (_: Exception) {}
                                    audioRecord = null
                                    sherpaRecognizer = null
                                    status = "Пауза · микрофон отключён"
                                } else {
                                    paused = false
                                    userPaused = false
                                    start()
                                }
                            }
                        ) {
                            Icon(
                                if (listening) Icons.Default.Pause else Icons.Default.PlayArrow,
                                contentDescription = if (listening) "Пауза" else "Продолжить"
                            )
                        }
                        IconButton(onClick = { fullScreen = false }) {
                            Icon(Icons.Default.FullscreenExit, contentDescription = "Выйти из полного экрана")
                        }
                        IconButton(onClick = { fullScreen = false; tab = 1; showHistory = false }) {
                            Icon(Icons.Default.Settings, contentDescription = "Настройки")
                        }
                    }
                }
                if (!fullScreen) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Живой диалог", fontSize = 27.sp, fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onBackground)
                            Text("Общение без барьеров", fontSize = 14.sp,
                                color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.65f))
                        }
                        TextButton(onClick = { showHistory = !showHistory }) { Text(if (showHistory) "Диалог" else "История") }
                        IconButton(onClick = { showHistory = false; tab = if (tab == 0) 1 else 0 }) {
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

                if (showHistory && !fullScreen) {
                    Column(modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("История разговоров", fontSize = 21.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                            TextButton(onClick = { historyEntries = "" }) { Text("Очистить") }
                        }
                        if (historyEntries.isBlank()) Text("Здесь появятся распознанные фразы.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                        else Text(historyEntries, fontSize = 16.sp, lineHeight = 24.sp, color = MaterialTheme.colorScheme.onSurface)
                    }
                } else if (tab == 0 || fullScreen) {
                    if (!fullScreen) {
                        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Surface(color = if (listening) Color(0xFFDCF5E5) else MaterialTheme.colorScheme.surfaceVariant,
                                shape = RoundedCornerShape(50)) {
                                Text(if (listening) "●  Микрофон включён" else "●  Готов к работе",
                                    modifier = Modifier.padding(horizontal = 13.dp, vertical = 8.dp),
                                    color = if (listening) Color(0xFF176B3A) else MaterialTheme.colorScheme.onSurfaceVariant,
                                    fontSize = 12.sp, fontWeight = FontWeight.Medium)
                            }
                            Spacer(Modifier.weight(1f))
                            IconButton(onClick = { fullScreen = true }) {
                                Icon(Icons.Default.Fullscreen, contentDescription = "Полный экран")
                            }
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
                                    Text("Слушаю собеседника…",
                                        fontSize = 19.sp, fontWeight = FontWeight.SemiBold,
                                        textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurface)
                                    Text("Распознанная речь автоматически появится здесь",
                                        fontSize = 14.sp, textAlign = TextAlign.Center,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            } else {
                                Column(Modifier.fillMaxSize().verticalScroll(scroll).padding(if (fullScreen) 22.dp else 24.dp)) {
                                    Text(listOf(transcript, partialText).filter { it.isNotBlank() }.joinToString(" "), fontSize = fontSize.sp,
                                        lineHeight = (fontSize * 1.35f).sp,
                                        fontWeight = FontWeight.Bold,
                                        color = MaterialTheme.colorScheme.onSurface)
                                }
                            }
                        }
                    }

                    if (!fullScreen) {
                        val textToCopy = listOf(transcript, partialText).filter { it.isNotBlank() }.joinToString(" ")
                        Text(status, fontSize = 13.sp, color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.65f))
                        OutlinedTextField(
                            value = replyDraft, onValueChange = { replyDraft = it },
                            modifier = Modifier.fillMaxWidth(), label = { Text("Ответ собеседнику") },
                            placeholder = { Text("Введите ответ текстом") }, minLines = 1, maxLines = 3,
                            trailingIcon = {
                                TextButton(onClick = {
                                    if (replyDraft.isNotBlank()) {
                                        transcript = listOf(transcript, "ОТВЕТ: " + formatSpeechText(replyDraft)).filter { it.isNotBlank() }.joinToString("\n")
                                        replyDraft = ""; status = "Текстовый ответ добавлен в диалог"
                                    }
                                }) { Text("Добавить") }
                            }
                        )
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
                                                userPaused = false
                                                start()
                                            } else {
                                                listening = false
                                                paused = true
                                                userPaused = true
                                                restartPending = false
                                                recognitionHandler.removeCallbacksAndMessages(null)
                                                restoreSystemSounds()
                                                partialText = ""
                                                recognizer?.cancel()
                                                recognizer?.destroy()
                                                recognizer = null
                                                try { audioRecord?.stop() } catch (_: Exception) {}
                                                sherpaRecognizer = null
                                                audioRecord = null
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
                                Column(Modifier.weight(1f)) {
                                    Text("Высокая контрастность", fontWeight = FontWeight.Medium)
                                    Text("Чёрный фон и яркий текст для лучшей читаемости", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                Switch(checked = highContrast, onCheckedChange = { highContrast = it })
                            }
                            HorizontalDivider()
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
                            HorizontalDivider()
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text("Ориентация экрана", fontWeight = FontWeight.Medium)
                                    Text("Переключить книжную и альбомную ориентацию",
                                        fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                OutlinedButton(onClick = {
                                    val currentlyLandscape = context.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
                                    activity?.requestedOrientation = if (currentlyLandscape) ActivityInfo.SCREEN_ORIENTATION_PORTRAIT else ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
                                }) { Text("Повернуть") }
                            }
                        }

                        SettingsCard(title = "Распознавание речи", subtitle = "GigaAM v3 E2E RNNT · встроенная офлайн-модель с пунктуацией") {
                            Text("Шумоподавление включается автоматически, если его поддерживает телефон. При запуске выполняется калибровка уровня фонового шума.", fontSize = 13.sp, lineHeight = 19.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            HorizontalDivider()
                            Text("Русская модель GigaAM v3 E2E RNNT уже включена в APK", fontWeight = FontWeight.SemiBold)
                            Text(
                                if (gigaAmModelReady) "Модель доступна. Офлайн-распознавание работает без интернета и Google Speech Services."
                                else "Файлы GigaAM v3 не найдены в установочном пакете. Переустановите APK.",
                                fontSize = 13.sp, lineHeight = 19.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text("Использовать онлайн-распознавание", fontWeight = FontWeight.Medium)
                                    Text("Системный сервис Android; нужен интернет",
                                        fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                Switch(checked = onlineMode, onCheckedChange = { onlineMode = it })
                            }
                            HorizontalDivider()
                            HorizontalDivider()
                            Text("Словарь пользователя", fontWeight = FontWeight.SemiBold)
                            Text("Одна строка — одна замена: как распознано = как правильно.", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            OutlinedTextField(value = vocabulary, onValueChange = { vocabulary = it }, modifier = Modifier.fillMaxWidth(), minLines = 3, maxLines = 7, label = { Text("Пользовательские слова и имена") }, placeholder = { Text("асатороф = Асаторов\\nгига ам = GigaAM") })
                            Text("Фильтрация фонового шума: системный NoiseSuppressor (если доступен) и адаптивный порог тишины. Автоматически отличать людей друг от друга по одному микрофону нельзя гарантировать без отдельной модели разделения говорящих.", fontSize = 13.sp, lineHeight = 19.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        }
    }
}

private fun applyVocabulary(value: String, dictionary: String): String {
    var result = value
    dictionary.lineSequence().forEach { raw ->
        val parts = raw.split("=", limit = 2)
        if (parts.size == 2 && parts[0].trim().isNotEmpty() && parts[1].trim().isNotEmpty()) {
            val source = Regex.escape(parts[0].trim())
            result = result.replace(Regex("(?i)(?<![\\\\p{L}\\\\p{N}])$source(?![\\\\p{L}\\\\p{N}])"), parts[1].trim())
        }
    }
    return result
}

private fun formatSpeechText(value: String): String {
    var text = value.trim().replace(Regex("\\s+"), " ")
    if (text.isEmpty()) return text

    text = text.replace(Regex("\\s+([,.!?])"), "$1")
    text = text.replace(Regex("(?i)\\s+(но|однако|а)\\s+"), ", $1 ")

    // Если распознаватель уже вернул знак, сохраняем его.
    if (text.last() !in ".!?…") {
        val normalized = text.lowercase().trim().trimEnd('.', ',', ';', ':')
        val firstWord = normalized.substringBefore(" ")
        val lastWord = normalized.substringAfterLast(" ")
        val questionWords = setOf(
            "кто", "что", "где", "куда", "откуда", "когда",
            "почему", "зачем", "как", "сколько", "какой",
            "какая", "какое", "какие", "чей", "чья", "чьё", "чьи"
        )
        val question = firstWord in questionWords || lastWord == "ли" ||
            Regex("\\b(неужели|разве)\\b").containsMatchIn(normalized)
        val exclamations = setOf("ой", "ах", "ух", "ура", "ого", "вау", "браво", "ай", "фу")
        val exclamation = firstWord in exclamations ||
            Regex("^(как же|ну и)\\b").containsMatchIn(normalized)

        text += when {
            question -> "?"
            exclamation -> "!"
            else -> "."
        }
    }

    return text.replaceFirstChar { if (it.isLowerCase()) it.titlecase() else it.toString() }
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