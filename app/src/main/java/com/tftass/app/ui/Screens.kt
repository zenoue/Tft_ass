package com.tftass.app.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.AddPhotoAlternate
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.LayersClear
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.tftass.app.data.ChatTurn
import com.tftass.app.data.ImageUtil

val Gold = Color(0xFFC8AA6E)
val Navy = Color(0xFF0E1420)
val Panel = Color(0xFF1A2333)
val UserBubble = Color(0xFF2A3A55)

private val tftColors = darkColorScheme(
    primary = Gold,
    onPrimary = Navy,
    secondary = Color(0xFF5BC0BE),
    background = Navy,
    surface = Navy,
    surfaceVariant = Panel,
    onBackground = Color(0xFFE8E6E3),
    onSurface = Color(0xFFE8E6E3),
)

@Composable
fun TftTheme(content: @Composable () -> Unit) = MaterialTheme(colorScheme = tftColors, content = content)

private val quickPrompts = listOf(
    "Meta hiện tại" to "Patch TFT hiện tại là bản nào? Liệt kê 5 đội hình mạnh nhất meta, mỗi đội: tướng chủ lực, đồ chuẩn, cách lên cấp.",
    "Ghép đồ" to "Tôi có các mảnh đồ sau, nên ghép gì và cho tướng nào: ",
    "Kinh tế" to "Tôi đang ở vòng __, có __ vàng, __ máu, cấp __. Nên roll, lên cấp hay giữ tiền?",
    "Lõi/Nâng cấp" to "Tôi được chọn giữa các lõi nâng cấp sau, nên chọn cái nào và đi đội gì: ",
    "Xếp đội hình" to "Hướng dẫn cách xếp vị trí cho đội hình: ",
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatScreen(
    vm: ChatViewModel,
    overlayRunning: Boolean,
    onToggleOverlay: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    var input by remember { mutableStateOf("") }
    val listState = rememberLazyListState()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        uri?.let(vm::attachImage)
    }

    val itemCount = vm.turns.size + (if (vm.isBusy) 1 else 0)
    LaunchedEffect(itemCount, vm.streaming?.length) {
        if (itemCount > 0) listState.animateScrollToItem(itemCount - 1)
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("TFT Trợ Lý", color = Gold) },
                actions = {
                    TextButton(onClick = onToggleOverlay) {
                        Icon(if (overlayRunning) Icons.Default.LayersClear else Icons.Default.Layers, null, tint = Gold)
                        Spacer(Modifier.width(4.dp))
                        Text(if (overlayRunning) "Tắt overlay" else "Overlay", color = Gold)
                    }
                    IconButton(onClick = vm::clearChat) { Icon(Icons.Default.DeleteSweep, "Xoá hội thoại") }
                    IconButton(onClick = onOpenSettings) { Icon(Icons.Default.Settings, "Cài đặt") }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Navy),
            )
        },
        containerColor = Navy,
    ) { padding ->
        Column(
            Modifier
                .padding(padding)
                .fillMaxSize()
                .imePadding()
        ) {
            if (vm.settings.apiKey.isBlank()) {
                Card(
                    onClick = onOpenSettings,
                    modifier = Modifier.padding(12.dp).fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = Panel),
                ) {
                    Text(
                        "Chưa có Gemini API key. Chạm để vào Cài đặt và nhập key (lấy miễn phí tại aistudio.google.com).",
                        Modifier.padding(12.dp),
                    )
                }
            }

            LazyColumn(
                state = listState,
                modifier = Modifier.weight(1f).fillMaxWidth(),
                contentPadding = PaddingValues(12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (vm.turns.isEmpty() && !vm.isBusy) {
                    item { WelcomeCard() }
                }
                items(vm.turns) { turn -> Bubble(turn) }
                if (vm.isBusy) {
                    item {
                        Column {
                            vm.status?.let {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp, color = Gold)
                                    Spacer(Modifier.width(8.dp))
                                    Text(it, style = MaterialTheme.typography.bodySmall, color = Gold)
                                }
                                Spacer(Modifier.height(6.dp))
                            }
                            val text = vm.streaming.orEmpty()
                            if (text.isNotEmpty()) Bubble(ChatTurn(fromUser = false, text = text))
                        }
                    }
                }
            }

            vm.error?.let { err ->
                Surface(color = Color(0xFF5A1E1E), modifier = Modifier.fillMaxWidth()) {
                    Row(Modifier.padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(err, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                        IconButton(onClick = vm::dismissError) { Icon(Icons.Default.Close, "Đóng") }
                    }
                }
            }

            Row(
                Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                quickPrompts.forEach { (label, prompt) ->
                    AssistChip(onClick = { input = prompt }, label = { Text(label) })
                }
            }

            vm.pendingImage?.let { b64 ->
                val bmp = remember(b64) { ImageUtil.decode(b64) }
                Row(Modifier.padding(horizontal = 12.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    bmp?.let {
                        Image(
                            it.asImageBitmap(), "Ảnh đính kèm",
                            Modifier.height(64.dp).clip(RoundedCornerShape(8.dp)),
                            contentScale = ContentScale.Fit,
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    Text("Đã đính kèm ảnh", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                    IconButton(onClick = vm::clearImage) { Icon(Icons.Default.Close, "Bỏ ảnh") }
                }
            }

            Row(
                Modifier.fillMaxWidth().padding(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = {
                    picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                }) { Icon(Icons.Default.AddPhotoAlternate, "Chọn ảnh chụp màn hình", tint = Gold) }
                OutlinedTextField(
                    value = input,
                    onValueChange = { input = it },
                    modifier = Modifier.weight(1f),
                    placeholder = { Text("Hỏi về đội hình, đồ, kinh tế…") },
                    maxLines = 5,
                )
                IconButton(
                    enabled = !vm.isBusy && (input.isNotBlank() || vm.pendingImage != null),
                    onClick = { vm.send(input); input = "" },
                ) { Icon(Icons.AutoMirrored.Filled.Send, "Gửi", tint = Gold) }
            }
        }
    }
}

@Composable
private fun WelcomeCard() {
    Card(colors = CardDefaults.cardColors(containerColor = Panel)) {
        Column(Modifier.padding(14.dp)) {
            Text("Chào mừng tới TFT Trợ Lý!", style = MaterialTheme.typography.titleMedium, color = Gold)
            Spacer(Modifier.height(6.dp))
            Text(
                "• Chụp màn hình trận đấu rồi bấm Chia sẻ → TFT Trợ Lý, hoặc bấm biểu tượng ảnh để chọn.\n" +
                    "• AI sẽ đọc vàng, máu, cấp, tướng, đồ và gợi ý nên làm gì ngay.\n" +
                    "• Hỏi meta, ghép đồ, lõi nâng cấp, kinh tế… AI có thể tra Google patch mới nhất.\n" +
                    "• Bấm Overlay: bong bóng TFT nổi trên game, chạm để AI xem màn hình và gợi ý ngay. Giữ lâu bong bóng để tắt.",
                style = MaterialTheme.typography.bodyMedium,
            )
        }
    }
}

@Composable
private fun Bubble(turn: ChatTurn) {
    val align = if (turn.fromUser) Alignment.End else Alignment.Start
    Column(Modifier.fillMaxWidth(), horizontalAlignment = align) {
        Surface(
            color = if (turn.fromUser) UserBubble else Panel,
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier.widthIn(max = if (turn.fromUser) 300.dp else 600.dp),
        ) {
            Column(Modifier.padding(10.dp)) {
                turn.imageBase64?.let { b64 ->
                    val bmp = remember(b64) { ImageUtil.decode(b64) }
                    bmp?.let {
                        Image(
                            it.asImageBitmap(), "Ảnh chụp màn hình",
                            Modifier.fillMaxWidth().heightIn(max = 220.dp).clip(RoundedCornerShape(8.dp)),
                            contentScale = ContentScale.Fit,
                        )
                        if (turn.text.isNotBlank()) Spacer(Modifier.height(6.dp))
                    }
                }
                if (turn.text.isNotBlank()) {
                    SelectionContainer {
                        Text(
                            if (turn.fromUser) androidx.compose.ui.text.AnnotatedString(turn.text)
                            else markdownToAnnotated(turn.text),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(vm: ChatViewModel, onBack: () -> Unit) {
    val current = vm.settings
    var apiKey by remember { mutableStateOf(current.apiKey) }
    var model by remember { mutableStateOf(current.model) }
    var web by remember { mutableStateOf(current.webSearch) }
    var rank by remember { mutableStateOf(current.rank) }
    var showKey by remember { mutableStateOf(false) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Cài đặt", color = Gold) },
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Quay lại") }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Navy),
            )
        },
        containerColor = Navy,
    ) { padding ->
        Column(
            Modifier.padding(padding).padding(16.dp).fillMaxSize().verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            OutlinedTextField(
                value = apiKey,
                onValueChange = { apiKey = it },
                label = { Text("Gemini API key") },
                placeholder = { Text("AIza…") },
                singleLine = true,
                visualTransformation = if (showKey) VisualTransformation.None else PasswordVisualTransformation(),
                trailingIcon = { TextButton(onClick = { showKey = !showKey }) { Text(if (showKey) "Ẩn" else "Hiện") } },
                modifier = Modifier.fillMaxWidth(),
            )
            Text(
                "Lấy key tại aistudio.google.com → Get API key. Có hạn mức miễn phí; vượt mức sẽ tính phí theo tài khoản Google của huynh. Key chỉ lưu trên máy này.",
                style = MaterialTheme.typography.bodySmall,
            )

            Text("Mô hình AI", style = MaterialTheme.typography.titleSmall, color = Gold)
            OutlinedTextField(
                value = model,
                onValueChange = { model = it },
                label = { Text("Mã model") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedButton(onClick = { vm.loadModels(apiKey) }) { Text("Tải danh sách model từ Google") }
            vm.modelsMessage?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            vm.models.forEach { m ->
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    RadioButton(selected = model == m.id, onClick = { model = m.id })
                    Column {
                        Text(m.displayName.ifBlank { m.id })
                        Text(m.id, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Tra cứu meta trên mạng")
                    Text(
                        "Cho phép Gemini dùng Google Search để lấy patch/meta mới nhất (có thể tính phí khi vượt hạn mức).",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                Switch(checked = web, onCheckedChange = { web = it })
            }

            OutlinedTextField(
                value = rank,
                onValueChange = { rank = it },
                label = { Text("Rank của huynh (tuỳ chọn)") },
                placeholder = { Text("VD: Kim Cương II") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )

            Button(
                onClick = {
                    vm.saveSettings(current.copy(apiKey = apiKey, model = model, webSearch = web, rank = rank))
                    onBack()
                },
                modifier = Modifier.fillMaxWidth(),
            ) { Text("Lưu") }

            BridgeSection()

            Box(Modifier.fillMaxWidth().background(Panel, RoundedCornerShape(8.dp)).padding(10.dp)) {
                Text(
                    "Overlay chỉ chụp màn hình khi huynh chạm bong bóng; app không điều khiển hay can thiệp vào game.",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
    }
}
