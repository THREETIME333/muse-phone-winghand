package dev.winghand.app.ui

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.winghand.app.WinghandApp
import dev.winghand.app.voice.VoiceLiveController

/** 边说边做:开着连续听,说话指挥小缘操作;说「停/等一下/改成…」立刻打断改口。 */
@Composable
fun VoiceLiveCard() {
    val context = LocalContext.current
    val app = context.applicationContext as? WinghandApp ?: return
    val controller = remember(app) { VoiceLiveController(app.voice) }
    val ui by controller.ui.collectAsState()
    val cs = MaterialTheme.colorScheme
    val micPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) controller.start()
    }

    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("边说边做", fontWeight = FontWeight.SemiBold)
                    Text(
                        if (ui.on) "在听,说话指挥;说「停」立刻打断" else "开着说话指挥小缘操作手机",
                        fontSize = 13.sp, color = cs.onSurfaceVariant,
                    )
                }
                Switch(checked = ui.on, onCheckedChange = { on ->
                    if (!on) controller.stop()
                    else if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                        controller.start()
                    } else {
                        micPermission.launch(Manifest.permission.RECORD_AUDIO)
                    }
                })
            }
            val line = when {
                ui.problem != null -> ui.problem
                ui.partial.isNotEmpty() -> "🎙 ${ui.partial}"
                ui.last.isNotEmpty() -> "已听到:${ui.last}"
                else -> null
            }
            if (line != null) Text(line, fontSize = 13.sp, color = cs.onSurfaceVariant, modifier = Modifier.padding(top = 6.dp))
        }
    }
}
