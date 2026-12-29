package dev.winghand.app.voice

import dev.winghand.app.core.remote.VoiceCommands
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * 边说边做:连续听写。开着时一句接一句听,定稿进 [VoiceCommands] 队列,
 * 云端 agent 用 voice_poll 取走执行;说「停/等一下/改成…」立刻打断(见队列)。
 * 识别引擎复用现有 [VoiceSource](系统/语音包/服务商),不新接模型、不烧 Plus 额度。
 */
class VoiceLiveController(private val source: VoiceSource) {
    data class Ui(val on: Boolean = false, val partial: String = "", val last: String = "", val problem: String? = null)

    private val _ui = MutableStateFlow(Ui())
    val ui: StateFlow<Ui> = _ui.asStateFlow()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var job: Job? = null
    private var session: SpeechSession? = null

    fun toggle() = if (_ui.value.on) stop() else start()

    fun start() {
        if (job?.isActive == true) return
        _ui.value = Ui(on = true)
        VoiceCommands.queue.setListening(true)
        job = scope.launch {
            var failures = 0
            while (isActive) {
                val s = source.start()
                session = s
                var gotFinal = false
                try {
                    s.events.collect { e ->
                        when (e) {
                            is SpeechEvent.Partial -> {
                                val text = (e.stable + e.tail).trim()
                                _ui.value = _ui.value.copy(partial = text, problem = null)
                                VoiceCommands.queue.offerPartial(text)
                            }
                            is SpeechEvent.Final -> {
                                gotFinal = true
                                failures = 0
                                if (e.text.isNotBlank()) {
                                    VoiceCommands.queue.offer(e.text)
                                    _ui.value = _ui.value.copy(partial = "", last = e.text.trim())
                                } else {
                                    _ui.value = _ui.value.copy(partial = "")
                                }
                            }
                            is SpeechEvent.Failed -> {
                                failures++
                                _ui.value = _ui.value.copy(problem = problemText(e.why))
                            }
                            else -> Unit
                        }
                    }
                } catch (_: Exception) {
                    failures++
                }
                session = null
                if (!isActive) break
                // 连续听:一句说完自动开下一句;连着失败(没权限/引擎不可用)就停,别空转烧电。
                if (failures >= 3 && !gotFinal) {
                    stop()
                    break
                }
                delay(if (gotFinal) 150 else 600)
            }
        }
    }

    fun stop() {
        job?.cancel()
        job = null
        session?.cancel()
        session = null
        VoiceCommands.queue.setListening(false)
        _ui.value = _ui.value.copy(on = false, partial = "")
    }

    private fun problemText(why: SpeechFailure): String = when (why) {
        SpeechFailure.NoPermission -> "没给录音权限"
        SpeechFailure.Busy -> "识别忙,稍等"
        SpeechFailure.Network -> "识别网络不通"
        SpeechFailure.MicUnavailable, SpeechFailure.AudioError -> "麦克风用不了"
        is SpeechFailure.ServiceNoPermission -> "识别服务没录音权限"
        is SpeechFailure.Unavailable -> "语音识别未设置,去设置里开"
        is SpeechFailure.Provider -> "识别服务出错"
    }
}
