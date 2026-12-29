package dev.winghand.app.core.tool

import dev.winghand.app.core.assembly.toolDispatcher
import dev.winghand.app.core.calls.PhoneCallPort
import dev.winghand.app.core.calls.PhoneCallTask
import dev.winghand.app.core.cap.audio.AudioPort
import dev.winghand.app.core.cap.image.ImagePort
import dev.winghand.app.core.cap.image.SavedImage
import dev.winghand.app.core.cap.image.StoredImage
import dev.winghand.app.core.cap.sandbox.FakeSandbox
import dev.winghand.app.core.cap.transcribe.TranscribePort
import dev.winghand.app.core.cap.transcribe.Transcript
import dev.winghand.app.core.cap.web.FakeWebPort
import dev.winghand.app.core.model.GeneratedImage
import dev.winghand.app.core.model.ImageCapabilities
import dev.winghand.app.core.model.ImageReference
import dev.winghand.app.core.model.ImageRequest
import dev.winghand.app.core.model.ImageResponse
import dev.winghand.app.core.model.SavedAudio
import dev.winghand.app.core.model.StoredAudio
import dev.winghand.app.core.model.TtsCapabilities
import dev.winghand.app.core.model.TtsRequest
import dev.winghand.app.core.model.TtsResponse
import kotlinx.serialization.json.JsonObject

/** 每个能力都给了端口的工具分发器(端口不真做事,读类调用碰到会报错):要看全部工具、全部组的测试用。 */
internal fun allCapabilitiesDispatcher() = toolDispatcher(FakeScreen(), web = FakeWebPort(), sandbox = FakeSandbox(), workspace = { "w" }, audio = NoAudioPort, audioSaveEnabled = true, audioSpeakTool = true, transcribe = NoTranscribePort,
            image = NoImagePort, imageSaveEnabled = true, video = NoVideoPort, videoGeneration = NoVideoGeneration, root = object : dev.winghand.app.core.cap.root.RootPort {
            override suspend fun run(command: String, timeoutMs: Long) = dev.winghand.app.core.cap.root.RootRun.Unavailable
        }, deviceFiles = object : dev.winghand.app.core.cap.devicefiles.DeviceFilesPort {
            override suspend fun search(query: dev.winghand.app.core.workspace.DeviceFileSearchQuery): dev.winghand.app.core.workspace.DeviceFileSearchResult = error("read call reached device files")
            override suspend fun list(path: String?, cursor: String?, limit: Int): dev.winghand.app.core.workspace.DeviceFilePage = error("read call reached device files")
            override suspend fun importFile(path: String, workspace: String): dev.winghand.app.core.workspace.DeviceFileImport = error("read call reached device files")
        }, phoneCalls = object : PhoneCallPort {
            override suspend fun state() = JsonObject(emptyMap())
            override suspend fun dial(number: String, simId: String?, task: PhoneCallTask?, ownerConversationId: String?) = JsonObject(emptyMap())
            override suspend fun answer(callId: String) = JsonObject(emptyMap())
            override suspend fun hangup(callId: String) = JsonObject(emptyMap())
            override suspend fun takeover() = JsonObject(emptyMap())
        }, phoneData = object : dev.winghand.app.core.cap.phonedata.PhoneDataPort {
            override suspend fun read(kind: String, args: JsonObject): JsonObject = error("read call reached phone data")
            override suspend fun write(kind: String, args: JsonObject): JsonObject = error("read call reached phone data")
            override suspend fun sendSms(to: String, text: String, sim: String?): JsonObject = error("read call reached phone data")
        }, mediaImporter = dev.winghand.app.core.cap.phonedata.MediaImporter { _, _ -> error("read call reached media import") }, channelOwner = object : dev.winghand.app.core.cap.channel.ChannelOwnerPort {
            override fun channels() = emptyList<String>()
            override suspend fun send(text: String, channel: String?) = dev.winghand.app.core.cap.channel.ChannelOwnerResult(dev.winghand.app.core.cap.channel.ChannelOwnerResult.Status.Unavailable)
        }, miniapps = NoMiniApps, skydive = object : dev.winghand.app.core.cap.phone.skydive.SkydivePort {
            override val http = okhttp3.OkHttpClient()
            override suspend fun credentials(fresh: Boolean): dev.winghand.app.core.cap.phone.skydive.SkydiveCredentials = error("read call reached skydive")
            override suspend fun open(): dev.winghand.app.core.cap.phone.skydive.SkydiveLink = error("read call reached skydive")
        })

