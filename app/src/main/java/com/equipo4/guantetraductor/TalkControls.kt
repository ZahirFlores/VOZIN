package com.equipo4.guantetraductor

import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Botón para empezar y terminar de hablar. Hace lo mismo que el botón físico del guante:
 * mientras está activo el guante lee las señas, y al terminar se dice la palabra acumulada.
 */
@Composable
fun TalkButton() {
    val ctx = LocalContext.current
    val talking by GloveState.talking.collectAsState()
    Button(
        onClick = {
            ctx.startService(
                Intent(ctx, GloveService::class.java)
                    .setAction(GloveService.ACTION_TALK)
                    .putExtra("on", !talking)
            )
        },
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp),
        shape = RoundedCornerShape(18.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = if (talking) Color(0xFFDC2626) else MaterialTheme.colorScheme.secondary,
            contentColor = if (talking) Color.White else MaterialTheme.colorScheme.onSecondary
        )
    ) {
        Text(
            if (talking) "■  Terminar y decir" else "🎙  Empezar a hablar",
            fontSize = 18.sp,
            fontWeight = FontWeight.Bold
        )
    }
}

/** Solo para el modo debug: simula una palabra deletreada sin necesitar el guante. */
@Composable
fun SimulatorRow() {
    val ctx = LocalContext.current
    var word by remember { mutableStateOf("OCA") }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        OutlinedTextField(
            value = word,
            onValueChange = { word = it.uppercase() },
            modifier = Modifier.weight(1f),
            label = { Text("Simular palabra (letras A E I O U C)") },
            singleLine = true
        )
        Button(onClick = {
            ctx.startService(
                Intent(ctx, GloveService::class.java)
                    .setAction(GloveService.ACTION_SIM)
                    .putExtra("text", word)
            )
        }) { Text("Simular") }
    }
}
