package dev.sebastiano.ciacola.document.render

import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.skiaPaint

actual fun ditheredPaint(): Paint = Paint().apply { skiaPaint.isDither = true }
