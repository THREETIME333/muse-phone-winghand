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
 * 原始操控默认关闭。文件缺失、格式错误或字段无效时均按关闭处理。
 *
 * 外部直接修改文件后，调用方必须调用 [reload]；关闭后的会话释放由会话持有者负责。
 */
class WinghandSettings(private val dir: File) {
    private val file = File(dir, "winghand.json")
    private val mutableRawControl = MutableStateFlow(readRawControl())

    val rawControl: StateFlow<Boolean> = mutableRawControl.asStateFlow()

    @Synchronized
    fun setRawControl(on: Boolean) {
        dir.mkdirs()
        AtomicFiles.write(file, buildJsonObject {
            put("rawControl", on)
        }.toString(), durable = false)
        mutableRawControl.value = on
    }

    @Synchronized
    fun reload() {
        mutableRawControl.value = readRawControl()
    }

    private fun readRawControl(): Boolean {
        val objectValue = runCatching {
            Json.parseToJsonElement(file.readText()) as? JsonObject
        }.getOrNull()
        return (objectValue?.get("rawControl") as? JsonPrimitive)?.booleanOrNull ?: false
    }
}
