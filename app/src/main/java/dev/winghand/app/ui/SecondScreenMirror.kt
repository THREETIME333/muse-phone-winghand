package dev.winghand.app.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.winghand.app.R
import dev.winghand.app.WinghandApp
import dev.winghand.app.settings.WinghandSettings
import java.io.File

/**
 * 第二屏镜像窗口:原始操控(MCP)在后台操作第二屏时,右下角浮一个小窗实时显示画面。
 * 显示与否由设置「手机操作 › 第二屏窗口」控制;关掉只藏窗口,后台操作照常。
 */
@Composable
fun SecondScreenMirrorWindow() {
    val context = LocalContext.current
    val app = context.applicationContext as? WinghandApp ?: return
    val settings = remember(app) { WinghandSettings.shared(File(app.filesDir, "settings")) }
    val windowOn by settings.secondScreenWindow.collectAsState()
    if (!windowOn) return
    val active by app.mcp.secondScreenActive.collectAsState()
    if (!active) return
    val frame: Bitmap? by app.mcp.secondScreenMirror.collectAsState()
    Box(Modifier.fillMaxSize()) {
        Column(
            Modifier
                .align(Alignment.BottomEnd)
                .padding(end = 12.dp, bottom = 96.dp)
                .width(144.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(Color.Black.copy(alpha = 0.82f))
                .padding(6.dp),
        ) {
            val bmp = frame
            if (bmp != null && !bmp.isRecycled) {
                Image(
                    bitmap = bmp.asImageBitmap(),
                    contentDescription = stringResource(R.string.settings_second_screen_window),
                    modifier = Modifier
                        .width(132.dp)
                        .clip(RoundedCornerShape(12.dp)),
                    contentScale = ContentScale.FillWidth,
                )
            }
            Text(
                stringResource(R.string.settings_second_screen_window),
                color = Color.White,
                fontSize = 11.sp,
                modifier = Modifier.padding(top = 4.dp, start = 2.dp),
            )
        }
    }
}
