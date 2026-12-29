package dev.winghand.app.voice.model.adapters

import dev.winghand.app.calls.CallRealtimeProvider
import dev.winghand.app.calls.CallRealtimeSession
import dev.winghand.app.calls.CallVoiceProfile
import dev.winghand.app.calls.OpenAiCallProtocol
import dev.winghand.app.calls.ProfileRealtimeProvider
import dev.winghand.app.calls.RealtimeCapabilities
import dev.winghand.app.calls.RealtimeCredentials
import dev.winghand.app.calls.RealtimeEvent
import dev.winghand.app.calls.VolcRealtimeProtocol
import dev.winghand.app.core.frontdesk.DeskPersona
import dev.winghand.app.voice.model.RealtimeBinding
import dev.winghand.app.voice.model.RealtimeProtocol
import dev.winghand.app.voice.model.ResolvedVoiceModel
import dev.winghand.app.voice.model.VoiceCapability
import dev.winghand.app.voice.model.VoiceModel
import dev.winghand.app.voice.model.VoiceModelError
import dev.winghand.app.voice.vendors.GeminiLiveProtocol
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map

interface RealtimeAdapter {
    val protocol: RealtimeProtocol
    /** 这种协议的连接实现本身,不绑定目录里的哪个模型:档案和凭据由调用方给,出的错也是原始的。 */
    val provider: CallRealtimeProvider
    fun create(model: ResolvedVoiceModel): CallRealtimeProvider
}

class VolcDuplexRealtimeAdapter(
    private val delegate: CallRealtimeProvider = ProfileRealtimeProvider(),
) : RealtimeAdapter {
    override val protocol = RealtimeProtocol.VolcDuplex
    override val provider get() = delegate
    override fun create(model: ResolvedVoiceModel): CallRealtimeProvider =
        ConfiguredRealtimeProvider(model, model.realtimeBinding(protocol), delegate)
}

class OpenAiRealtimeAdapter(
    private val delegate: CallRealtimeProvider = ProfileRealtimeProvider(),
) : RealtimeAdapter {
    override val protocol = RealtimeProtocol.OpenAiRealtime
    override val provider get() = delegate
    override fun create(model: ResolvedVoiceModel): CallRealtimeProvider =
        ConfiguredRealtimeProvider(model, model.realtimeBinding(protocol), delegate)
}

private class CategorizedRealtimeSession(
    private val delegate: CallRealtimeSession,
) : CallRealtimeSession by delegate {
    override val events: Flow<RealtimeEvent> = delegate.events.map { event ->
        if (event is RealtimeEvent.Failed) throw VoiceModelError.from(event.error)
        event
    }.catch { error ->
        if (error is CancellationException) throw error
        throw VoiceModelError.from(error)
    }
}

internal fun RealtimeBinding.defaultEndpoint(): String = when (protocol) {
    RealtimeProtocol.VolcDuplex -> VolcRealtimeProtocol.ENDPOINT
    RealtimeProtocol.OpenAiRealtime -> OpenAiCallProtocol.ENDPOINT
    RealtimeProtocol.GeminiLive -> GeminiLiveProtocol.ENDPOINT
}

internal fun RealtimeBinding.defaultSpeaker(): String = when (protocol) {
    RealtimeProtocol.VolcDuplex -> VolcRealtimeProtocol.DEFAULT_SPEAKER
    RealtimeProtocol.OpenAiRealtime -> OpenAiCallProtocol.VOICE
    RealtimeProtocol.GeminiLive -> GeminiLiveProtocol.DEFAULT_VOICE
}

/** The display/connection profile for a Realtime model; secrets never pass through it. */
internal fun VoiceModel.realtimeProfile(
    credentialsConfigured: Boolean,
    connectionTested: Boolean = false,
): CallVoiceProfile {
    val binding = realtime ?: throw VoiceModelError.Unsupported(VoiceCapability.REALTIME)
    return CallVoiceProfile(
        id = id,
        name = displayName,
        protocol = binding.protocol,
        endpoint = binding.endpoint.ifBlank { binding.defaultEndpoint() },
        model = id,
        speaker = binding.speaker.ifBlank { binding.defaultSpeaker() },
        credentialsConfigured = credentialsConfigured,
        connectionTested = connectionTested,
    )
}

internal class ConfiguredRealtimeProvider(
    private val resolved: ResolvedVoiceModel,
    private val binding: RealtimeBinding,
    private val delegate: CallRealtimeProvider,
) : CallRealtimeProvider {
    private val profile = resolved.model.realtimeProfile(credentialsConfigured = true)
    private val credentials = resolved.account.credentials.let {
        RealtimeCredentials(it.apiKey, it.appId, it.accessKey, resolved.providerHeaders)
    }

    init {
        val keyOnly = binding.protocol == RealtimeProtocol.OpenAiRealtime || binding.protocol == RealtimeProtocol.GeminiLive
        if (!credentials.valid || (keyOnly && resolved.account.credentials.apiKey.isBlank())) {
            throw VoiceModelError.MissingCredentials()
        }
    }

    override fun capabilities(profile: CallVoiceProfile): RealtimeCapabilities = delegate.capabilities(this.profile)

    override fun validate(profile: CallVoiceProfile, systemPrompt: String, enablePhoneDtmf: Boolean) {
        try {
            delegate.validate(this.profile, systemPrompt, enablePhoneDtmf)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            throw VoiceModelError.from(error)
        }
    }

    override suspend fun connect(
        profile: CallVoiceProfile,
        credentials: RealtimeCredentials,
        systemPrompt: String,
        enablePhoneDtmf: Boolean,
        languageTag: String?,
        desk: DeskPersona?,
    ): CallRealtimeSession = try {
        CategorizedRealtimeSession(delegate.connect(this.profile, this.credentials, systemPrompt, enablePhoneDtmf, languageTag, desk))
    } catch (error: CancellationException) {
        throw error
    } catch (error: Throwable) {
        throw VoiceModelError.from(error)
    }
}

internal fun ResolvedVoiceModel.realtimeBinding(protocol: RealtimeProtocol): RealtimeBinding {
    val binding = model.realtime ?: throw VoiceModelError.Unsupported(VoiceCapability.REALTIME)
    if (binding.protocol != protocol) throw VoiceModelError.Unsupported(VoiceCapability.REALTIME, binding.protocol.name)
    return binding
}
