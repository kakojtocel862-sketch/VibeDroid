package dev.vibedroid.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource

/**
 * A localized transient message: a string resource plus its format arguments.
 * Keeping messages as resource ids guarantees that no user-facing text is hardcoded
 * in ViewModels or Composables.
 */
data class UiMessage(
    val resId: Int,
    val args: List<Any> = emptyList(),
) {
    constructor(resId: Int, arg: Any) : this(resId, listOf(arg))
}

@Composable
fun UiMessage.text(): String = stringResource(resId, *args.toTypedArray())
