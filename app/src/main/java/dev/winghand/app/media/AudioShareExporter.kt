package dev.winghand.app.media

import android.content.Context
import dev.winghand.app.cap.audio.audioExtension
import dev.winghand.app.core.workspace.FileNames
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream

/**
 * 分享前把工作区里的音频复制到「下载/Winghand/share」:MediaStore 的 content URI 可以被对方 App 读取,
 * 不需要 FileProvider 或存储权限。复制出来的是独立的一份,任务结束、工作区被清理后对方仍能读。
 */
class AudioShareExporter(private val context: Context) {
    suspend fun save(bytes: ByteArray, mime: String, name: String): ShareableFile = withContext(Dispatchers.IO) {
        val display = FileNames.withExtension(name, audioExtension(mime))
        ShareableFile(MediaStoreWriter.shareCopies(context).copy(ByteArrayInputStream(bytes), display, mime).uri, mime)
    }
}
