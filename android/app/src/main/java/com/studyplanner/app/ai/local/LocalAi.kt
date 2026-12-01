package com.studyplanner.app.ai.local

import android.app.Application
import android.net.Uri
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.time.LocalDateTime

/**
 * The on-phone AI as the rest of the app sees it: the settings, the model files and the models, behind one master
 * switch. While [LocalAiSettings.enabled] is off nothing here loads a model, and [generate] and [askAction] refuse.
 * The chat model writes text ([generate]); the action model turns a sentence into a function call ([askAction]).
 */
class LocalAi(app: Application, private val scope: CoroutineScope) {

    private val prefs = LocalPrefs(app, scope)
    val store = ModelStore(app, scope)
    private val model = LocalModel(app, scope)

    val settings: StateFlow<LocalAiSettings> = prefs.settings
    val modelState: StateFlow<ModelState> = model.state

    /** The master switch is on and the chat model is on the phone: answers, summaries and the news brief may show and run. */
    val chatReady: StateFlow<Boolean> = combine(prefs.settings, store.installed) { s, installed ->
        s.enabled && ModelSlot.CHAT in installed
    }.stateIn(scope, SharingStarted.Eagerly, false)

    /** The master switch is on and the action model is on the phone. */
    val actionReady: StateFlow<Boolean> = combine(prefs.settings, store.installed) { s, installed ->
        s.enabled && ModelSlot.ACTION in installed
    }.stateIn(scope, SharingStarted.Eagerly, false)

    /** Either model is in place: the offline Ask box can do something (reminders need either; questions need chat). */
    val ready: StateFlow<Boolean> = combine(chatReady, actionReady) { c, a -> c || a }
        .stateIn(scope, SharingStarted.Eagerly, false)

    /** Streams the chat model's answer to [request]. Fails with [LocalAiException] if the switch is off or there is no chat model. */
    fun generate(request: LocalRequest): Flow<String> = flow {
        check()
        if (!store.isInstalled(ModelSlot.CHAT)) throw LocalAiException("No chat model is installed. Download or import one in Settings.")
        emitAll(model.generate(ModelSlot.CHAT, store.fileFor(ModelSlot.CHAT), request))
    }

    /** What the action model makes of [text]: its function call, or null if it made none. Fails if the switch is off or there is no action model. */
    suspend fun askAction(text: String, now: LocalDateTime = LocalDateTime.now()): FunctionCall? {
        check()
        if (!store.isInstalled(ModelSlot.ACTION)) throw LocalAiException("No action model is installed. Import one in Settings.")
        return model.callFunction(store.fileFor(ModelSlot.ACTION), Prompts.action(text, now))
    }

    private fun check() {
        if (!settings.value.enabled) throw LocalAiException("On-phone AI is switched off in Settings.")
    }

    /** Settings > Test model, chat: loads the chat model, writes a short answer and times it. */
    suspend fun speedTest(): SpeedResult {
        if (!settings.value.enabled || !store.isInstalled(ModelSlot.CHAT)) throw LocalAiException("Switch on-phone AI on and install the chat model first.")
        return model.speedTest(store.fileFor(ModelSlot.CHAT))
    }

    /** Settings > Test model, action: a sample reminder sentence, and what the model made of it. */
    suspend fun actionTest(): String {
        val call = askAction("Remind me to call mum at 6pm tomorrow")
            ?: return "The action model answered, but not with a function call."
        val shown = call.args.entries.joinToString(", ") { "${it.key}=${it.value}" }
        return "Call: ${call.name}($shown)"
    }

    /** Frees the model's memory now: on lock, when the app leaves the screen, or when the switch goes off. */
    fun shutdown() = model.shutdown()

    fun setEnabled(on: Boolean) {
        if (!on) shutdown()
        scope.launch { prefs.setEnabled(on) }
    }

    fun setOfflineAsk(on: Boolean) { scope.launch { prefs.setOfflineAsk(on) } }
    fun setBriefSummary(on: Boolean) { scope.launch { prefs.setBriefSummary(on) } }
    fun setNotesHelper(on: Boolean) { scope.launch { prefs.setNotesHelper(on) } }

    fun importModel(uri: Uri, slot: ModelSlot) {
        shutdown() // an imported file may replace the one that is loaded
        store.importFrom(uri, slot)
    }

    /** Deletes a slot's model file to free its storage. */
    fun deleteModel(slot: ModelSlot) {
        shutdown()
        store.delete(slot)
    }
}
