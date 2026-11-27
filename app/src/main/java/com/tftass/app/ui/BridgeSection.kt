package com.tftass.app.ui

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tftass.app.bridge.BridgeLog
import com.tftass.app.bridge.BridgeManager

/** Settings card for the Claude Code bridge and the on-device board model. */
@Composable
fun BridgeSection() {
    val ctx = LocalContext.current
    val clipboard = LocalClipboardManager.current
    var autoScan by remember { mutableStateOf(BridgeManager.autoScan) }
    var confirm by remember { mutableStateOf<String?>(null) }

    Card(colors = CardDefaults.cardColors(containerColor = Panel)) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Cầu nối Claude Code", style = MaterialTheme.typography.titleSmall, color = Gold)
            Text(
                "Model nhỏ chạy trên máy nhận diện tướng trên sàn đấu (4×7) và sàn chờ (9 ô), " +
                    "rồi gửi về Claude Code qua đường hầm localhost.run. Địa chỉ cố định + mật khẩu ký HMAC, " +
                    "giống Claude-Code-Bridge-ADB.",
                style = MaterialTheme.typography.bodySmall,
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Bật cầu nối", Modifier.weight(1f))
                Switch(checked = BridgeManager.running, onCheckedChange = { if (it) BridgeManager.start() else BridgeManager.stop() })
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Tự nhận diện mỗi 3 giây")
                    Text("Khi overlay đang bật", style = MaterialTheme.typography.bodySmall)
                }
                Switch(checked = autoScan, onCheckedChange = { autoScan = it; BridgeManager.autoScan = it })
            }
            Status("Đường hầm", BridgeManager.tunnelState)
            BridgeManager.tunnelUrl?.let { Status("Địa chỉ hầm", it) }
            Status("Địa chỉ cố định", BridgeManager.pointerState)
            Status("Model", BridgeManager.modelInfo)
            Status("Bàn cờ", BridgeManager.layoutInfo)
            BridgeManager.lastSummary?.let { Status("Lần nhận diện gần nhất", it) }

            Button(
                onClick = {
                    clipboard.setText(AnnotatedString(BridgeManager.setupBlock()))
                    Toast.makeText(ctx, "Đã sao chép. Dán vào Claude Code (có chứa mật khẩu, đừng dán chỗ công khai).", Toast.LENGTH_LONG).show()
                },
                modifier = Modifier.fillMaxWidth(),
            ) { Text("Sao chép cho Claude Code") }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { confirm = "password" }, Modifier.weight(1f)) { Text("Đổi mật khẩu") }
                OutlinedButton(onClick = { confirm = "id" }, Modifier.weight(1f)) { Text("Đổi địa chỉ") }
            }
            OutlinedButton(onClick = { BridgeManager.reloadModel() }, Modifier.fillMaxWidth()) { Text("Nạp lại model") }

            Text("Nhật ký", style = MaterialTheme.typography.labelMedium, color = Gold)
            Box(
                Modifier.fillMaxWidth().heightIn(min = 60.dp, max = 180.dp)
                    .background(Navy, RoundedCornerShape(6.dp)).padding(6.dp)
            ) {
                Text(
                    BridgeLog.lines.takeLast(12).joinToString("\n").ifEmpty { "(trống)" },
                    fontFamily = FontFamily.Monospace, fontSize = 11.sp,
                )
            }
        }
    }

    confirm?.let { what ->
        AlertDialog(
            onDismissRequest = { confirm = null },
            title = { Text(if (what == "id") "Đổi địa chỉ cố định?" else "Đổi mật khẩu?") },
            text = { Text("Claude Code đang dùng thông tin cũ sẽ không kết nối được nữa; huynh phải sao chép lại.") },
            confirmButton = {
                TextButton(onClick = {
                    if (what == "id") BridgeManager.newBridgeId() else BridgeManager.newPassword()
                    confirm = null
                }) { Text("Đổi") }
            },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text("Huỷ") } },
        )
    }
}

@Composable
private fun Status(label: String, value: String) {
    Column {
        Text(label, style = MaterialTheme.typography.labelSmall, color = Gold)
        Text(value, style = MaterialTheme.typography.bodySmall)
    }
}
