package com.example.appplan

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.AudioManager
import android.media.ToneGenerator
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.speech.tts.TextToSpeech
import android.util.Base64
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import kotlin.math.max
import kotlin.math.min

data class CommCard(
    val id: String,
    val emoji: String = "⭐",
    val label: String,
    val speech: String,
    val cat: Int,
    val imgBase64: String? = null,
    val custom: Boolean = false
)

private val CATS = listOf(
    "日常需求" to Color(0xFF1565C0),
    "身體不適" to Color(0xFF6A1B9A)
)

private val DEFAULTS = listOf(
    // 日常需求（4 種）
    CommCard("d0", "🥤", "喝水", "老師，我想喝水", 0),
    CommCard("d1", "🚻", "上廁所", "老師，我想上廁所", 0),
    CommCard("d2", "🍚", "肚子餓", "老師，我想吃東西，我肚子餓", 0),
    CommCard("d3", "😴", "休息", "老師，我想休息", 0),
    // 身體不適（4 種）
    CommCard("d4", "🤕", "頭痛", "老師，我頭痛", 1),
    CommCard("d5", "🤒", "肚子痛", "老師，我肚子痛", 1),
    CommCard("d6", "🌡️", "發燒", "老師，我發燒了", 1),
    CommCard("d7", "🤢", "想吐", "老師，我想吐", 1)
)

class MainActivity : ComponentActivity(), TextToSpeech.OnInitListener {
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var pendingText: String? = null
    private var triedFallback = false
    private var debugMsg by mutableStateOf("TTS 啟動中...")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        tts = TextToSpeech(this, this, "com.google.android.tts")
        setContent {
            MaterialTheme(colorScheme = lightColorScheme(background = Color(0xFFFFF8E1))) {
                MariaListenApp(
                    statusExtra = debugMsg,
                    onSpeak = ::speakText
                )
            }
        }
    }

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            val engine = tts
            if (engine == null) {
                debugMsg = "TTS 實例為空"
                return
            }
            engine.setSpeechRate(0.9f)
            engine.setPitch(1.0f)
            ttsReady = true
            debugMsg = if (triedFallback) "預設 TTS 已就緒" else "Google TTS 已就緒"
            pendingText?.let { queued ->
                pendingText = null
                doSpeak(queued)
            }
        } else if (!triedFallback) {
            triedFallback = true
            debugMsg = "指定引擎失敗($status)，改用預設引擎"
            tts?.shutdown()
            tts = TextToSpeech(this, this)
        } else {
            debugMsg = "TTS 初始化失敗($status)"
        }
    }

    private fun doSpeak(text: String) {
        if (text.isBlank()) return
        val r = tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "tts_${System.currentTimeMillis()}")
        debugMsg = if (r == TextToSpeech.SUCCESS) "已送出播報：$text" else "播報回傳錯誤($r)"
    }

    private fun speakText(text: String) {
        if (text.isBlank()) return
        if (ttsReady) {
            doSpeak(text)
        } else {
            pendingText = text
            debugMsg = "等待 TTS 就緒，已排隊：$text"
        }
    }

    override fun onDestroy() {
        tts?.stop()
        tts?.shutdown()
        super.onDestroy()
    }
}

