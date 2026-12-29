package dev.winghand.app.voice.model.adapters

import android.content.Context
import dev.winghand.app.core.model.TtsCapabilities
import dev.winghand.app.core.model.TtsModel
import dev.winghand.app.i18n.AppLanguage
import dev.winghand.app.voice.AndroidSystemTtsEngine
import dev.winghand.app.voice.SystemTtsEngine
import dev.winghand.app.voice.SystemTtsModel
import dev.winghand.app.voice.model.ResolvedVoiceModel
import dev.winghand.app.voice.model.TtsProtocol
import dev.winghand.app.voice.model.VoiceCapability
import dev.winghand.app.voice.model.VoiceModelError
import java.io.File

/**
 * 内置 Android 系统 TTS:一次合成一个完整 WAV,非流式,能力声明不交给云端或第二套播放路径。
 * 用哪个引擎看绑定里的 [dev.winghand.app.voice.model.TtsBinding.engine](空 = 手机默认引擎)。
 */
class AndroidSystemTtsAdapter(
    private val engineFactory: (context: Context, enginePackage: String?) -> SystemTtsEngine =
        { context, enginePackage -> AndroidSystemTtsEngine(context, enginePackage) },
) : TtsAdapter {
    override val protocol = TtsProtocol.AndroidSystem

    override fun create(context: Context, model: ResolvedVoiceModel, capabilities: TtsCapabilities): TtsModel {
        val binding = model.model.tts ?: throw VoiceModelError.Unsupported(VoiceCapability.TTS)
        if (binding.protocol != protocol) throw VoiceModelError.Unsupported(VoiceCapability.TTS, binding.protocol.name)
        val app = context.applicationContext
        val engine = binding.engine.trim().ifEmpty { null }
        return SystemTtsModel(
            context = app,
            engineFactory = { engineFactory(it, engine) },
            resolvedLanguage = { AppLanguage.resolved(app) },
            outputDir = { File(app.cacheDir, "voice") },
            maxChars = capabilities.maxChars,
        )
    }
}
