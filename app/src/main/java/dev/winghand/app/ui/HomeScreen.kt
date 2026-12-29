package dev.winghand.app.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.winghand.app.WinghandApp
import dev.winghand.app.chat.ui.ChatViewModel
import dev.winghand.app.core.frontdesk.DeskTaskPhase
import dev.winghand.app.core.remote.RelayState
import dev.winghand.app.settings.WinghandSettings
import java.io.File
import kotlinx.coroutines.flow.StateFlow

/**
 * 主界面:第二屏窗口(带显示开关)+任务状态+连接状态+设置入口,一屏看完。
 * 聊天框移走,点「聊天」进原对话页;操作能力全保留,只是换了门面。
 */
@Composable
fun HomeScreen(
    vm: ChatViewModel,
    frames: StateFlow<Bitmap?>,
    openSettings: () -> Unit,
    onOpenChat: () -> Unit,
    onSkydive: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val app = context.applicationContext as? WinghandApp
    val settings = remember(app) { app?.let { WinghandSettings.shared(File(it.filesDir, "settings")) } }
    val windowOn by (settings?.secondScreenWindow ?: kotlinx.coroutines.flow.MutableStateFlow(true)).collectAsState()
    val mirrorFrame: Bitmap? by (app?.mcp?.secondScreenMirror ?: kotlinx.coroutines.flow.MutableStateFlow(null)).collectAsState()
    val taskFrame by frames.collectAsState()
    val frame = mirrorFrame ?: taskFrame
    val relay by (app?.mcp?.relayState ?: kotlinx.coroutines.flow.MutableStateFlow(RelayState.Off)).collectAsState()
    val ui by vm.ui.collectAsState()
    val others by vm.otherRunning.collectAsState()
    val running = ui.deskTasks.count { it.state == DeskTaskPhase.Running || it.state == DeskTaskPhase.NeedsYou }
    val cs = MaterialTheme.colorScheme

    Column(
        Modifier.fillMaxSize().statusBarsPadding().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("Winghand", fontSize = 24.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            OutlinedButton(onClick = openSettings) { Text("设置") }
        }
        // 连接状态
        Card(Modifier.fillMaxWidth()) {
            Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier.size(10.dp).clip(CircleShape).background(
                        when (relay) {
                            RelayState.Online -> Color(0xFF2E9E5B)
                            RelayState.Connecting -> Color(0xFFE0A100)
                            else -> cs.error
                        }
                    )
                )
                Spacer(Modifier.size(10.dp))
                Column(Modifier.weight(1f)) {
                    Text("远程连接", fontWeight = FontWeight.SemiBold)
                    Text(
                        when (relay) {
                            RelayState.Online -> "已就绪,小缘能操作手机"
                            RelayState.Connecting -> "连接中…"
                            RelayState.Off -> "未开启"
                            RelayState.Unauthorized -> "配对失效,去设置重新配对"
                            RelayState.Incompatible -> "版本不兼容,请更新"
                            RelayState.Offline -> "离线,自动重连中"
                        },
                        fontSize = 13.sp, color = cs.onSurfaceVariant,
                    )
                }
            }
        }
        // 第二屏窗口 + 显示开关
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(14.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("第二屏窗口", fontWeight = FontWeight.SemiBold)
                        Text("关掉只藏窗口,后台操作照常", fontSize = 13.sp, color = cs.onSurfaceVariant)
                    }
                    Switch(checked = windowOn, onCheckedChange = { settings?.setSecondScreenWindow(it) })
                }
                if (windowOn) {
                    Spacer(Modifier.height(10.dp))
                    Box(
                        Modifier.fillMaxWidth().aspectRatio(9f / 16f).clip(RoundedCornerShape(14.dp))
                            .background(Color.Black),
                        contentAlignment = Alignment.Center,
                    ) {
                        val bmp = frame
                        if (bmp != null && !bmp.isRecycled) {
                            Image(bmp.asImageBitmap(), contentDescription = "第二屏", Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
                        } else {
                            Text("第二屏空闲\n有任务操作时画面会出现在这里", color = Color.White.copy(alpha = 0.7f), fontSize = 14.sp)
                        }
                    }
                }
            }
        }
        VoiceLiveCard()
        // 任务状态
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("任务状态", fontWeight = FontWeight.SemiBold)
                if (ui.deskTasks.isEmpty() && others.isEmpty()) {
                    Text("暂无任务", fontSize = 13.sp, color = cs.onSurfaceVariant)
                } else {
                    if (running > 0) Text("进行中 $running 件", fontSize = 13.sp)
                    ui.deskTasks.take(5).forEach { t ->
                        Row {
                            Text(
                                when (t.state) {
                                    DeskTaskPhase.Running -> "● 进行中"
                                    DeskTaskPhase.NeedsYou -> "● 等你处理"
                                    DeskTaskPhase.Queued -> "○ 排队"
                                    DeskTaskPhase.Done -> "✓ 完成"
                                    DeskTaskPhase.Failed -> "✕ 失败"
                                    DeskTaskPhase.Cancelled -> "— 已取消"
                                },
                                fontSize = 13.sp, modifier = Modifier.weight(1f),
                            )
                            Text(t.title, fontSize = 13.sp, color = cs.onSurfaceVariant, maxLines = 1)
                        }
                    }
                }
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Button(onClick = onOpenChat, modifier = Modifier.weight(1f)) { Text("聊天") }
            if (onSkydive != null) OutlinedButton(onClick = onSkydive, modifier = Modifier.weight(1f)) { Text("Skydive 实时操控") }
        }
    }
}