@Composable
fun MariaListenApp(
    statusExtra: String,
    onSpeak: (String) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var customs by remember { mutableStateOf(loadCustoms(context)) }
    var activeTab by remember { mutableIntStateOf(0) }
    var editMode by remember { mutableStateOf(false) }
    var hitId by remember { mutableStateOf<String?>(null) }
    var noteMsg by remember { mutableStateOf("") }
    var lastTapMs by remember { mutableLongStateOf(0L) }
    var showAddDialog by remember { mutableStateOf(false) }
    var holdProgress by remember { mutableFloatStateOf(0f) }
    var isHolding by remember { mutableStateOf(false) }

    LaunchedEffect(isHolding, editMode) {
        if (isHolding && !editMode) {
            val start = System.currentTimeMillis()
            while (isHolding) {
                holdProgress = ((System.currentTimeMillis() - start) / 3000f).coerceIn(0f, 1f)
                if (holdProgress >= 1f) {
                    editMode = true
                    isHolding = false
                    vibrateDevice(context, longArrayOf(0, 200))
                }
                delay(16L)
            }
        }
        holdProgress = 0f
    }

    fun canTap(): Boolean {
        val now = System.currentTimeMillis()
        return if (now - lastTapMs >= 400L) {
            lastTapMs = now
            true
        } else {
            false
        }
    }

    val visibleCards = remember(customs, activeTab) {
        (DEFAULTS + customs).filter { it.cat == activeTab }
    }
    val statusText = when {
        editMode -> "編輯模式：可新增或刪除自訂圖卡，點右上鎖頭離開"
        noteMsg.isNotEmpty() -> noteMsg
        else -> statusExtra
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFFFFF8E1))
            .systemBarsPadding()
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // 頂部分類列 + 鎖頭解鎖按鈕
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            CATS.forEachIndexed { index, (title, color) ->
                val selected = index == activeTab
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(56.dp)
                        .clip(RoundedCornerShape(16.dp))
                        .background(if (selected) color else Color.White)
                        .border(3.dp, color, RoundedCornerShape(16.dp))
                        .clickable {
                            activeTab = index
                            noteMsg = ""
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = title,
                        color = if (selected) Color.White else color,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }

            Box(
                modifier = Modifier
                    .size(52.dp)
                    .clip(CircleShape)
                    .background(if (editMode) Color(0xFFC62828) else Color(0xFF616161))
                    .pointerInput(editMode) {
                        detectTapGestures(
                            onPress = {
                                if (!editMode) {
                                    isHolding = true
                                    tryAwaitRelease()
                                    isHolding = false
                                }
                            },
                            onTap = {
                                if (editMode) {
                                    editMode = false
                                    noteMsg = ""
                                } else {
                                    noteMsg = "請長按鎖頭 3 秒解鎖編輯"
                                }
                            }
                        )
                    },
                contentAlignment = Alignment.Center
            ) {
                if (holdProgress > 0f) {
                    Canvas(Modifier.fillMaxSize()) {
                        drawRect(
                            color = Color.White.copy(alpha = 0.55f),
                            topLeft = Offset(0f, size.height * (1f - holdProgress)),
                            size = Size(size.width, size.height * holdProgress)
                        )
                    }
                }
                Text(if (editMode) "🔓" else "🔒", fontSize = 24.sp)
            }
        }

        if (statusText.isNotEmpty()) {
            Text(
                text = statusText,
                color = Color(0xFFC62828),
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium
            )
        }

        // 2 欄大圖卡網格
        LazyVerticalGrid(
            columns = GridCells.Fixed(2),
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            contentPadding = PaddingValues(8.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            items(visibleCards, key = { it.id }) { card ->
                val isHit = card.id == hitId
                val scale by animateFloatAsState(if (isHit) 1.08f else 1f, label = "scale")
                val borderColor = if (isHit) Color(0xFFFF6F00) else CATS[activeTab].second

                Box(
                    modifier = Modifier
                        .aspectRatio(1f)
                        .scale(scale)
                        .clip(RoundedCornerShape(24.dp))
                        .background(if (isHit) Color(0xFFFFEB3B) else Color.White)
                        .border(if (isHit) 8.dp else 4.dp, borderColor, RoundedCornerShape(24.dp))
                        .clickable {
                            if (canTap()) {
                                hitId = card.id
                                onSpeak(card.speech)
                                vibrateDevice(context, longArrayOf(0, 80))
                                scope.launch {
                                    delay(900L)
                                    if (hitId == card.id) hitId = null
                                }
                            }
                        }
                        .padding(14.dp)
                ) {
                    Column(
                        modifier = Modifier.fillMaxSize(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center
                    ) {
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 6.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            val bmp = remember(card.imgBase64) { card.imgBase64?.let(::base64ToBitmap) }
                            if (bmp != null) {
                                Image(
                                    bitmap = bmp.asImageBitmap(),
                                    contentDescription = card.label,
                                    contentScale = ContentScale.Fit,
                                    modifier = Modifier
                                        .size(104.dp)
                                        .clip(RoundedCornerShape(14.dp))
                                )
                            } else {
                                Text(card.emoji, fontSize = 52.sp)
                            }
                        }
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = card.label,
                            color = Color(0xFF1A1A1A),
                            fontSize = 24.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1
                        )
                    }

                    if (editMode && card.custom) {
                        Box(
                            modifier = Modifier
                                .align(Alignment.TopEnd)
                                .size(38.dp)
                                .clip(CircleShape)
                                .background(Color(0xFFC62828))
                                .clickable {
                                    customs = customs.filterNot { it.id == card.id }
                                    saveCustoms(context, customs)
                                },
                            contentAlignment = Alignment.Center
                        ) {
                            Text("✕", color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }

            if (editMode) {
                item(key = "add_btn") {
                    Box(
                        modifier = Modifier
                            .aspectRatio(1f)
                            .clip(RoundedCornerShape(24.dp))
                            .border(BorderStroke(4.dp, Color(0xFF5D5D5D)), RoundedCornerShape(24.dp))
                            .clickable { showAddDialog = true },
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "＋ 新增圖卡",
                            color = Color(0xFF5D5D5D),
                            fontSize = 22.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }
        }

        // 底部緊急呼叫按鈕
        Button(
            onClick = {
                if (canTap()) {
                    vibrateDevice(context, longArrayOf(0, 200, 100, 200))
                    playBeepAlert()
                    scope.launch {
                        delay(1100L)
                        onSpeak("老師，請過來幫幫我")
                    }
                }
            },
            modifier = Modifier
                .fillMaxWidth()
                .height(80.dp),
            shape = RoundedCornerShape(20.dp),
            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFC62828))
        ) {
            Text(
                text = "🔔 呼叫老師幫忙",
                fontSize = 28.sp,
                fontWeight = FontWeight.Bold,
                color = Color.White
            )
        }
    }

    if (showAddDialog) {
        AddCardDialog(
            onDismiss = { showAddDialog = false },
            onSave = { label, speech, img ->
                val updated = customs + CommCard(
                    id = "c${System.currentTimeMillis()}",
                    label = label,
                    speech = speech.ifBlank { "老師，我想$label" },
                    cat = activeTab,
                    imgBase64 = img,
                    custom = true
                )
                customs = updated
                saveCustoms(context, updated)
                showAddDialog = false
            }
        )
    }
}

@Composable
private fun AddCardDialog(onDismiss: () -> Unit, onSave: (String, String, String?) -> Unit) {
    val context = LocalContext.current
    var label by remember { mutableStateOf("") }
    var speech by remember { mutableStateOf("") }
    var imgBase64 by remember { mutableStateOf<String?>(null) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        uri?.let { imgBase64 = uriToBase64(context, it) }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("新增圖卡", fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { picker.launch("image/*") }, modifier = Modifier.fillMaxWidth()) {
                    Text(if (imgBase64 != null) "重新選擇照片" else "選擇照片（可不選）")
                }
                imgBase64?.let(::base64ToBitmap)?.let {
                    Image(
                        bitmap = it.asImageBitmap(),
                        contentDescription = null,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(110.dp)
                            .clip(RoundedCornerShape(8.dp))
                    )
                }
                OutlinedTextField(
                    value = label,
                    onValueChange = { if (it.length <= 12) label = it },
                    label = { Text("按鈕文字（如：散步）") },
                    singleLine = true
                )
                OutlinedTextField(
                    value = speech,
                    onValueChange = { if (it.length <= 40) speech = it },
                    label = { Text("念出句子（留空會自動唸：老師，我想…）") },
                    singleLine = true
                )
            }
        },
        confirmButton = {
            Button(
                onClick = { onSave(label.trim(), speech.trim(), imgBase64) },
                enabled = label.isNotBlank()
            ) { Text("儲存") }
        },
        dismissButton = { OutlinedButton(onClick = onDismiss) { Text("取消") } }
    )
}

