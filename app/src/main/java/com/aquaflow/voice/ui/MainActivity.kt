package com.aquaflow.voice.ui

import android.Manifest
import android.accessibilityservice.AccessibilityServiceInfo
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.provider.Settings
import android.view.accessibility.AccessibilityManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.aquaflow.voice.ai.DictationUiState
import com.aquaflow.voice.ai.StreamingDictationSession
import com.aquaflow.voice.config.AppSettings
import com.aquaflow.voice.config.DictationHistoryItem
import com.aquaflow.voice.config.EngineMode
import com.aquaflow.voice.config.TriggerKeyMode
import com.aquaflow.voice.service.AquaVoiceAccessibilityService

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val settings = AppSettings.getInstance(this)
        setContent {
            AquaFlowTheme {
                AquaFlowMainScreen(settings = settings)
            }
        }
    }
}

@Composable
fun AquaFlowMainScreen(settings: AppSettings) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()

    var selectedTab by remember { mutableIntStateOf(0) }
    var hasMicPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.RECORD_AUDIO
            ) == PackageManager.PERMISSION_GRANTED
        )
    }
    var isAccessibilityEnabled by remember {
        mutableStateOf(checkAccessibilityServiceEnabled(context))
    }
    val serviceRunning by AquaVoiceAccessibilityService.isRunningFlow.collectAsState()

    val micPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasMicPermission = granted
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                hasMicPermission = ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.RECORD_AUDIO
                ) == PackageManager.PERMISSION_GRANTED
                isAccessibilityEnabled = checkAccessibilityServiceEnabled(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    // In-app standalone test session so the user can test Push-to-Talk & API keys immediately
    val testSession = remember {
        StreamingDictationSession(scope = scope, settings = settings)
    }
    val testUiState by testSession.uiState.collectAsState()

    Scaffold(
        containerColor = AquaBackground,
        bottomBar = {
            NavigationBar(containerColor = AquaSurface) {
                NavigationBarItem(
                    selected = selectedTab == 0,
                    onClick = { selectedTab = 0 },
                    icon = { Icon(Icons.Default.Mic, contentDescription = null) },
                    label = { Text("ホーム & テスト") }
                )
                NavigationBarItem(
                    selected = selectedTab == 1,
                    onClick = { selectedTab = 1 },
                    icon = { Icon(Icons.Default.Settings, contentDescription = null) },
                    label = { Text("エンジン & API") }
                )
                NavigationBarItem(
                    selected = selectedTab == 2,
                    onClick = { selectedTab = 2 },
                    icon = { Icon(Icons.Default.Tune, contentDescription = null) },
                    label = { Text("辞書 & 操作設定") }
                )
            }
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            HeaderBanner(isReady = hasMicPermission && (isAccessibilityEnabled || serviceRunning))

            when (selectedTab) {
                0 -> HomeAndPlaygroundTab(
                    settings = settings,
                    hasMicPermission = hasMicPermission,
                    isAccessibilityEnabled = isAccessibilityEnabled || serviceRunning,
                    onRequestMic = { micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO) },
                    onOpenAccessibilitySettings = {
                        context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                    },
                    onGoToApiTab = { selectedTab = 1 },
                    testSession = testSession,
                    testUiState = testUiState
                )

                1 -> EngineAndApiTab(settings = settings)
                2 -> DictionaryAndTriggerTab(settings = settings)
            }
        }
    }
}

@Composable
private fun HeaderBanner(isReady: Boolean) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column {
            Text(
                text = "AquaFlow Voice",
                fontSize = 22.sp,
                fontWeight = FontWeight.Bold,
                color = AquaTextPrimary
            )
            Text(
                text = "超低遅延 AI Push-to-Talk 音声入力",
                fontSize = 13.sp,
                color = AquaTextSecondary
            )
        }
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(50))
                .background(if (isReady) Color(0x2210B981) else Color(0x22F59E0B))
                .padding(horizontal = 12.dp, vertical = 6.dp)
        ) {
            Text(
                text = if (isReady) "● 常駐アクティブ" else "● セットアップ未完了",
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                color = if (isReady) AquaEmerald else Color(0xFFFBBF24)
            )
        }
    }
}

