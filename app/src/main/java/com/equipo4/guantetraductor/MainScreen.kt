package com.equipo4.guantetraductor

import android.Manifest
import android.content.pm.PackageManager
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val timeFormat = SimpleDateFormat("HH:mm", Locale.getDefault())

// =====================================================================
// Pantalla principal
// =====================================================================

@Composable
fun MainScreen(onSettings: () -> Unit, onShow: () -> Unit) {
    val ctx = LocalContext.current
    val running by GloveState.running.collectAsState()
    val connected by GloveState.connected.collectAsState()
    val status by GloveState.status.collectAsState()
    val battery by GloveState.battery.collectAsState()
    val speaking by GloveState.speaking.collectAsState()
    val talking by GloveState.talking.collectAsState()
    val listening by GloveState.listening.collectAsState()
    val partial by GloveState.partial.collectAsState()
    val currentWord by GloveState.currentWord.collectAsState()
    val messages by GloveState.messages.collectAsState()
    val log by GloveState.logLines.collectAsState()
    val phrases by GloveSettings.phrases.collectAsState()
    val emergencyText by GloveSettings.emergencyText.collectAsState()
    val emergencyContact by GloveSettings.emergencyContact.collectAsState()
    val debug by GloveSettings.debugMode.collectAsState()
    val bubbleOn by GloveSettings.bubbleEnabled.collectAsState()

    var confirmEmergency by remember { mutableStateOf(false) }
    var showWrite by remember { mutableStateOf(false) }
    var writeText by remember { mutableStateOf("") }
    var testInput by remember { mutableStateOf("") }
    val chatState = rememberLazyListState()
    val logState = rememberLazyListState()

    // ---- Permisos y acciones ----
    val permLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        if (hasBlePermissions(ctx)) startGlove(ctx)
        else GloveState.status.value = "Falta permiso: Dispositivos cercanos"
    }

    val micLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) setListening(ctx, true) else GloveState.log("Permiso de micrófono denegado")
    }

    fun startService() {
        if (hasBlePermissions(ctx)) startGlove(ctx) else permLauncher.launch(neededPermissions())
    }

    fun toggleListening() {
        if (listening) {
            setListening(ctx, false)
        } else if (hasMicPermission(ctx)) {
            setListening(ctx, true)
        } else {
            micLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    fun toggleBubble() {
        if (!bubbleOn && !canDrawOverlays(ctx)) openOverlaySettings(ctx)
        GloveSettings.setBubbleEnabled(!bubbleOn)
    }

    fun doEmergency() {
        sendToService(ctx, GloveService.ACTION_SPEAK, emergencyText, emergency = true)
        val numbers = emergencyContact.split(",").map { it.trim() }.filter { it.isNotEmpty() }
        if (numbers.isNotEmpty()) {
            val ok = numbers.count { AlertKit.sendEmergencySms(ctx, it, emergencyText) }
            Toast.makeText(
                ctx,
                when {
                    ok == numbers.size && ok == 1 -> "Mensaje de emergencia enviado a ${numbers[0]}"
                    ok == numbers.size -> "Mensaje de emergencia enviado a $ok contactos"
                    ok == 0 -> "No se pudo enviar el SMS (revisa los permisos)"
                    else -> "Enviado a $ok de ${numbers.size} contactos"
                },
                Toast.LENGTH_LONG
            ).show()
        }
    }

    val smsLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { doEmergency() }

    fun confirmEmergencyNow() {
        val needSms = emergencyContact.isNotBlank() &&
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.SEND_SMS) !=
            PackageManager.PERMISSION_GRANTED
        if (needSms) {
            smsLauncher.launch(
                arrayOf(
                    Manifest.permission.SEND_SMS,
                    Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION
                )
            )
        } else {
            doEmergency()
        }
    }

    LaunchedEffect(messages.size) {
        if (messages.isNotEmpty()) chatState.animateScrollToItem(messages.size - 1)
    }
    LaunchedEffect(log.size) {
        if (log.isNotEmpty()) logState.animateScrollToItem(log.size - 1)
    }

    // ---- Texto grande: lo que está pasando ahora, con su origen ----
    val last = messages.lastOrNull()
    val bigLabel: String
    val bigText: String
    when {
        partial.isNotEmpty() -> { bigLabel = "🎤 Micrófono · escuchando…"; bigText = partial }
        currentWord.isNotEmpty() -> { bigLabel = "🧤 Guante · escribiendo…"; bigText = currentWord }
        talking -> { bigLabel = "🎙 Leyendo tus señas"; bigText = "…" }
        last != null -> {
            bigLabel = sourceLabel(last.source) + if (last.fromUser && speaking) " · hablando…" else ""
            bigText = last.text
        }
        else -> { bigLabel = "Listo"; bigText = "Esperando señas…" }
    }

    Column(
        Modifier
            .fillMaxSize()
            .systemBarsPadding()
            .imePadding()
            .padding(horizontal = 14.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // ---- Encabezado ----
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Guante Traductor", fontSize = 22.sp, fontWeight = FontWeight.Bold)
                StatusLine(running, connected, status, battery)
            }
            IconButton(
                onClick = onSettings,
                modifier = Modifier.semantics { contentDescription = "Ajustes" }
            ) { Text("⚙", fontSize = 26.sp) }
        }

        // ---- Controles ----
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (!running) {
                Button(
                    onClick = { startService() },
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                    shape = RoundedCornerShape(16.dp)
                ) { Text("▶  Iniciar guante", fontWeight = FontWeight.SemiBold) }
            } else {
                OutlinedButton(
                    onClick = { sendToService(ctx, GloveService.ACTION_STOP) },
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                    shape = RoundedCornerShape(16.dp)
                ) { Text("■  Detener") }
                if (!connected) {
                    OutlinedButton(
                        onClick = { sendToService(ctx, GloveService.ACTION_RESCAN) },
                        modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                        shape = RoundedCornerShape(16.dp)
                    ) { Text("⟳  Buscar") }
                }
            }
            ToggleChip("🔲 Burbuja", bubbleOn) { toggleBubble() }
        }

        // ---- Texto grande ----
        HeroCard(bigLabel, bigText, speaking, onShow)

        // ---- Modo hablar: empieza y termina la lectura de señas sin desconectar el guante ----
        TalkButton()

        // ---- Conversación ----
        Box(Modifier.weight(1f).fillMaxWidth()) {
            if (messages.isEmpty()) {
                Column(
                    Modifier.align(Alignment.Center),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text("🤟", fontSize = 48.sp)
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "Aquí aparecerá la conversación",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center
                    )
                }
            } else {
                LazyColumn(
                    state = chatState,
                    modifier = Modifier.fillMaxSize(),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    items(messages) { m -> Bubble(m) }
                }
            }
        }

        // ---- Frases rápidas ----
        if (phrases.isNotEmpty()) {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(phrases) { p ->
                    PhraseChip(p) { sendToService(ctx, GloveService.ACTION_SPEAK, p, source = Source.PHRASE) }
                }
            }
        }

        // ---- Acciones ----
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ActionButton(
                "✋", "Cancelar",
                MaterialTheme.colorScheme.errorContainer, MaterialTheme.colorScheme.onErrorContainer,
                Modifier.weight(1f)
            ) { sendToService(ctx, GloveService.ACTION_CANCEL) }

            ActionButton(
                "🎤", if (listening) "Parar" else "Escuchar",
                if (listening) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.secondaryContainer,
                if (listening) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSecondaryContainer,
                Modifier.weight(1f)
            ) { toggleListening() }

            ActionButton(
                "⌨", "Escribir",
                MaterialTheme.colorScheme.secondaryContainer, MaterialTheme.colorScheme.onSecondaryContainer,
                Modifier.weight(1f)
            ) { showWrite = true }

            ActionButton(
                "🚨", "Emergencia",
                Color(0xFFDC2626), Color.White,
                Modifier.weight(1f)
            ) { confirmEmergency = true }
        }

        // ---- Modo debug: terminal, simulador de mensajes y simulador de guante ----
        if (debug) {
            LazyColumn(
                state = logState,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(150.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color.Black)
                    .padding(8.dp)
            ) {
                items(log) { line ->
                    Text(
                        "> $line",
                        color = Color(0xFF00E676),
                        fontFamily = FontFamily.Monospace,
                        fontSize = 12.sp
                    )
                }
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = testInput,
                    onValueChange = { testInput = it },
                    modifier = Modifier.weight(1f),
                    label = { Text("Simular mensaje de la ESP32") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                    keyboardActions = KeyboardActions(onSend = {
                        val t = testInput.trim()
                        if (t.isNotEmpty()) {
                            sendToService(ctx, GloveService.ACTION_TEST, t)
                            testInput = ""
                        }
                    })
                )
                Button(onClick = {
                    val t = testInput.trim()
                    if (t.isNotEmpty()) {
                        sendToService(ctx, GloveService.ACTION_TEST, t)
                        testInput = ""
                    }
                }) { Text("Enviar") }
            }
            SimulatorRow()
        }
    }

    // ---- Diálogo: emergencia ----
    if (confirmEmergency) {
        AlertDialog(
            onDismissRequest = { confirmEmergency = false },
            title = { Text("¿Enviar alerta de emergencia?") },
            text = {
                val extra = if (emergencyContact.isNotBlank())
                    "\n\nTambién se enviará un SMS con tu ubicación a $emergencyContact."
                else ""
                Text("Se dirá en voz alta, con el volumen al máximo:\n\"$emergencyText\"$extra")
            },
            confirmButton = {
                Button(
                    onClick = {
                        confirmEmergency = false
                        confirmEmergencyNow()
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFDC2626), contentColor = Color.White)
                ) { Text("Sí, enviar") }
            },
            dismissButton = {
                TextButton(onClick = { confirmEmergency = false }) { Text("Cancelar") }
            }
        )
    }

    // ---- Diálogo: escribir ----
    if (showWrite) {
        AlertDialog(
            onDismissRequest = { showWrite = false },
            title = { Text("Escribir") },
            text = {
                OutlinedTextField(
                    value = writeText,
                    onValueChange = { writeText = it },
                    label = { Text("Escribe aquí") },
                    modifier = Modifier.fillMaxWidth(),
                    minLines = 2
                )
            },
            confirmButton = {
                Column(
                    horizontalAlignment = Alignment.End,
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Button(onClick = {
                        val t = writeText.trim()
                        if (t.isNotEmpty()) sendToService(ctx, GloveService.ACTION_SPEAK, t, source = Source.TYPED)
                        writeText = ""
                        showWrite = false
                    }) { Text("🔊 Decir en voz alta") }
                    OutlinedButton(onClick = {
                        val t = writeText.trim()
                        if (t.isNotEmpty()) {
                            GloveState.addMessage(t, false, Source.TYPED)
                            AlertKit.haptic(Haptic.RECEIVED)
                        }
                        writeText = ""
                        showWrite = false
                    }) { Text("💬 Guardar como respuesta") }
                }
            },
            dismissButton = {
                TextButton(onClick = { showWrite = false }) { Text("Cancelar") }
            }
        )
    }
}

