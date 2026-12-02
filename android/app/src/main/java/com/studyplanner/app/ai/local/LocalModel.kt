package com.studyplanner.app.ai.local

import android.content.Context
import android.util.Log
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.Conversation
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.Message
import com.google.ai.edge.litertlm.OpenApiTool
import com.google.ai.edge.litertlm.ThinkingConfig
import com.google.ai.edge.litertlm.SessionConfig
import com.google.ai.edge.litertlm.Session
import com.google.ai.edge.litertlm.InputData
import com.google.ai.edge.litertlm.ToolCall
import com.google.ai.edge.litertlm.tool
import com.google.ai.edge.litertlm.SamplerConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File

/** What went wrong, in words fit to show the person. */
class LocalAiException(message: String, cause: Throwable? = null) : Exception(message, cause)

enum class ModelState { Unloaded, Loading, Ready, Generating }

/** How fast the model ran in Settings > Test model. */
data class SpeedResult(val words: Int, val seconds: Double, val loadSeconds: Double, val gpu: Boolean) {
    val wordsPerSecond: Double get() = if (seconds > 0) words / seconds else 0.0
}

/**
 * The model running on this phone, through Google's LiteRT-LM. Two kinds, one at a time (a 6 GB phone has no room for
 * both): the **chat** model (Qwen3.5 0.8B) writes answers and summaries, the **action** model (FunctionGemma 270M)
 * turns a sentence into a function call. Asking for the other one frees the loaded one first.
 *
 * It is loaded only when something asks, and let go again after [IDLE_MS] of nothing, when the app locks, and when
 * the app leaves the screen ([shutdown]). Nothing here runs in the background: there is no service or worker, only the
 * call that asked. One request is served at a time. A prompt and its answer are never logged.
 *
 * The chat model is recurrent (Qwen3.5's GatedDeltaNet layers): a new conversation on an engine that has already run
 * another one carries that one's state along (LiteRT-LM issue 3165). So **every chat request gets a brand new
 * Engine**, which is closed again when it is done; no question, summary or note can leak into the next. The action
 * model is plain attention, so its engine is kept for the idle period and each call still starts a new conversation.
 */
class LocalModel(context: Context, private val scope: CoroutineScope) {

    private val app = context.applicationContext
    private val cacheDir = File(app.cacheDir, "litertlm")

    private val mutex = Mutex()
    private val _state = MutableStateFlow(ModelState.Unloaded)
    val state: StateFlow<ModelState> = _state.asStateFlow()

    @Volatile private var engine: Engine? = null
    @Volatile private var loadedPath: String? = null
    @Volatile private var onGpu = false
    @Volatile private var conversation: Conversation? = null
    @Volatile private var session: Session? = null

    /** Bumped by [shutdown]; a request that started under an older number stops at its next piece. */
    @Volatile private var epoch = 0
    private var idleTimer: Job? = null

    /** The tools the action model is given, read once from `assets/ai/tools.json`. */
    private val tools: List<ToolSpec> by lazy {
        runCatching { ToolSpecs.parse(app.assets.open(TOOLS_ASSET).bufferedReader().use { it.readText() }) }.getOrDefault(emptyList())
    }

    /**
     * Writes the answer to [request] with the model in [file] (the [slot]'s model), as a stream of pieces of text.
     * Runs on a background dispatcher itself. Throws [LocalAiException] when the model can't be loaded or fails.
     * Cancelling the collector stops the model. Reasoning (`<think>`) and end-of-turn tokens are never passed on.
     */
    fun generate(slot: ModelSlot, file: File, request: LocalRequest): Flow<String> = flow {
        val started = epoch
        val filter = ThinkFilter()
        withEngine(slot, file) { e ->
            val conv = newConversation(e, slot, request)
            conversation = conv
            try {
                conv.sendMessageAsync(request.user).collect { message ->
                    if (epoch != started) throw CancellationException("The model was shut down.")
                    val piece = filter.feed(message.toString())
                    if (piece.isNotEmpty()) emit(piece)
                }
                val tail = filter.finish()
                if (tail.isNotEmpty()) emit(tail)
            } finally {
                conversation = null
                runCatching { conv.cancelProcess() } // a no-op once it has finished; stops it when the collector left early
                runCatching { conv.close() }
            }
        }
    }.flowOn(Dispatchers.Default)