@Composable
private fun HomeAndPlaygroundTab(
    settings: AppSettings,
    hasMicPermission: Boolean,
    isAccessibilityEnabled: Boolean,
    onRequestMic: () -> Unit,
    onOpenAccessibilitySettings: () -> Unit,
    onGoToApiTab: () -> Unit,
    testSession: StreamingDictationSession,
    testUiState: DictationUiState
) {
    val context = LocalContext.current
    val hasAnyApiKey = settings.groqApiKey.isNotBlank() || settings.geminiApiKey.isNotBlank()
    var playgroundText by remember { mutableStateOf("") }
    val history by settings.historyFlow.collectAsState()

    // Setup Checklist Card
    Card(
        colors = CardDefaults.cardColors(containerColor = AquaCard),
        shape = RoundedCornerShape(18.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = "クイックセットアップ (3ステップ)",
                fontWeight = FontWeight.Bold,
                fontSize = 15.sp,
                color = AquaTextPrimary
            )

            SetupStepRow(
                title = "1. APIキーを設定 (Groq または Gemini)",
                subtitle = if (hasAnyApiKey) {
                    "設定済み (${settings.resolveEffectiveEngine().title})"
                } else {
                    "クラウド高速認識のためAPIキーを1つ登録してください"
                },
                done = hasAnyApiKey,
                actionLabel = if (hasAnyApiKey) "変更" else "設定する",
                onAction = onGoToApiTab
            )

            SetupStepRow(
                title = "2. マイク録音権限を許可",
                subtitle = if (hasMicPermission) "16kHz 低遅延PCM録音が有効です" else "音声のキャプチャに必要です",
                done = hasMicPermission,
                actionLabel = "許可する",
                onAction = onRequestMic
            )

            SetupStepRow(
                title = "3. ユーザー補助サービスをONにする",
                subtitle = if (isAccessibilityEnabled) {
                    "どのアプリ上でも音量キー長押しで即音声入力できます"
                } else {
                    "音量ダウン長押し検知・フローティング表示・カーソル位置ペーストに必要です"
                },
                done = isAccessibilityEnabled,
                actionLabel = "設定を開く",
                onAction = onOpenAccessibilitySettings
            )

            if (!isAccessibilityEnabled) {
                Text(
                    text = "💡 Android 13以降でAPKから直接インストールした場合、ユーザー補助がグレーアウトしていたら「設定 > アプリ > AquaFlow Voice > 右上の︙ > 制限付き設定を許可」を押すとONにできます。",
                    fontSize = 11.5.sp,
                    color = AquaTextSecondary,
                    lineHeight = 16.sp
                )
            }
        }
    }

    // In-App Live Push-to-Talk Playground Card
    Card(
        colors = CardDefaults.cardColors(containerColor = AquaCard),
        border = BorderStroke(1.dp, Color(0x3300E5FF)),
        shape = RoundedCornerShape(18.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = "テストプレイグラウンド",
                fontWeight = FontWeight.Bold,
                fontSize = 15.sp,
                color = AquaCyan
            )
            Text(
                text = "下のボタンを押している間だけ話すか（例:「えーっと明日の14時、あ、やっぱり15時にSlackで連絡します」）、入力欄にカーソルを置いて音量ダウンキーを長押ししてください。",
                fontSize = 12.5.sp,
                color = AquaTextSecondary,
                lineHeight = 17.sp
            )

            // Live Status Preview Pill inside Playground
            PlaygroundLiveStatusBanner(state = testUiState)

            OutlinedTextField(
                value = playgroundText,
                onValueChange = { playgroundText = it },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(116.dp),
                placeholder = {
                    Text("ここに整形済みのテキストが即座に入力されます…", fontSize = 13.sp)
                },
                shape = RoundedCornerShape(12.dp)
            )

            // Touch Hold-to-Talk Test Button
            var isPressing by remember { mutableStateOf(false) }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(54.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(if (isPressing) AquaSky else Color(0xFF0284C7))
                    .pointerInput(hasMicPermission, hasAnyApiKey) {
                        detectTapGestures(
                            onPress = {
                                if (!hasMicPermission) {
                                    onRequestMic()
                                    return@detectTapGestures
                                }
                                isPressing = true
                                val started = testSession.startPushToTalk(
                                    targetPackageName = context.packageName
                                )
                                try {
                                    tryAwaitRelease()
                                } finally {
                                    isPressing = false
                                    if (started) {
                                        testSession.finishPushToTalk { polished ->
                                            playgroundText = if (playgroundText.isBlank()) {
                                                polished
                                            } else {
                                                "$playgroundText\n$polished"
                                            }
                                            true
                                        }
                                    }
                                }
                            }
                        )
                    },
                contentAlignment = Alignment.Center
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Default.Mic,
                        contentDescription = null,
                        tint = Color.White
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = if (isPressing) "録音中… 指を離すとAI整形＆入力" else "長押ししている間だけ話す (Push-to-Talk)",
                        color = Color.White,
                        fontWeight = FontWeight.Bold,
                        fontSize = 14.sp
                    )
                }
            }
        }
    }

    // Recent Dictation History & Latency Card
    if (history.isNotEmpty()) {
        Card(
            colors = CardDefaults.cardColors(containerColor = AquaCard),
            shape = RoundedCornerShape(18.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "最近の音声入力ログ・反応速度",
                        fontWeight = FontWeight.Bold,
                        fontSize = 15.sp,
                        color = AquaTextPrimary
                    )
                    IconButton(onClick = { settings.clearHistory() }) {
                        Icon(
                            Icons.Default.DeleteOutline,
                            contentDescription = "履歴削除",
                            tint = AquaTextSecondary
                        )
                    }
                }

                history.take(8).forEach { item ->
                    HistoryItemCard(item = item, context = context)
                }
            }
        }
    }
}

