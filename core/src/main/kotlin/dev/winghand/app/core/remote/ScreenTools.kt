package dev.winghand.app.core.remote

import dev.winghand.app.core.screen.uistate.ActionResult
import dev.winghand.app.core.screen.uistate.ScreenPort
import dev.winghand.app.core.screen.uistate.ScreenSnapshot
import dev.winghand.app.core.screen.uistate.UiElement
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.*
import java.util.Base64

interface ScreenRawSession {
    suspend fun port(): ScreenPort
    suspend fun release()
    suspend fun screenshotJpeg(): Screenshot?
    fun log(tool: String, pkg: String?, code: String)
}

/** Downscaled JPEG plus its pixel size, so visual coordinates can be mapped back to screen pixels. */
data class Screenshot(
    val jpeg: ByteArray,
    val width: Int,
    val height: Int,
    /** Grayscale thumbnail (row-major, 1 byte/pixel) for change-gated frame diffing. */
    val thumb: ByteArray? = null,
    val thumbWidth: Int = 0,
    val thumbHeight: Int = 0,
)

class ScreenTools(private val session: ScreenRawSession) {
    companion object {
        const val ENSURE = "screen_ensure"
        const val LAUNCH = "screen_launch"
        const val OBSERVE = "screen_observe"
        const val TAP = "screen_tap"
        const val SWIPE = "screen_swipe"
        const val TYPE = "screen_type"
        const val KEY = "screen_key"
        const val BATCH = "screen_batch"
        const val RELEASE = "screen_release"
        const val WATCH = "screen_watch"

        val OTP_WORDS = listOf("验证码", "校验码", "OTP", "verification code")
        val PAYMENT_WORDS = listOf("确认支付", "立即支付", "付款", "转账", "确认付款", "支付")
        val BIOMETRIC_WORDS = listOf("指纹", "面容", "Face ID", "生物识别", "验证身份")
        val AMOUNT_REGEX = Regex("""(?:[¥￥$]\s?\d|\d+(?:\.\d{2})?\s?元)""")
        val PACKAGE_REGEX = Regex("""^[A-Za-z]\w*(\.[A-Za-z]\w*)+$""")
    }

    private val mutex = Mutex()
    private var previous: Map<String, String>? = null
    private var steps = 0L
    private var observeBytes = 0L
    private var screenshots = 0L
    private var currentPackage: String? = null
    private val watchMutex = Mutex()
    private var watchThumb: ByteArray? = null
    private var watchThumbWidth = 0
    private var watchThumbHeight = 0
    private var watchSeq = 0L

    private fun schema(
        properties: JsonObject = buildJsonObject {},
        required: List<String> = emptyList(),
    ): JsonObject = buildJsonObject {
        put("type", "object")
        put("properties", properties)
        if (required.isNotEmpty()) putJsonArray("required") {
            required.forEach { add(JsonPrimitive(it)) }
        }
        put("additionalProperties", false)
    }

    private fun property(type: String, description: String = "") = buildJsonObject {
        put("type", type)
        if (description.isNotEmpty()) put("description", description)
    }

    private val emptySchema = schema()