private fun vibrateDevice(context: Context, pattern: LongArray) {
    runCatching {
        val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val vm = context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager
            vm.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            context.getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
        }
        vibrator.vibrate(VibrationEffect.createWaveform(pattern, -1))
    }
}

private fun playBeepAlert() {
    Thread {
        runCatching {
            val toneGen = ToneGenerator(AudioManager.STREAM_ALARM, 90)
            repeat(3) {
                toneGen.startTone(ToneGenerator.TONE_PROP_BEEP2, 220)
                Thread.sleep(350)
            }
            toneGen.release()
        }
    }.start()
}

private fun uriToBase64(context: Context, uri: Uri): String? = runCatching {
    context.contentResolver.openInputStream(uri)?.use { stream ->
        val bmp = BitmapFactory.decodeStream(stream) ?: return null
        val scale = min(1f, 600f / max(bmp.width, bmp.height))
        val scaled = Bitmap.createScaledBitmap(
            bmp,
            max(1, (bmp.width * scale).toInt()),
            max(1, (bmp.height * scale).toInt()),
            true
        )
        ByteArrayOutputStream().also { scaled.compress(Bitmap.CompressFormat.JPEG, 80, it) }
            .toByteArray()
            .let { Base64.encodeToString(it, Base64.NO_WRAP) }
    }
}.getOrNull()

private fun base64ToBitmap(str: String): Bitmap? = runCatching {
    Base64.decode(str, Base64.DEFAULT).let { BitmapFactory.decodeByteArray(it, 0, it.size) }
}.getOrNull()

private fun loadCustoms(context: Context): List<CommCard> = runCatching {
    val raw = context.getSharedPreferences("maria_prefs", Context.MODE_PRIVATE)
        .getString("customs", "[]") ?: "[]"
    val arr = JSONArray(raw)
    (0 until arr.length()).map { arr.getJSONObject(it) }.map {
        CommCard(
            id = it.getString("id"),
            emoji = it.optString("emoji", "⭐"),
            label = it.getString("label"),
            speech = it.getString("speech"),
            cat = it.getInt("cat"),
            imgBase64 = it.optString("img").ifBlank { null },
            custom = true
        )
    }
}.getOrDefault(emptyList())

private fun saveCustoms(context: Context, list: List<CommCard>) {
    val arr = JSONArray().apply {
        list.forEach { c ->
            put(JSONObject().apply {
                put("id", c.id)
                put("emoji", c.emoji)
                put("label", c.label)
                put("speech", c.speech)
                put("cat", c.cat)
                put("img", c.imgBase64 ?: "")
            })
        }
    }
    context.getSharedPreferences("maria_prefs", Context.MODE_PRIVATE)
        .edit()
        .putString("customs", arr.toString())
        .apply()
}