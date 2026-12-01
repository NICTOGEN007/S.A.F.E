package com.studyplanner.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.studyplanner.app.ai.local.LocalAiException
import com.studyplanner.app.ai.local.LocalRequest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * One answer being written by the on-phone model, for the screens that offer a Summarize or Ask button. The text lives
 * only in this object (so in memory, and only while the screen does): leaving the screen cancels the scope, which stops
 * the model, and nothing is saved or logged.
 */
class AiRun(private val scope: CoroutineScope, private val vm: MainViewModel) {
    var text by mutableStateOf("")
        private set
    var loading by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    private var job: Job? = null

    val started: Boolean get() = loading || text.isNotEmpty() || error != null

    fun start(request: LocalRequest) {
        job?.cancel()
        text = ""
        error = null
        loading = true
        job = scope.launch {
            try {
                vm.aiGenerate(request).collect { piece -> text = (text + piece).trimStart() }
                if (text.isBlank()) error = "The model didn't write anything. Try again."
            } catch (e: LocalAiException) {
                error = e.message
            } finally {
                loading = false
            }
        }
    }

    fun clear() {
        job?.cancel()
        text = ""
        error = null
        loading = false
    }
}

@Composable
fun rememberAiRun(vm: MainViewModel): AiRun {
    val scope = rememberCoroutineScope()
    return remember(scope, vm) { AiRun(scope, vm) }
}

/** The answer box: a spinner until the first words, then the text as it is written, or why it failed. */
@Composable
fun AiAnswer(run: AiRun, modifier: Modifier = Modifier) {
    if (!run.started) return
    GlassCard(modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            TileLabel("Written on this phone")
            if (run.text.isNotEmpty()) Text(run.text, style = MaterialTheme.typography.bodyMedium)
            if (run.loading && run.text.isEmpty()) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    Text("Working on it…", style = MaterialTheme.typography.bodySmall)
                }
            }
            run.error?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
        }
    }
}