    val tools: List<RemoteTool> = listOf(
        RemoteTool(ENSURE, "Ensure the screen display is ready.", emptySchema, false),
        RemoteTool(
            LAUNCH, "Open an Android package.",
            schema(buildJsonObject {
                put("package", property("string"))
                put("cold", property("boolean"))
            }, listOf("package")), false,
        ),
        RemoteTool(
            OBSERVE, "Observe accessible elements; returns a diff by default.",
            schema(buildJsonObject {
                put("full", property("boolean"))
                put("screenshot", property("boolean", "Attach a downscaled JPEG screenshot"))
                put("ocr", property("boolean", "Attach on-device OCR visibleText lines with tap centers"))
                put("autoFallback", property("boolean", "Default true: when the element tree is empty/unlabeled, auto-attach screenshot+OCR"))
            }), true,
        ),
        RemoteTool(
            TAP, "Tap a ref or a pixel coordinate.",
            schema(buildJsonObject {
                put("ref", property("string"))
                put("snapshotId", property("string"))
                put("x", property("integer", "Pixel coordinate"))
                put("y", property("integer", "Pixel coordinate"))
                put("nx", property("integer", "Normalized x 0-999 (same scale as element bounds)"))
                put("ny", property("integer", "Normalized y 0-999 (same scale as element bounds)"))
            }), false,
        ),
        RemoteTool(
            SWIPE, "Swipe between pixel coordinates.",
            schema(buildJsonObject {
                put("x1", property("integer"))
                put("y1", property("integer"))
                put("x2", property("integer"))
                put("y2", property("integer"))
                put("durationMs", property("integer"))
            }, listOf("x1", "y1", "x2", "y2")), false,
        ),
        RemoteTool(
            TYPE, "Type text into a ref or the focused field.",
            schema(buildJsonObject {
                put("text", property("string"))
                put("ref", property("string"))
                put("snapshotId", property("string"))
            }, listOf("text")), false,
        ),
        RemoteTool(
            KEY, "Press back, home, or enter.",
            schema(buildJsonObject {
                put("key", buildJsonObject {
                    put("type", "string")
                    putJsonArray("enum") {
                        add(JsonPrimitive("back"))
                        add(JsonPrimitive("home"))
                        add(JsonPrimitive("enter"))
                    }
                })
            }, listOf("key")), false,
        ),
        RemoteTool(
            BATCH, "Run screen operations in order and stop on failure.",
            schema(buildJsonObject {
                put("steps", buildJsonObject {
                    put("type", "array")
                    put("items", schema(buildJsonObject {
                        put("tool", property("string"))
                        put("args", property("object"))
                    }, listOf("tool", "args")))
                })
            }, listOf("steps")), false,
        ),
        RemoteTool(
            WATCH,
            "Long-poll for a screen change (change-gated keyframe): returns a JPEG only when " +
                "the frame changed since the last watch/observe baseline, otherwise a tiny " +
                "unchanged response with no image. Call repeatedly while working so changes " +
                "are pushed as soon as they happen; stop calling when idle (no polling = off).",
            schema(buildJsonObject {
                put("timeoutMs", property("integer", "Max wait for a change, 0..25000, default 8000"))
                put("screenshot", property("boolean", "Attach JPEG on change, default true"))
                put("minChangeRatio", property("number", "Changed-pixel ratio that counts as a change, default 0.002"))
            }), true,
        ),
        RemoteTool(RELEASE, "Release the screen session.", emptySchema, false),
    )

    suspend fun call(name: String, args: JsonObject): JsonObject =
        // Watch long-polls must not block tap/type/etc behind the main mutex.
        if (name == WATCH) watchMutex.withLock { dispatch(name, args) }
        else mutex.withLock { dispatch(name, args) }

