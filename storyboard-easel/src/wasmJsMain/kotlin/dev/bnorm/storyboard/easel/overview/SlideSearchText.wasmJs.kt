package dev.bnorm.storyboard.easel.overview

internal actual fun String.decomposeAccents(): String = normalizeNfd(this)

@OptIn(ExperimentalWasmJsInterop::class)
private fun normalizeNfd(text: String): String = js("text.normalize('NFD')")