@Composable
private fun PlaygroundLiveStatusBanner(state: DictationUiState) {
    when (state) {
        is DictationUiState.Idle -> {}
        is DictationUiState.Listening -> {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color(0xFF091326))
                    .padding(12.dp)
            ) {
                Column {
                    Text(
                        text = "● REC ${"%.1f".format(state.elapsedMs / 1000f)}s (リアルタイムプレビュー)",
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.Bold,
                        color = AquaCyan
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = state.livePreviewText.ifBlank { "聞き取り中…" },
                        fontSize = 13.5.sp,
                        color = AquaTextPrimary
                    )
                }
            }
        }

        is DictationUiState.Refining -> {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color(0x22A855F7))
                    .padding(12.dp)
            ) {
                Text(
                    text = "✦ AI高速整形中: ${state.previewText}",
                    fontSize = 13.sp,
                    color = Color(0xFFD8B4FE)
                )
            }
        }

        is DictationUiState.Completed -> {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color(0x2210B981))
                    .padding(10.dp)
            ) {
                Text(
                    text = "✓ 完了 (${state.latencyMs}ms): ${state.insertedText}",
                    fontSize = 12.5.sp,
                    color = AquaEmerald
                )
            }
        }

        is DictationUiState.Error -> {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color(0x22EF4444))
                    .padding(10.dp)
            ) {
                Text(
                    text = "⚠ ${state.message}",
                    fontSize = 12.5.sp,
                    color = Color(0xFFFCA5A5)
                )
            }
        }
    }
}