    private suspend fun dispatch(name: String, args: JsonObject): JsonObject {
        var code = "ok"
        try {
            val result = when (name) {
                ENSURE -> action(session.port().ensureDisplay()) {
                    put("display", "ready")
                }

                LAUNCH -> {
                    val pkg = args.string("package")
                    if (!PACKAGE_REGEX.matches(pkg)) invalid("invalid package")
                    val cold = args.boolOrNull("cold") ?: false
                    steps++
                    action(session.port().openApp(pkg, cold))
                }

                OBSERVE -> observe(args)

                TAP -> {
                    val ref = args.stringOrNull("ref")
                    val snapshotId = args.stringOrNull("snapshotId")
                    var x = args.intOrNull("x")
                    var y = args.intOrNull("y")
                    val nx = args.intOrNull("nx")
                    val ny = args.intOrNull("ny")
                    if (ref != null && snapshotId == null) {
                        invalid("snapshotId is required with ref")
                    }
                    if (ref == null && (x == null || y == null) && (nx == null || ny == null)) {
                        invalid("x/y or nx/ny are required without ref")
                    }
                    if ((nx != null && nx !in 0..999) || (ny != null && ny !in 0..999)) {
                        invalid("nx/ny must be within 0..999")
                    }
                    steps++
                    val port = session.port()
                    val snap = port.peek()
                    currentPackage = snap.packageName
                    if (ref == null && x == null && nx != null && ny != null) {
                        x = (nx.toLong() * (snap.width - 1) / 999).toInt()
                        y = (ny.toLong() * (snap.height - 1) / 999).toInt()
                    }
                    val target = if (ref != null) {
                        snap.elements.find { it.ref == ref }
                    } else {
                        targetAt(snap, x!!, y!!)
                    }
                    // Empty tree (self-drawn UI): element guard is blind, so OCR-check the
                    // visible text for payment/otp/biometric words before a coordinate tap.
                    val blocked = guard(snap, name, target)
                        ?: if (ref == null && snap.elements.none { it.meaningful } && !snap.protected) {
                            ocrGuard(port)
                        } else null
                    if (blocked != null) failure("handoff_required", blocked)
                    else if (ref != null) action(port.tapRef(ref, snapshotId!!))
                    else action(port.tapXY(x!!, y!!))
                }

                SWIPE -> {
                    val x1 = args.int("x1")
                    val y1 = args.int("y1")
                    val x2 = args.int("x2")
                    val y2 = args.int("y2")
                    val duration = args.longOrNull("durationMs") ?: 400L
                    if (duration <= 0) invalid("durationMs must be positive")
                    steps++
                    action(session.port().swipe(x1, y1, x2, y2, duration))
                }

                TYPE -> {
                    val text = args.string("text")
                    val ref = args.stringOrNull("ref")
                    val snapshotId = args.stringOrNull("snapshotId")
                    if (ref != null && snapshotId == null) {
                        invalid("snapshotId is required with ref")
                    }
                    steps++
                    val port = session.port()
                    val snap = port.peek()
                    currentPackage = snap.packageName
                    val target = ref?.let { r -> snap.elements.find { it.ref == r } }
                    val blocked = guard(snap, name, target)
                    if (blocked != null) failure("handoff_required", blocked)
                    else action(port.typeText(ref, snapshotId, text))
                }

                KEY -> {
                    val key = args.string("key")
                    if (key !in setOf("back", "home", "enter")) {
                        invalid("key must be back, home, or enter")
                    }
                    steps++
                    val port = session.port()
                    // 回车可能等于确认支付/提交验证码,与 tap/type 同过硬拦;back/home 是退出动作不拦
                    val blocked = if (key == "enter") {
                        val snap = port.peek()
                        currentPackage = snap.packageName
                        guard(snap, TYPE, snap.elements.find { it.focused })
                    } else null
                    if (blocked != null) failure("handoff_required", blocked)
                    else action(when (key) {
                        "back" -> port.back()
                        "home" -> port.pressKey(3)
                        else -> port.pressKey(66)
                    })
                }

                WATCH -> watch(args)

                BATCH -> batch(args)

                RELEASE -> {
                    steps++
                    session.release()
                    previous = null
                    currentPackage = null
                    watchThumb = null
                    watchSeq = 0
                    success()
                }

                else -> invalid("unknown tool: $name")
            }
            code = result["error"]?.jsonPrimitive?.contentOrNull ?: "ok"
            result["screenshotReason"]?.jsonPrimitive?.contentOrNull?.let { code += ":shot_$it" }
            val category = result["category"]?.jsonPrimitive?.contentOrNull
            if (code == "handoff_required" && category != null) code += ":$category"
            return result
        } catch (e: IllegalStateException) {
            code = e.message ?: "phone_unavailable"
            return failure(code)
        } catch (e: RemoteToolError) {
            code = "invalid_arguments"
            throw e
        } finally {
            // Logging must never include arguments or screen content.
            runCatching { session.log(name, currentPackage, code) }
        }
    }

