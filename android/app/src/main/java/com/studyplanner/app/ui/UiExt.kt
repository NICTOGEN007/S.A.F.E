package com.studyplanner.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.StateFlow

/** Lifecycle-aware shorthand so screens can write `by vm.something.collectAsStateValue()`. */
@Composable
fun <T> StateFlow<T>.collectAsStateValue(): State<T> = collectAsStateWithLifecycle()