@Composable
private fun HistoryItemCard(item: DictationHistoryItem, context: Context) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(AquaSurface)
            .padding(12.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "⚡ ${item.latencyMs} ms",
                fontSize = 11.5.sp,
                fontWeight = FontWeight.Bold,
                color = AquaCyan
            )
            Icon(
                imageVector = Icons.Default.ContentCopy,
                contentDescription = "コピー",
                tint = AquaTextSecondary,
                modifier = Modifier
                    .size(18.dp)
                    .clickable {
                        val cm =
                            context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        cm.setPrimaryClip(ClipData.newPlainText("AquaFlow", item.polishedText))
                        Toast.makeText(context, "コピーしました", Toast.LENGTH_SHORT).show()
                    }
            )
        }
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = item.polishedText,
            fontSize = 13.5.sp,
            color = AquaTextPrimary
        )
        if (item.rawText.isNotBlank() && item.rawText != item.polishedText) {
            Spacer(modifier = Modifier.height(3.dp))
            Text(
                text = "元音声: ${item.rawText}",
                fontSize = 11.sp,
                color = AquaTextSecondary
            )
        }
    }
}

@Composable
private fun SetupStepRow(
    title: String,
    subtitle: String,
    done: Boolean,
    actionLabel: String,
    onAction: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Row(
            modifier = Modifier.weight(1f),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = if (done) Icons.Default.CheckCircle else Icons.Default.Warning,
                contentDescription = null,
                tint = if (done) AquaEmerald else Color(0xFFFBBF24),
                modifier = Modifier.size(20.dp)
            )
            Spacer(modifier = Modifier.width(10.dp))
            Column {
                Text(
                    text = title,
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = AquaTextPrimary
                )
                Text(
                    text = subtitle,
                    fontSize = 11.5.sp,
                    color = AquaTextSecondary
                )
            }
        }
        Spacer(modifier = Modifier.width(8.dp))
        if (!done) {
            Button(
                onClick = onAction,
                colors = ButtonDefaults.buttonColors(containerColor = AquaCyan),
                shape = RoundedCornerShape(10.dp)
            ) {
                Text(actionLabel, color = Color(0xFF031525), fontSize = 12.sp, fontWeight = FontWeight.Bold)
            }
        } else {
            OutlinedButton(
                onClick = onAction,
                shape = RoundedCornerShape(10.dp)
            ) {
                Text(actionLabel, fontSize = 12.sp)
            }
        }
    }
}