// =====================================================================
// Componentes
// =====================================================================

@Composable
private fun StatusLine(running: Boolean, connected: Boolean, status: String, battery: Int) {
    // El estado se distingue por símbolo y texto, no solo por color
    val symbol: String
    val color: Color
    when {
        connected -> { symbol = "✓"; color = Color(0xFF16A34A) }
        running -> { symbol = "…"; color = Color(0xFFD97706) }
        else -> { symbol = "■"; color = Color(0xFF6B7280) }
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(symbol, color = color, fontWeight = FontWeight.Bold, fontSize = 15.sp)
        Spacer(Modifier.width(6.dp))
        Text(
            status,
            fontSize = 14.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false)
        )
        if (connected && battery >= 0) {
            Spacer(Modifier.width(10.dp))
            val low = battery <= 20
            Text(
                (if (low) "⚠ " else "") + "🔋 $battery%",
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                color = if (low) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun heroStyle(): Pair<Brush, Color> {
    val hc by GloveSettings.highContrast.collectAsState()
    val dark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    return when {
        hc -> Brush.linearGradient(listOf(Color(0xFFFFEB3B), Color(0xFFFFEB3B))) to Color.Black
        dark -> Brush.linearGradient(listOf(Color(0xFF3730A3), Color(0xFF0F766E))) to Color.White
        else -> Brush.linearGradient(listOf(Color(0xFF4338CA), Color(0xFF0D9488))) to Color.White
    }
}

@Composable
private fun HeroCard(label: String, text: String, speaking: Boolean, onClick: () -> Unit) {
    val (brush, textColor) = heroStyle()
    Box(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(24.dp))
            .background(brush)
            .clickable(role = Role.Button, onClickLabel = "Mostrar en pantalla completa", onClick = onClick)
            .padding(18.dp)
    ) {
        Column {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    label,
                    color = textColor.copy(alpha = 0.85f),
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f)
                )
                if (speaking) SpeakingWave(textColor)
            }
            Spacer(Modifier.height(6.dp))
            Text(
                text,
                color = textColor,
                fontSize = 34.sp,
                fontWeight = FontWeight.Bold,
                lineHeight = 40.sp,
                maxLines = 4,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(Modifier.height(8.dp))
            Text(
                "Toca para ver en pantalla completa",
                color = textColor.copy(alpha = 0.7f),
                fontSize = 11.sp
            )
        }
    }
}