    private suspend fun batch(args: JsonObject): JsonObject {
        val items = args["steps"] as? JsonArray ?: invalid("steps must be an array")
        val results = mutableListOf<JsonObject>()
        var stoppedAt: Int? = null
        for ((index, item) in items.withIndex()) {
            val step = item as? JsonObject ?: invalid("each step must be an object")
            val tool = step.string("tool")
            val stepArgs = step["args"] as? JsonObject ?: invalid("step args must be an object")
            if (tool == BATCH || tool == WATCH || tools.none { it.name == tool }) {
                invalid("invalid batch tool: $tool")
            }
            val result = dispatch(tool, stepArgs)
            results.add(result)
            if (result["ok"]?.jsonPrimitive?.booleanOrNull != true) {
                stoppedAt = index
                break
            }
        }
        return response(stoppedAt == null) {
            put("results", JsonArray(results))
            stoppedAt?.let {
                put("stoppedAt", it)
                put("error", results.last()["error"] ?: JsonPrimitive("step_failed"))
                results.last()["category"]?.let { category -> put("category", category) }
            }
        }
    }

    private suspend fun observe(args: JsonObject): JsonObject {
        val full = args.boolOrNull("full") ?: false
        val screenshot = args.boolOrNull("screenshot") ?: false
        val ocrWanted = args.boolOrNull("ocr") ?: false
        val autoFallback = args.boolOrNull("autoFallback") ?: true
        val port = session.port()
        val snap = port.snapshot()
        currentPackage = snap.packageName
        val elements = snap.elements.filter {
            it.meaningful &&
                (it.clickable || it.editable || it.scrollable || it.longClickable || it.name.isNotBlank())
        }
        val signatures = elements.associate { it.ref to signature(it) }
        val old = previous
        val encoded = elements.associate { it.ref to elementJson(it) }
        // Tree-poor screen (self-drawn UI like WeChat: window present, no named elements).
        // Mirror upstream adaptive vision: fall back to screenshot + on-device OCR.
        val treePoor = snap.hasWindow && !snap.protected &&
            elements.none { it.name.isNotBlank() }
        val autoShot = autoFallback && treePoor && !screenshot
        val wantShot = (screenshot || autoShot) && !snap.protected
        val wantOcr = (ocrWanted || (autoFallback && treePoor)) && !snap.protected
        val image = if (wantShot) session.screenshotJpeg() else null
        if (wantShot) screenshots++
        var ocrStatus: String? = null
        val visibleText = if (wantOcr) {
            val lines = withTimeoutOrNull(10_000) {
                runCatching { port.readVisibleText() }.getOrNull()
            }
            ocrStatus = when {
                lines == null -> "unavailable_or_timeout"
                lines.isEmpty() -> "empty"
                else -> "ok"
            }
            lines.orEmpty().take(80)
        } else emptyList()

        // Commit the diff only after the entire observation has succeeded.
        previous = signatures

        fun makeResponse(): JsonObject = response(true) {
            put("snapshotId", snap.snapshotId)
            put("package", snap.packageName?.let(::JsonPrimitive) ?: JsonNull)
            put("width", snap.width)
            put("height", snap.height)
            put("changedDuringRead", snap.changedDuringRead)
            put("protected", snap.protected)
            if (old == null || full) {
                put("elements", JsonArray(elements.map { encoded.getValue(it.ref) }))
            } else {
                put("added", JsonArray(elements.filter { it.ref !in old }.map { encoded.getValue(it.ref) }))
                put("changed", JsonArray(elements.filter {
                    it.ref in old && old[it.ref] != signatures[it.ref]
                }.map { encoded.getValue(it.ref) }))
                put("removed", JsonArray(old.keys.filter { it !in signatures }.map(::JsonPrimitive)))
            }
            put("treePoor", treePoor)
            if (wantShot) {
                put("screenshotReason", if (autoShot) "auto_empty_tree" else "explicit")
                put("screenshotJpegBase64", image?.let {
                    JsonPrimitive(Base64.getEncoder().encodeToString(it.jpeg))
                } ?: JsonNull)
                put("screenshotBytes", image?.jpeg?.size ?: 0)
                put("screenshotWidth", image?.width ?: 0)
                put("screenshotHeight", image?.height ?: 0)
            }
            if (wantOcr) {
                put("ocrStatus", ocrStatus ?: "unavailable_or_timeout")
                putJsonArray("visibleText") {
                    visibleText.forEach { line ->
                        add(buildJsonObject {
                            put("text", line.text)
                            put("bounds", JsonArray(line.bounds.map(::JsonPrimitive)))
                            if (line.bounds.size >= 4 && snap.width > 1 && snap.height > 1) {
                                put("cx", ((line.bounds[0] + line.bounds[2]) / 2.0 * (snap.width - 1) / 999).toInt())
                                put("cy", ((line.bounds[1] + line.bounds[3]) / 2.0 * (snap.height - 1) / 999).toInt())
                            }
                            line.confidence?.let { put("confidence", it) }
                        })
                    }
                }
            }
        }

        // The byte count is approximate because the counter itself is included in the response.
        val estimate = makeResponse().toString().toByteArray(Charsets.UTF_8).size
        observeBytes += estimate
        return makeResponse()
    }

