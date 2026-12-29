package dev.winghand.app.mcp

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.hardware.display.DisplayManager
import dev.winghand.app.cap.phone.PhoneServices
import dev.winghand.app.cap.phone.a11y.AndroidScreen
import dev.winghand.app.cap.phone.a11y.ScreenAccessibility
import dev.winghand.app.cap.phone.display.AgentDisplay
import dev.winghand.app.cap.phone.display.LazyAgentDisplay
import dev.winghand.app.core.cap.phone.GesturePacing
import dev.winghand.app.core.remote.ScreenRawSession
import dev.winghand.app.core.remote.Screenshot
import dev.winghand.app.core.remote.ScreenTools
import dev.winghand.app.core.screen.uistate.ScreenPort
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayOutputStream
import java.io.File

class WinghandScreenSession(context: Context) : ScreenRawSession {
    private val context = context.applicationContext
    val tools = ScreenTools(this)

    private var screen: AndroidScreen? = null
    private var lazyDisplay: LazyAgentDisplay? = null
    private var acquired = false

    override suspend fun port(): ScreenPort {
        screen?.let { return it }

        val services = PhoneServices.of(context)
        val binding = if (!acquired) {
            services.sharedShell.acquire().also { acquired = true }
        } else {
            // acquire() must not be called twice for a single session.
            shellBinding ?: throw IllegalStateException("phone_unavailable")
        }
        shellBinding = binding

        val shell = withTimeoutOrNull(15_000) {
            binding.shell.filterNotNull().first()
        } ?: throw IllegalStateException("phone_unavailable")
        val a11y = ScreenAccessibility.instance.value
            ?: throw IllegalStateException("a11y_unavailable")
        val metrics = context.resources.displayMetrics
        val display = LazyAgentDisplay(
            metrics.widthPixels,
            metrics.heightPixels,
            sizeOf = { it.width to it.height },
        ) {
            AgentDisplay(
                shell,
                metrics.widthPixels,
                metrics.heightPixels,
                metrics.densityDpi,
                context.getSystemService(DisplayManager::class.java),
            )
        }
        lazyDisplay = display
        return AndroidScreen(
            a11y,
            shell,
            display,
            pacing = GesturePacing.Instant,
        ).also { screen = it }
    }

    // The binding is retained across failed initialization attempts until release.
    private var shellBinding: dev.winghand.app.cap.phone.shell.ShellBinding? = null

    override suspend fun release() {
        try {
            lazyDisplay?.current?.release()
        } finally {
            screen = null
            lazyDisplay = null
            shellBinding = null
            if (acquired) {
                acquired = false
                PhoneServices.of(context).sharedShell.release()
            }
        }
    }

    override suspend fun screenshotJpeg(): Screenshot? {
        val png = port().screenshotPng() ?: return null
        var bitmap = BitmapFactory.decodeByteArray(png, 0, png.size) ?: return null
        try {
            val shortSide = minOf(bitmap.width, bitmap.height)
            if (shortSide > 720) {
                val scale = 720.0 / shortSide
                val resized = Bitmap.createScaledBitmap(
                    bitmap,
                    (bitmap.width * scale).toInt().coerceAtLeast(1),
                    (bitmap.height * scale).toInt().coerceAtLeast(1),
                    true,
                )
                if (resized !== bitmap) bitmap.recycle()
                bitmap = resized
            }

            fun encode(quality: Int): ByteArray = ByteArrayOutputStream().use { out ->
                if (!bitmap.compress(Bitmap.CompressFormat.JPEG, quality, out)) {
                    return ByteArray(0)
                }
                out.toByteArray()
            }

            var bytes = encode(70)
            if (bytes.isEmpty()) return null
            if (bytes.size > 256 * 1024) bytes = encode(50)
            if (bytes.isEmpty()) return null
            if (bytes.size > 256 * 1024) {
                val resized = Bitmap.createScaledBitmap(
                    bitmap,
                    (bitmap.width / 2).coerceAtLeast(1),
                    (bitmap.height / 2).coerceAtLeast(1),
                    true,
                )
                if (resized !== bitmap) bitmap.recycle()
                bitmap = resized
                bytes = encode(50)
            }
            if (bytes.isEmpty()) return null
            // 48px-wide grayscale thumb for change-gated frame diffing (screen_watch).
            val thumbWidth = 48
            val thumbHeight = (bitmap.height * thumbWidth / bitmap.width).coerceAtLeast(1)
            val thumbBitmap = Bitmap.createScaledBitmap(bitmap, thumbWidth, thumbHeight, true)
            val pixels = IntArray(thumbWidth * thumbHeight)
            thumbBitmap.getPixels(pixels, 0, thumbWidth, 0, 0, thumbWidth, thumbHeight)
            if (thumbBitmap !== bitmap) thumbBitmap.recycle()
            val thumb = ByteArray(pixels.size) { i ->
                val c = pixels[i]
                val gray = (0.299 * ((c shr 16) and 0xFF) +
                    0.587 * ((c shr 8) and 0xFF) +
                    0.114 * (c and 0xFF)).toInt().coerceIn(0, 255)
                gray.toByte()
            }
            return Screenshot(bytes, bitmap.width, bitmap.height, thumb, thumbWidth, thumbHeight)
        } finally {
            bitmap.recycle()
        }
    }

    override fun log(tool: String, pkg: String?, code: String) {
        val file = File(context.filesDir, "winghand-ops.log")
        val line = "${System.currentTimeMillis()} $tool ${pkg ?: "-"} $code\n"
        file.appendText(line)
        if (file.length() > 1024 * 1024) {
            val retained = java.io.RandomAccessFile(file, "r").use { input ->
                val start = (input.length() - 256L * 1024).coerceAtLeast(0)
                input.seek(start)
                ByteArray((input.length() - start).toInt()).also { input.readFully(it) }
            }
            // Drop a potentially partial first line.
            val firstNewline = retained.indexOf('\n'.code.toByte())
            val complete = if (firstNewline >= 0) {
                retained.copyOfRange(firstNewline + 1, retained.size)
            } else {
                ByteArray(0)
            }
            file.writeBytes(complete)
        }
    }
}