@Composable
fun SpeakingWave(color: Color) {
    val t = rememberInfiniteTransition(label = "wave")
    Row(
        horizontalArrangement = Arrangement.spacedBy(3.dp),
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.height(24.dp)
    ) {
        for (i in 0 until 5) {
            val h by t.animateFloat(
                initialValue = 6f,
                targetValue = 22f,
                animationSpec = infiniteRepeatable(
                    animation = tween(durationMillis = 400 + i * 90, easing = LinearEasing),
                    repeatMode = RepeatMode.Reverse
                ),
                label = "bar$i"
            )
            Box(
                Modifier
                    .width(4.dp)
                    .height(h.dp)
                    .background(color, RoundedCornerShape(2.dp))
            )
        }
    }
}

@Composable
fun Bubble(m: ChatMessage) {
    val mine = m.fromUser
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = if (mine) Arrangement.End else Arrangement.Start
    ) {
        Surface(
            color = if (mine) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant,
            contentColor = if (mine) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
            shape = RoundedCornerShape(
                topStart = 18.dp, topEnd = 18.dp,
                bottomStart = if (mine) 18.dp else 4.dp,
                bottomEnd = if (mine) 4.dp else 18.dp
            ),
            modifier = Modifier.widthIn(max = 300.dp)
        ) {
            Column(Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
                // Indica quién lo dijo: guante, micrófono, escrito, frase rápida...
                Text(
                    sourceLabel(m.source),
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold
                )
                Text(m.text, fontSize = 22.sp)
                Text(timeFormat.format(Date(m.time)), fontSize = 11.sp)
            }
        }
    }
}