    /**
     * Change-gated keyframe push over request/response MCP: block until the virtual-screen
     * frame differs from the last baseline (tile/pixel diff on a 48px-wide grayscale thumb),
     * then return the JPEG once. Unchanged timeouts return no image at all, so an idle
     * screen costs a few dozen bytes per poll instead of a screenshot.
     */
    private suspend fun watch(args: JsonObject): JsonObject {
        val timeoutMs = (args.longOrNull("timeoutMs") ?: 8_000L).coerceIn(0, 25_000)
        val wantShot = args.boolOrNull("screenshot") ?: true
        val minRatio = args.doubleOrNull("minChangeRatio") ?: 0.002
        val port = session.port()
        val snap = port.peek()
        currentPackage = snap.packageName
        if (snap.protected) return failure("handoff_required", "protected")

        fun changedResponse(image: Screenshot?, ratio: Double, bbox: List<Int>, initial: Boolean): JsonObject =
            response(true) {
                put("changed", true)
                if (initial) put("initial", true)
                put("seq", watchSeq)
                put("changeRatio", ratio)
                put("bbox", JsonArray(bbox.map(::JsonPrimitive)))
                put("package", snap.packageName?.let(::JsonPrimitive) ?: JsonNull)
                if (wantShot) {
                    put("screenshotJpegBase64", image?.let {
                        JsonPrimitive(Base64.getEncoder().encodeToString(it.jpeg))
                    } ?: JsonNull)
                    put("screenshotBytes", image?.jpeg?.size ?: 0)
                    put("screenshotWidth", image?.width ?: 0)
                    put("screenshotHeight", image?.height ?: 0)
                }
            }

        fun accept(image: Screenshot) {
            watchThumb = image.thumb
            watchThumbWidth = image.thumbWidth
            watchThumbHeight = image.thumbHeight
            watchSeq++
            if (wantShot) screenshots++
        }

        val started = System.nanoTime()
        var lastRatio = 0.0
        while (true) {
            val image = session.screenshotJpeg()
                ?: return failure("screenshot_unavailable")
            val base = watchThumb
            if (base == null) {
                accept(image)
                return changedResponse(image, 1.0, listOf(0, 0, 999, 999), initial = true)
            }
            val thumb = image.thumb
            if (thumb == null || image.thumbWidth != watchThumbWidth ||
                image.thumbHeight != watchThumbHeight || thumb.size != base.size
            ) {
                accept(image)
                return changedResponse(image, 1.0, listOf(0, 0, 999, 999), initial = false)
            }
            val w = watchThumbWidth
            val h = watchThumbHeight
            var changedPixels = 0
            var minX = w; var minY = h; var maxX = -1; var maxY = -1
            for (i in thumb.indices) {
                val d = (thumb[i].toInt() and 0xFF) - (base[i].toInt() and 0xFF)
                if (d > 18 || d < -18) {
                    changedPixels++
                    val x = i % w; val y = i / w
                    if (x < minX) minX = x
                    if (x > maxX) maxX = x
                    if (y < minY) minY = y
                    if (y > maxY) maxY = y
                }
            }
            lastRatio = if (thumb.isEmpty()) 0.0 else changedPixels.toDouble() / thumb.size
            if (lastRatio >= minRatio && maxX >= 0) {
                val bbox = listOf(
                    if (w <= 1) 0 else minX * 999 / (w - 1),
                    if (h <= 1) 0 else minY * 999 / (h - 1),
                    if (w <= 1) 999 else maxX * 999 / (w - 1),
                    if (h <= 1) 999 else maxY * 999 / (h - 1),
                )
                accept(image)
                return changedResponse(image, lastRatio, bbox, initial = false)
            }
            val waitedMs = (System.nanoTime() - started) / 1_000_000
            if (waitedMs >= timeoutMs) {
                return response(true) {
                    put("changed", false)
                    put("seq", watchSeq)
                    put("changeRatio", lastRatio)
                    put("waitedMs", waitedMs)
                }
            }
            delay(minOf(200L, timeoutMs - waitedMs).coerceAtLeast(1))
        }
    }