@Composable
private fun EngineAndApiTab(settings: AppSettings) {
    val context = LocalContext.current
    var groqKey by remember { mutableStateOf(settings.groqApiKey) }
    var geminiKey by remember { mutableStateOf(settings.geminiApiKey) }
    var showGroq by remember { mutableStateOf(false) }
    var showGemini by remember { mutableStateOf(false) }
    var selectedEngine by remember { mutableStateOf(settings.engineMode) }
    var enableStreaming by remember { mutableStateOf(settings.enableStreamingPreview) }
    var enablePolish by remember { mutableStateOf(settings.enableLlmPolish) }
    var enableContext by remember { mutableStateOf(settings.enableContextAwareness) }

    Card(
        colors = CardDefaults.cardColors(containerColor = AquaCard),
        shape = RoundedCornerShape(18.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = "クラウドAPIキー (端末内AES-256暗号化保存)",
                fontWeight = FontWeight.Bold,
                fontSize = 15.sp,
                color = AquaTextPrimary
            )

            OutlinedTextField(
                value = groqKey,
                onValueChange = {
                    groqKey = it
                    settings.groqApiKey = it
                },
                label = { Text("Groq API Key (gsk_...)") },
                placeholder = { Text("gsk_xxxxxxxxxxxxxxxx") },
                singleLine = true,
                visualTransformation = if (showGroq) VisualTransformation.None else PasswordVisualTransformation(),
                trailingIcon = {
                    IconButton(onClick = { showGroq = !showGroq }) {
                        Icon(
                            if (showGroq) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                            contentDescription = null
                        )
                    }
                },
                modifier = Modifier.fillMaxWidth()
            )

            OutlinedTextField(
                value = geminiKey,
                onValueChange = {
                    geminiKey = it
                    settings.geminiApiKey = it
                },
                label = { Text("Google Gemini API Key (AIza...)") },
                placeholder = { Text("AIzaSyXXXXXXXXXXXXXXXX") },
                singleLine = true,
                visualTransformation = if (showGemini) VisualTransformation.None else PasswordVisualTransformation(),
                trailingIcon = {
                    IconButton(onClick = { showGemini = !showGemini }) {
                        Icon(
                            if (showGemini) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                            contentDescription = null
                        )
                    }
                },
                modifier = Modifier.fillMaxWidth()
            )

            Button(
                onClick = {
                    settings.groqApiKey = groqKey
                    settings.geminiApiKey = geminiKey
                    Toast.makeText(context, "APIキーを暗号化保存しました", Toast.LENGTH_SHORT).show()
                },
                colors = ButtonDefaults.buttonColors(containerColor = AquaCyan),
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp)
            ) {
                Text("保存する", color = Color(0xFF031525), fontWeight = FontWeight.Bold)
            }
        }
    }

    Card(
        colors = CardDefaults.cardColors(containerColor = AquaCard),
        shape = RoundedCornerShape(18.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = "認識・AI整形パイプライン選択",
                fontWeight = FontWeight.Bold,
                fontSize = 15.sp,
                color = AquaTextPrimary
            )

            EngineMode.entries.forEach { mode ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(if (selectedEngine == mode) Color(0x2200E5FF) else AquaSurface)
                        .clickable {
                            selectedEngine = mode
                            settings.engineMode = mode
                        }
                        .padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    RadioButton(
                        selected = selectedEngine == mode,
                        onClick = {
                            selectedEngine = mode
                            settings.engineMode = mode
                        }
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Column {
                        Text(
                            text = mode.title,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 13.5.sp,
                            color = AquaTextPrimary
                        )
                        Text(
                            text = mode.subtitle,
                            fontSize = 11.5.sp,
                            color = AquaTextSecondary
                        )
                    }
                }
            }

            SettingSwitchRow(
                title = "録音中のリアルタイム文字起こしプレビュー",
                subtitle = "ボタンを押して話している最中にフローティングバーへ逐次テキストを表示します",
                checked = enableStreaming,
                onCheckedChange = {
                    enableStreaming = it
                    settings.enableStreamingPreview = it
                }
            )

            SettingSwitchRow(
                title = "LLMによるフィラー除去・言い直し修正",
                subtitle = "「えー」「あのー」の除去、言い直しの反映、自然な句読点付与を行います",
                checked = enablePolish,
                onCheckedChange = {
                    enablePolish = it
                    settings.enableLlmPolish = it
                }
            )

            SettingSwitchRow(
                title = "アクティブアプリ別の文脈自動適応",
                subtitle = "Slack/LINEでは自然なチャット調、メールでは丁寧な改行、メモでは箇条書きに最適化します",
                checked = enableContext,
                onCheckedChange = {
                    enableContext = it
                    settings.enableContextAwareness = it
                }
            )
        }
    }
}

