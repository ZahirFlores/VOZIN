package com.equipo4.guantetraductor

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Modo "mostrar pantalla": texto gigante para enseñar el teléfono a otra persona. */
@Composable
fun ShowScreen(onClose: () -> Unit) {
    val messages by GloveState.messages.collectAsState()
    val currentWord by GloveState.currentWord.collectAsState()
    val partial by GloveState.partial.collectAsState()

    val last = messages.lastOrNull()
    val label: String
    val text: String
    when {
        partial.isNotEmpty() -> { label = "🎤 Micrófono · escuchando…"; text = partial }
        currentWord.isNotEmpty() -> { label = "🧤 Guante · escribiendo…"; text = currentWord }
        last != null -> { label = sourceLabel(last.source); text = last.text }
        else -> { label = ""; text = "—" }
    }

    val view = LocalView.current
    DisposableEffect(Unit) {
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = false }
    }

    Box(
        Modifier
            .fillMaxSize()
            .systemBarsPadding()
            .clickable(onClickLabel = "Cerrar", onClick = onClose)
            .padding(24.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            label,
            fontSize = 16.sp,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.align(Alignment.TopCenter)
        )
        Text(
            text,
            fontSize = 64.sp,
            fontWeight = FontWeight.Bold,
            textAlign = TextAlign.Center,
            lineHeight = 72.sp,
            modifier = Modifier.verticalScroll(rememberScrollState())
        )
        Text(
            "Toca para cerrar",
            fontSize = 14.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.align(Alignment.BottomCenter)
        )
    }
}