private object NoVideoPort : dev.winghand.app.core.cap.video.VideoPort {
        override suspend fun info(path: String) = dev.winghand.app.core.cap.video.VideoInfo(path, null, 0, 0, "video/mp4", 0, false)
        override suspend fun frames(path: String, count: Int) = emptyList<dev.winghand.app.core.cap.video.VideoFrame>()
        override suspend fun saveToMovies(path: String, name: String?) = dev.winghand.app.core.cap.video.SavedVideo("Movies/Winghand/x.mp4", "content://x", 0)
    }

private object NoVideoGeneration : dev.winghand.app.core.cap.video.VideoGenerationPort {
        override val modelName = "test-video"
        override val capabilities = dev.winghand.app.core.model.VideoCapabilities()
        override suspend fun generate(
            request: dev.winghand.app.core.cap.video.VideoGenerationRequest,
            onStage: suspend (dev.winghand.app.core.model.VideoJobStage) -> Unit,
        ) =
            dev.winghand.app.core.cap.video.VideoTake("/workspace/out/video/x.mp4", null, 0, 0, null)
    }

private object NoTranscribePort : TranscribePort {
        override suspend fun transcribe(path: String, language: String?) = Transcript("")
    }

private object NoAudioPort : AudioPort {
        override val modelName = "test-voice"
        override val capabilities = TtsCapabilities(maxChars = 100, formats = setOf("wav"))
        override suspend fun synthesize(request: TtsRequest) = TtsResponse(ByteArray(0), "audio/wav")
        override suspend fun store(response: TtsResponse, nameHint: String?, text: String) = StoredAudio("/workspace/out/audio/x.wav", 0, "audio/wav")
        override suspend fun saveToMusic(path: String, name: String?) = SavedAudio("Music/Winghand/x.wav", "content://x", 0)
        override suspend fun speak(request: TtsRequest) {}
    }

private object NoMiniApps : dev.winghand.app.core.miniapp.MiniAppPort {
        override fun list(): List<dev.winghand.app.core.miniapp.IndexApp> = error("read call reached mini apps")
        override fun card(id: String): String? = error("read call reached mini apps")
        override fun file(id: String, path: String): String? = error("read call reached mini apps")
        override fun query(id: String, action: String?, sql: String?, params: JsonObject, forModel: Boolean): dev.winghand.app.core.miniapp.ActionResult =
            error("read call reached mini apps")
        override suspend fun run(id: String, action: String, params: JsonObject, source: String, allowAsk: Boolean, page: dev.winghand.app.core.miniapp.PageCaller?): dev.winghand.app.core.miniapp.ActionResult =
            error("read call reached mini apps")
        override fun undo(id: String, batch: Long, source: String): dev.winghand.app.core.miniapp.ActionResult = error("read call reached mini apps")
        override fun batchOf(id: String, table: String, row: Long): Long? = error("read call reached mini apps")
        override suspend fun save(req: dev.winghand.app.core.miniapp.SaveRequest): dev.winghand.app.core.miniapp.SaveOutcome = error("read call reached mini apps")
        override fun boundTo(conversationId: String): String? = null
        override fun signals(id: String, signals: Set<String>) {}
    }

private object NoImagePort : ImagePort {
        override val modelName = "test-image"
        override val capabilities = ImageCapabilities(supportsEdit = true, maxReferences = 1, maxCount = 1)
        override suspend fun generate(request: ImageRequest) = ImageResponse(emptyList())
        override suspend fun readReference(path: String) = ImageReference(ByteArray(0), "image/png")
        override suspend fun store(image: GeneratedImage, nameHint: String?, prompt: String) = StoredImage("/workspace/out/images/x.png", 0, 0, 0)
        override suspend fun saveToGallery(path: String, name: String?) = SavedImage("Pictures/Winghand/x.png", "content://x", 0)
    }
