package dev.winghand.app.settings

import dev.winghand.app.core.workspace.AtomicFiles
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.File

/**
 * 原始操控默认关闭；第二屏镜像窗口默认显示。文件缺失、格式错误或字段无效时各按默认值处理。
 *
 * 外部直接修改文件后，调用方必须调用 [reload]；关闭后的会话释放由会话持有者负责。
 * 第二屏窗口开关只管镜像小窗显隐，关掉不影响后台操作（虚拟屏与任务照常跑）。
 */
class WinghandSettings(private val dir: File) {
    private val file = File(dir, "winghand.json")
    private val mutableRawControl = MutableStateFlow(readBoolean("rawControl", false))
    private val mutableSecondScreenWindow = MutableStateFlow(readBoolean("secondScreenWindow", true))

    val rawControl: StateFlow<Boolean> = mutableRawControl.asStateFlow()

    /** 第二屏镜像窗口是否显示（默认显示）。只管显隐，不影响后台操作。 */
    val secondScreenWindow: StateFlow<Boolean> = mutableSecondScreenWindow.asStateFlow()

    @Synchronized
    fun setRawControl(on: Boolean) {
        mutableRawControl.value = on
        persist()
    }

    @Synchronized
    fun setSecondScreenWindow(on: Boolean) {
        mutableSecondScreenWindow.value = on
        persist()
    }

    @Synchronized
    fun reload() {
        mutableRawControl.value = readBoolean("rawControl", false)
        mutableSecondScreenWindow.value = readBoolean("secondScreenWindow", true)
    }

    private fun persist() {
        dir.mkdirs()
        AtomicFiles.write(file, buildJsonObject {
            put("rawControl", mutableRawControl.value)
            put("secondScreenWindow", mutableSecondScreenWindow.value)
        }.toString(), durable = false)
    }

    private fun readBoolean(key: String, default: Boolean): Boolean {
        val objectValue = runCatching {
            Json.parseToJsonElement(file.readText()) as? JsonObject
        }.getOrNull()
        return (objectValue?.get(key) as? JsonPrimitive)?.booleanOrNull ?: default
    }

    companion object {
        @Volatile private var sharedInstance: WinghandSettings? = null

        /** 全 App 共用一份，设置页拨开关后聊天页/镜像窗立刻跟着变。 */
        fun shared(dir: File): WinghandSettings =
            sharedInstance ?: synchronized(this) {
                sharedInstance ?: WinghandSettings(dir).also { sharedInstance = it }
            }
    }
}