    /**
     * Asks the action model in [file] to answer [request] with a function call, and returns the first call it made, or
     * null if it made none.
     *
     * With `assets/ai/tools.prompt.txt` (the tools as the model was trained to see them) the prompt is built here exactly
     * as in training and run raw ([actionPrompt]); the engine's own FunctionGemma template lays the tools out
     * differently, and the fine-tune then drops optional fields like the reminder time. Without that file (a model
     * someone else trained) the engine's template and tool parser are used.
     */
    suspend fun callFunction(file: File, request: LocalRequest): FunctionCall? = withContext(Dispatchers.Default) {
        val started = epoch
        withEngine(ModelSlot.ACTION, file) { e ->
            val block = trainedToolBlock
            if (block != null) {
                val s = e.createSession(SessionConfig(SamplerConfig(topK = 1, topP = 1.0, temperature = 0.0)))
                session = s
                try {
                    val text = s.generateContent(listOf(InputData.Text(actionPrompt(request, block))))
                    if (epoch != started) throw CancellationException("The model was shut down.")
                    FunctionCallParser.parse(text)
                } finally {
                    session = null
                    runCatching { s.close() }
                }
            } else {
                val conv = newConversation(e, ModelSlot.ACTION, request)
                conversation = conv
                try {
                    val text = StringBuilder()
                    val calls = ArrayList<ToolCall>()
                    conv.sendMessageAsync(request.user).collect { message ->
                        if (epoch != started) throw CancellationException("The model was shut down.")
                        text.append(message.toString())
                        calls += message.toolCalls
                    }
                    calls.firstOrNull()?.let { FunctionCall(it.name, it.arguments) } ?: FunctionCallParser.parse(text.toString())
                } finally {
                    conversation = null
                    runCatching { conv.cancelProcess() }
                    runCatching { conv.close() }
                }
            }
        }
    }

    /** `assets/ai/tools.prompt.txt`, or null if the app has none. */
    private val trainedToolBlock: String? by lazy {
        runCatching { app.assets.open(TOOLS_PROMPT_ASSET).bufferedReader().use { it.readText() } }.getOrNull()?.ifBlank { null }
    }

    /** The Settings speed test: loads the chat model, writes a short answer and times it. */
    suspend fun speedTest(file: File): SpeedResult {
        val t0 = System.nanoTime()
        var first = 0L
        val text = StringBuilder()
        generate(ModelSlot.CHAT, file, Prompts.SPEED_TEST).collect { piece ->
            if (first == 0L) first = System.nanoTime()
            text.append(piece)
        }
        val end = System.nanoTime()
        val words = text.trim().split(Regex("\\s+")).count { it.isNotEmpty() }
        val loadSeconds = (first - t0) / 1e9
        return SpeedResult(words, (end - first) / 1e9, loadSeconds, onGpu)
    }

    /**
     * Stops any request in progress and frees the model's memory. Safe to call at any time, from any thread; the
     * memory is released as soon as the request in progress has stopped.
     */
    fun shutdown() {
        epoch++
        runCatching { conversation?.cancelProcess() }
        runCatching { session?.cancelProcess() }
        idleTimer?.cancel()
        scope.launch(Dispatchers.Default) { mutex.withLock { release() } }
    }

    /** Runs [block] with the engine for [file], loaded first if needed, while holding the one-at-a-time lock. */
    private suspend fun <T> withEngine(slot: ModelSlot, file: File, block: suspend (Engine) -> T): T = mutex.withLock {
        idleTimer?.cancel()
        try {
            val e = loaded(slot, file)
            _state.value = ModelState.Generating
            block(e)
        } catch (e: CancellationException) {
            throw e
        } catch (e: LocalAiException) {
            throw e
        } catch (e: OutOfMemoryError) {
            release()
            throw LocalAiException(TOO_BIG, e)
        } catch (e: Exception) {
            Log.w(TAG, "Request failed", e) // the engine's error; never contains prompts or notes
            throw LocalAiException("The on-phone model stopped with an error. Try again.", e)
        } finally {
            if (slot == ModelSlot.CHAT) {
                release() // a new engine for the next chat request: see the class comment
            } else {
                if (engine != null) _state.value = ModelState.Ready
                armIdleTimer()
            }
        }
    }

    private fun armIdleTimer() {
        idleTimer?.cancel()
        idleTimer = scope.launch(Dispatchers.Default) {
            delay(IDLE_MS)
            mutex.withLock { release() }
        }
    }

    /** Frees the engine. Callers hold [mutex]. */
    private fun release() {
        val e = engine ?: run { _state.value = ModelState.Unloaded; return }
        engine = null
        loadedPath = null
        runCatching { e.close() }
        _state.value = ModelState.Unloaded
    }

