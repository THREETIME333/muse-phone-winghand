package dev.winghand.app.core.mcp

import dev.winghand.app.core.run.RunEventBus
import dev.winghand.app.core.run.RunId
import dev.winghand.app.core.run.RunSpec

/** 传输层桩实现这个接口，外部连接只能拿到 ID 和事件流。 */
fun interface McpTaskHost {
    fun submit(spec: RunSpec): McpTaskLink
}

class McpTaskLink(val id: RunId, val events: RunEventBus, val cancel: () -> Unit = {})