    private fun signature(e: UiElement): String = buildJsonObject {
        put("name", if (e.secret) "" else e.name)
        put("bounds", JsonArray(e.bounds.map(::JsonPrimitive)))
        put("states", JsonArray(e.states.sorted().map(::JsonPrimitive)))
        put("focused", e.focused)
        put("role", e.role)
        put("clickable", e.clickable)
        put("editable", e.editable)
        put("password", e.secret)
        put("placeholder", e.placeholder?.let(::JsonPrimitive) ?: JsonNull)
    }.toString()

    private fun elementJson(e: UiElement): JsonObject = buildJsonObject {
        put("ref", e.ref)
        put("role", e.role)
        put("name", if (e.secret) "" else e.name)
        put("bounds", JsonArray(e.bounds.map(::JsonPrimitive)))
        put("clickable", e.clickable)
        put("editable", e.editable)
        put("focused", e.focused)
        put("password", e.secret)
        put("placeholder", e.placeholder?.let(::JsonPrimitive) ?: JsonNull)
    }

    private fun targetAt(s: ScreenSnapshot, x: Int, y: Int): UiElement? {
        if (s.width <= 0 || s.height <= 0) return null
        val nx = if (s.width <= 1) 0 else (x.toDouble() * 999 / (s.width - 1)).toInt()
        val ny = if (s.height <= 1) 0 else (y.toDouble() * 999 / (s.height - 1)).toInt()
        // Prefer the smallest matching element so a large container does not hide a button.
        return s.elements.filter {
            val b = it.bounds
            b.size >= 4 && nx in b[0]..b[2] && ny in b[1]..b[3]
        }.minByOrNull {
            val b = it.bounds
            (b[2] - b[0]).toLong().coerceAtLeast(0) *
                (b[3] - b[1]).toLong().coerceAtLeast(0)
        }
    }

    private fun containsAny(text: String?, words: List<String>): Boolean =
        text != null && words.any { text.contains(it, ignoreCase = true) }

    /** OCR-based hard block for coordinate taps on tree-poor screens; null when clear/unavailable. */
    private suspend fun ocrGuard(port: ScreenPort): String? {
        val lines = withTimeoutOrNull(8_000) {
            runCatching { port.readVisibleText() }.getOrNull()
        } ?: return null
        val text = lines.joinToString(" ") { it.text }
        return when {
            containsAny(text, OTP_WORDS) -> "otp"
            containsAny(text, BIOMETRIC_WORDS) -> "biometric"
            containsAny(text, PAYMENT_WORDS) && AMOUNT_REGEX.containsMatchIn(text) -> "payment"
            else -> null
        }
    }

    private fun guard(s: ScreenSnapshot, tool: String, target: UiElement?): String? {
        if (s.protected || s.captureError != null ||
            (s.hasWindow && s.elements.isEmpty() && s.unreadableApp != null)
        ) return "unreadable"

        if (s.elements.any { it.secret && it.focused } ||
            (tool == TYPE && target?.secret == true)
        ) return "password"

        val hasOtp = s.elements.any {
            containsAny(it.name, OTP_WORDS) || containsAny(it.placeholder, OTP_WORDS)
        }
        if ((tool == TYPE && hasOtp) ||
            (tool == TAP && (containsAny(target?.name, OTP_WORDS) ||
                containsAny(target?.placeholder, OTP_WORDS)))
        ) return "otp"

        val hasAmount = s.elements.any {
            AMOUNT_REGEX.containsMatchIn(it.name) ||
                (it.placeholder?.let(AMOUNT_REGEX::containsMatchIn) == true)
        }
        val hasPayment = s.elements.any { containsAny(it.name, PAYMENT_WORDS) }
        if ((hasAmount && hasPayment) ||
            (tool == TAP && containsAny(target?.name, PAYMENT_WORDS))
        ) return "payment"

        if (s.elements.any { containsAny(it.name, BIOMETRIC_WORDS) }) return "biometric"
        return null
    }

