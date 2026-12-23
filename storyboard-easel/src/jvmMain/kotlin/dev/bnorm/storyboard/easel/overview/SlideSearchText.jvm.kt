package dev.bnorm.storyboard.easel.overview

import java.text.Normalizer

internal actual fun String.decomposeAccents(): String = Normalizer.normalize(this, Normalizer.Form.NFD)
