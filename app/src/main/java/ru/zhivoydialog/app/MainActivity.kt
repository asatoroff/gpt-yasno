package ru.zhivoydialog.app

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { DialogApp() }
    }
}

@Composable
private fun DialogApp() {
    val context = LocalContext.current
    var dark by remember { mutableStateOf(false) }
    var tab by remember { mutableIntStateOf(0) }
    var listening by remember { mutableStateOf(false) }
    var fullScreen by remember { mutableStateOf(false) }
    var fontSize by remember { mutableFloatStateOf(30f) }
    var autoScroll by remember { mutableStateOf(true) }
    var transcript by remember { mutableStateOf("") }
    var status by remember { mutableStateOf("Нажмите «Начать», чтобы распознать речь") }
    var recognizer by remember { mutableStateOf<SpeechRecognizer?>(null) }
    val scroll = rememberScrollState()

    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) status = "Разрешение получено. Нажмите «Начать»."
        else status = "Для распознавания речи нужен доступ к микрофону."
    }

    fun stop() {
        recognizer?.stopListening()
        recognizer?.destroy()
        recognizer = null
        listening = false
        status = "Распознавание остановлено"
    }

    fun start() {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            permission.launch(Manifest.permission.RECORD_AUDIO)
            return
        }
        if (!SpeechRecognizer.isRecognitionAvailable(context)) {
            status = "На устройстве нет доступного сервиса распознавания речи"
            return
        }
        recognizer?.destroy()
        val speech = SpeechRecognizer.createSpeechRecognizer(context)
        recognizer = speech
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ru-RU")
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
        }
        speech.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) { status = "Слушаю…" }
            override fun onBeginningOfSpeech() { status = "Речь обнаружена" }
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() { status = "Обрабатываю…" }
            override fun onError(error: Int) { listening = false; status = "Ошибка распознавания ($error). Нажмите «Начать» снова." }
            override fun onResults(results: Bundle?) {
                val line = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
                if (line.isNotBlank()) transcript = listOf(transcript, line).filter { it.isNotBlank() }.joinToString("\n")
                if (listening) try { speech.startListening(intent) } catch (_: Exception) { listening = false }
            }
            override fun onPartialResults(partialResults: Bundle?) {
                val line = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
                if (line.isNotBlank()) status = line
            }
            override fun onEvent(eventType: Int, params: Bundle?) {}
        })
        listening = true
        status = "Запускаю распознавание…"
        speech.startListening(intent)
    }

    LaunchedEffect(transcript, autoScroll) {
        if (autoScroll) scroll.animateScrollTo(scroll.maxValue)
    }

    val background = if (dark) Color(0xFF101418) else Color(0xFFF7F8FA)
    val foreground = if (dark) Color(0xFFF4F6F8) else Color(0xFF17202A)
    MaterialTheme(colorScheme = if (dark) darkColorScheme() else lightColorScheme()) {
        Column(Modifier.fillMaxSize().padding(12.dp).then(Modifier), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (!fullScreen) {
                Text("Живой диалог", fontSize = 24.sp, fontWeight = FontWeight.Bold, color = foreground)
                TabRow(selectedTabIndex = tab) {
                    Tab(selected = tab == 0, onClick = { tab = 0 }, text = { Text("Диалог") })
                    Tab(selected = tab == 1, onClick = { tab = 1 }, text = { Text("Настройки") })
                }
            }
            if (tab == 0 || fullScreen) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    IconButton(onClick = { fullScreen = !fullScreen }) { Icon(Icons.Default.Fullscreen, contentDescription = "Полный экран") }
                }
                Surface(Modifier.weight(1f).fillMaxWidth(), color = if (dark) Color(0xFF202830) else Color.White, shape = MaterialTheme.shapes.large) {
                    Column(Modifier.fillMaxSize().verticalScroll(scroll).padding(18.dp)) {
                        Text(
                            transcript.ifBlank { "Здесь будет отображаться распознанная речь…" },
                            fontSize = fontSize.sp,
                            lineHeight = (fontSize * 1.35f).sp,
                            color = foreground
                        )
                    }
                }
                Text(status, color = foreground.copy(alpha = 0.7f), fontSize = 13.sp)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { if (listening) stop() else start() }, modifier = Modifier.weight(1f)) {
                        Icon(if (listening) Icons.Default.Stop else Icons.Default.Mic, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text(if (listening) "Остановить" else "Начать")
                    }
                    OutlinedButton(onClick = { transcript = ""; status = "Текст очищен" }) { Text("Очистить") }
                }
            } else {
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("Настройки", fontSize = 20.sp, fontWeight = FontWeight.SemiBold, color = foreground)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Тёмная тема", color = foreground, modifier = Modifier.weight(1f))
                        Switch(checked = dark, onCheckedChange = { dark = it })
                    }
                    Text("Размер текста: ${fontSize.toInt()} sp", color = foreground)
                    Slider(value = fontSize, onValueChange = { fontSize = it }, valueRange = 20f..48f)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Автопрокрутка", color = foreground, modifier = Modifier.weight(1f))
                        Switch(checked = autoScroll, onCheckedChange = { autoScroll = it })
                    }
                    Text("Калибровка и фильтрация голоса", fontWeight = FontWeight.SemiBold, color = foreground)
                    Text("Эти параметры пока являются демонстрационными. Стандартный Android SpeechRecognizer не умеет надёжно выделять одного выбранного говорящего среди других голосов.", color = foreground)
                    OutlinedButton(onClick = { tab = 0 }, modifier = Modifier.fillMaxWidth()) { Text("Вернуться к диалогу") }
                }
            }
        }
    }
}
