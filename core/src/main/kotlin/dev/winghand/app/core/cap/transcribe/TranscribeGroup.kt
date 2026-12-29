package dev.winghand.app.core.cap.transcribe

import dev.winghand.app.core.tool.AgentTool

internal object TranscribeGroup {
    val tools: List<AgentTool> = listOf(AudioTranscribe)
}