    /**
     * The engine for [file]. Whatever else is loaded is freed first, so only one model is ever in memory. A chat request
     * always gets a new engine; an action engine already loaded is reused. The GPU is tried first, then the CPU.
     * Callers hold [mutex].
     */
    private fun loaded(slot: ModelSlot, file: File): Engine {
        if (slot == ModelSlot.ACTION) engine?.let { if (loadedPath == file.path) return it }
        release()
        if (!file.isFile) throw LocalAiException("The model file is missing. Download or import it in Settings.")
        _state.value = ModelState.Loading
        // The engine refuses a cache folder that doesn't exist, and Android may empty the cache at any time.
        cacheDir.mkdirs()
        // The GPU is much faster when the phone's driver supports it; a model or phone that refuses it still runs on the CPU.
        // The last try leaves the window size to the model, for an imported file built with a different one. The first
        // GPU start on a phone builds the GPU program cache and can take a while.
        val tokens = if (slot == ModelSlot.ACTION) ACTION_CONTEXT_TOKENS else CHAT_CONTEXT_TOKENS
        val attempts = listOf(
            Triple(true, tokens, "gpu"),
            Triple(false, tokens, "cpu"),
            Triple(false, null, "cpu default"),
        )
        var last: Throwable? = null
        for ((gpu, window, label) in attempts) {
            val candidate = Engine(
                EngineConfig(
                    modelPath = file.path,
                    backend = if (gpu) Backend.GPU() else Backend.CPU(),
                    maxNumTokens = window,
                    cacheDir = cacheDir.path,
                ),
            )
            try {
                candidate.initialize()
                engine = candidate
                loadedPath = file.path
                onGpu = gpu
                _state.value = ModelState.Ready
                return candidate
            } catch (e: OutOfMemoryError) {
                runCatching { candidate.close() }
                _state.value = ModelState.Unloaded
                throw LocalAiException(TOO_BIG, e)
            } catch (e: Exception) {
                Log.w(TAG, "Loading on $label failed", e)  // the engine's own error; never contains prompts or notes
                runCatching { candidate.close() }
                last = e
            }
        }
        _state.value = ModelState.Unloaded
        val why = last?.message?.lineSequence()?.firstOrNull { it.isNotBlank() }?.take(240)
        throw LocalAiException("Couldn't load the ${slot.title.lowercase()}. It may be too big for this phone or not a valid .litertlm file." +
            (why?.let { "\nDetails: $it" } ?: ""), last)
    }

    /** A new conversation for one request. Chat: thinking off. Action: the tools declared, calls handed back unexecuted. */
    private fun newConversation(e: Engine, slot: ModelSlot, request: LocalRequest): Conversation = when (slot) {
        ModelSlot.ACTION -> e.createConversation(
            ConversationConfig(
                systemInstruction = Contents.of(request.system),
                tools = tools.map { tool(DeclaredTool(it.json)) },
                samplerConfig = SamplerConfig(topK = 1, topP = 1.0, temperature = 0.0),
                automaticToolCalling = false,
                maxOutputToken = request.maxTokens,
            ),
        )
        ModelSlot.CHAT -> {
            val history = request.history.map { if (it.fromUser) Message.user(it.text) else Message.model(it.text) }
            fun config(thinking: ThinkingConfig?) = ConversationConfig(
                systemInstruction = Contents.of(request.system),
                initialMessages = history,
                samplerConfig = SamplerConfig(topK = 40, topP = 0.95, temperature = 0.7),
                maxOutputToken = request.maxTokens,
                thinkingConfig = thinking,
            )
            // Qwen3.5 thinks by default, and can loop inside <think> until it runs out of tokens. Asked not to; if a
            // fine-tune's engine refuses that setting, go without it (the stream filter hides any <think> text anyway).
            runCatching { e.createConversation(config(ThinkingConfig(enableThinking = false))) }
                .getOrElse { e.createConversation(config(null)) }
        }
    }

    /** A tool the model may call, declared as JSON. Calls are returned to us ([ConversationConfig.automaticToolCalling] off), never run here. */
    private class DeclaredTool(private val json: String) : OpenApiTool {
        override fun getToolDescriptionJsonString(): String = json
        override fun execute(paramsJsonString: String): String = "{}"
    }

    companion object {
        const val IDLE_MS = 2 * 60 * 1000L
        /** Room for about 1,500 words in, an answer out and the instruction; more costs memory for nothing. */
        const val CHAT_CONTEXT_TOKENS = 4096
        /** A sentence in and a call out. Google's FunctionGemma builds are made with a 1,024-token window. */
        const val ACTION_CONTEXT_TOKENS = 1024
        private const val TAG = "LocalModel"
        private const val TOOLS_ASSET = "ai/tools.json"
        /** The tools rendered by the training chat template: `training/functiongemma/render_decls.py`. */
        private const val TOOLS_PROMPT_ASSET = "ai/tools.prompt.txt"
        const val TOO_BIG = "Not enough memory for this model. Close other apps and try again."
    }
}

/**
 * The action model's prompt exactly as in training (FunctionGemma's Hugging Face chat template): the instruction, the
 * pre-rendered tool [block], the sentence, and the model's turn opened. Checked against the training rendering by
 * `training/tests/test_render_decls.py` and `ActionPromptTest`. The leading `<bos>` of the training text is left out:
 * the engine adds it and refuses it in the input.
 */
internal fun actionPrompt(request: LocalRequest, block: String): String =
    "<start_of_turn>developer\n" + request.system + block +
        "<end_of_turn>\n<start_of_turn>user\n" + request.user + "<end_of_turn>\n<start_of_turn>model\n"