@Composable
private fun DictionaryAndTriggerTab(settings: AppSettings) {
    var triggerMode by remember { mutableStateOf(settings.triggerKeyMode) }
    var holdMs by remember { mutableLongStateOf(settings.holdThresholdMs) }
    var onlyFocused by remember { mutableStateOf(settings.onlyWhenInputFocused) }
    var showFloatingPill by remember { mutableStateOf(settings.showFloatingMicPill) }
    var dictionary by remember { mutableStateOf(settings.customDictionary) }
    var instructions by remember { mutableStateOf(settings.customInstructions) }

    Card(
        colors = CardDefaults.cardColors(containerColor = AquaCard),
        shape = RoundedCornerShape(18.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = "Push-to-Talk トリガー設定",
                fontWeight = FontWeight.Bold,
                fontSize = 15.sp,
                color = AquaTextPrimary
            )

            TriggerKeyMode.entries.forEach { mode ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable {
                            triggerMode = mode
                            settings.triggerKeyMode = mode
                        }
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    RadioButton(
                        selected = triggerMode == mode,
                        onClick = {
                            triggerMode = mode
                            settings.triggerKeyMode = mode
                        }
                    )
                    Text(text = mode.title, fontSize = 13.5.sp, color = AquaTextPrimary)
                }
            }

            Column {
                Text(
                    text = "長押し判定時間: ${holdMs}ms (短押し時は通常の音量変更が動作します)",
                    fontSize = 12.5.sp,
                    color = AquaTextSecondary
                )
                Slider(
                    value = holdMs.toFloat(),
                    onValueChange = {
                        holdMs = it.toLong()
                        settings.holdThresholdMs = holdMs
                    },
                    valueRange = 150f..480f
                )
            }

            SettingSwitchRow(
                title = "テキスト入力欄フォーカス時のみ反応",
                subtitle = "ONにすると動画視聴中などの音量ボタン長押しと干渉しません",
                checked = onlyFocused,
                onCheckedChange = {
                    onlyFocused = it
                    settings.onlyWhenInputFocused = it
                }
            )

            SettingSwitchRow(
                title = "画面端にフローティング録音ボタンも表示",
                subtitle = "机にスマホを置いた状態で指で押している間だけ録音したい場合に便利です",
                checked = showFloatingPill,
                onCheckedChange = {
                    showFloatingPill = it
                    settings.showFloatingMicPill = it
                    AquaVoiceAccessibilityService.activeInstance?.refreshFloatingPillSetting()
                }
            )
        }
    }

    Card(
        colors = CardDefaults.cardColors(containerColor = AquaCard),
        shape = RoundedCornerShape(18.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = "カスタム辞書 & カスタム指示 (Aqua Voice風チューニング)",
                fontWeight = FontWeight.Bold,
                fontSize = 15.sp,
                color = AquaTextPrimary
            )
            Text(
                text = "よく使う専門用語・社名・人名・プロダクト名をカンマまたは改行区切りで登録すると、音声認識とLLM整形の両方で優先的に正確な表記へ補正されます。",
                fontSize = 12.sp,
                color = AquaTextSecondary
            )

            OutlinedTextField(
                value = dictionary,
                onValueChange = {
                    dictionary = it
                    settings.customDictionary = it
                },
                label = { Text("カスタム辞書 (固有名詞・技術用語)") },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(110.dp)
            )

            OutlinedTextField(
                value = instructions,
                onValueChange = {
                    instructions = it
                    settings.customInstructions = it
                },
                label = { Text("追加スタイル指示 (任意)") },
                placeholder = { Text("例: 句点は全角「。」を使い、数字は半角アラビア数字に統一する") },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(92.dp)
            )
        }
    }
}

@Composable
private fun SettingSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                fontSize = 13.5.sp,
                fontWeight = FontWeight.Medium,
                color = AquaTextPrimary
            )
            Text(
                text = subtitle,
                fontSize = 11.5.sp,
                color = AquaTextSecondary
            )
        }
        Spacer(modifier = Modifier.width(10.dp))
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

private fun checkAccessibilityServiceEnabled(context: Context): Boolean {
    val am = context.getSystemService(Context.ACCESSIBILITY_SERVICE) as? AccessibilityManager
        ?: return false
    val enabledList = am.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
    return enabledList.any { info ->
        info.resolveInfo?.serviceInfo?.packageName == context.packageName &&
            info.resolveInfo?.serviceInfo?.name == AquaVoiceAccessibilityService::class.java.name
    }
}