    private fun action(
        result: ActionResult,
        extra: JsonObjectBuilder.() -> Unit = {},
    ): JsonObject = when (result) {
        is ActionResult.Failed -> response(false) {
            put("error", result.reason)
            result.hint?.let { put("hint", it) }
        }
        is ActionResult.Ok -> response(true) {
            result.changed?.let { put("changed", it) }
            result.appSwitched?.let { put("appSwitched", it) }
            if (result.relocated) put("relocated", true)
            result.relocatedTo?.let { put("relocatedTo", it) }
            if (result.switchedByTarget) put("switchedByTarget", true)
            result.verification?.let { put("verification", it.wire) }
            result.hint?.let { put("hint", it) }
            if (result.secret) put("secret", true)
            result.settled?.let { put("settled", it) }
            result.coveredBy?.let { put("coveredBy", it) }
            result.opened?.let { put("opened", it.toJson()) }
            result.inProfile?.let { put("inProfile", it) }
            result.profileUser?.let { put("profileUser", it) }
            result.requestedUser?.let { put("requestedUser", it) }
            extra()
        }
    }

    private fun success(): JsonObject = response(true)
    private fun failure(error: String, category: String? = null): JsonObject = response(false) {
        put("error", error)
        category?.let { put("category", it) }
    }

    private fun response(ok: Boolean, body: JsonObjectBuilder.() -> Unit = {}): JsonObject =
        buildJsonObject {
            put("ok", ok)
            body()
            put("counters", buildJsonObject {
                put("steps", steps)
                put("observeBytes", observeBytes)
                put("screenshots", screenshots)
            })
        }

    private fun invalid(message: String): Nothing = throw RemoteToolError(message)

    private fun JsonObject.string(key: String): String =
        stringOrNull(key) ?: invalid("$key must be a string")

    private fun JsonObject.stringOrNull(key: String): String? {
        val value = this[key] ?: return null
        val primitive = value as? JsonPrimitive ?: invalid("$key must be a string")
        if (!primitive.isString) invalid("$key must be a string")
        return primitive.content
    }

    private fun JsonObject.boolOrNull(key: String): Boolean? {
        val value = this[key] ?: return null
        val primitive = value as? JsonPrimitive ?: invalid("$key must be a boolean")
        if (primitive.isString) invalid("$key must be a boolean")
        return primitive.booleanOrNull ?: invalid("$key must be a boolean")
    }

    private fun JsonObject.int(key: String): Int =
        intOrNull(key) ?: invalid("$key must be an integer")

    private fun JsonObject.intOrNull(key: String): Int? {
        val value = this[key] ?: return null
        val primitive = value as? JsonPrimitive ?: invalid("$key must be an integer")
        if (primitive.isString) invalid("$key must be an integer")
        return primitive.intOrNull ?: invalid("$key must be an integer")
    }

    private fun JsonObject.doubleOrNull(key: String): Double? {
        val value = this[key] ?: return null
        val primitive = value as? JsonPrimitive ?: invalid("$key must be a number")
        if (primitive.isString) invalid("$key must be a number")
        return primitive.doubleOrNull ?: invalid("$key must be a number")
    }

    private fun JsonObject.longOrNull(key: String): Long? {
        val value = this[key] ?: return null
        val primitive = value as? JsonPrimitive ?: invalid("$key must be an integer")
        if (primitive.isString) invalid("$key must be an integer")
        return primitive.longOrNull ?: invalid("$key must be an integer")
    }
}