@Composable
fun ToggleChip(label: String, selected: Boolean, onClick: () -> Unit) {
    val bg = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant
    val fg = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant
    Surface(
        color = bg,
        contentColor = fg,
        shape = RoundedCornerShape(24.dp),
        modifier = Modifier
            .heightIn(min = 48.dp)
            .clickable(role = Role.Switch, onClick = onClick)
    ) {
        Box(Modifier.padding(horizontal = 14.dp), contentAlignment = Alignment.Center) {
            Text(
                (if (selected) "✓ " else "") + label,
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium
            )
        }
    }
}

@Composable
private fun PhraseChip(text: String, onClick: () -> Unit) {
    Surface(
        color = MaterialTheme.colorScheme.surface,
        contentColor = MaterialTheme.colorScheme.onSurface,
        shape = RoundedCornerShape(16.dp),
        tonalElevation = 2.dp,
        shadowElevation = 1.dp,
        modifier = Modifier
            .heightIn(min = 48.dp)
            .clickable(role = Role.Button, onClick = onClick)
    ) {
        Box(Modifier.padding(horizontal = 16.dp), contentAlignment = Alignment.Center) {
            Text(text, fontSize = 16.sp, fontWeight = FontWeight.Medium)
        }
    }
}

@Composable
fun ActionButton(
    emoji: String,
    label: String,
    container: Color,
    content: Color,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Button(
        onClick = onClick,
        modifier = modifier.height(72.dp),
        colors = ButtonDefaults.buttonColors(containerColor = container, contentColor = content),
        contentPadding = PaddingValues(4.dp),
        shape = RoundedCornerShape(18.dp)
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(emoji, fontSize = 22.sp)
            Text(label, fontSize = 11.sp, textAlign = TextAlign.Center, maxLines = 2)
        }
    }
}
