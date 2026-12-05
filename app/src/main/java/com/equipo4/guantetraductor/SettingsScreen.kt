package com.equipo4.guantetraductor

import android.speech.tts.TextToSpeech
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale

/** name vacío = voz automática. */
private data class VoiceOption(val name: String, val label: String)

@Composable
fun SettingsScreen(onBack: () -> Unit, onCalibrate: () -> Unit) {
    val ctx = LocalContext.current

    val rate by GloveSettings.rate.collectAsState()
    val pitch by GloveSettings.pitch.collectAsState()
    val volume by GloveSettings.volume.collectAsState()
    val forceSpeaker by GloveSettings.forceSpeaker.collectAsState()
    val voiceName by GloveSettings.voiceName.collectAsState()
    val fontScale by GloveSettings.fontScale.collectAsState()
    val highContrast by GloveSettings.highContrast.collectAsState()
    val themeMode by GloveSettings.themeMode.collectAsState()
    val bubbleOn by GloveSettings.bubbleEnabled.collectAsState()
    val bubbleScale by GloveSettings.bubbleScale.collectAsState()
    val vibration by GloveSettings.vibration.collectAsState()
    val vibStrength by GloveSettings.vibrationStrength.collectAsState()
    val flash by GloveSettings.flashAlerts.collectAsState()
    val deviceName by GloveSettings.deviceName.collectAsState()
    val guard by GloveSettings.repeatGuardMs.collectAsState()
    val bootStart by GloveSettings.bootStart.collectAsState()
    val debug by GloveSettings.debugMode.collectAsState()
    val phrases by GloveSettings.phrases.collectAsState()
    val emergencyText by GloveSettings.emergencyText.collectAsState()
    val emergencyContact by GloveSettings.emergencyContact.collectAsState()
    val saveHistory by GloveSettings.saveHistory.collectAsState()
    val tick by GloveState.resumeTick.collectAsState()   // refresca permisos al volver de Ajustes del sistema

    var nameField by remember { mutableStateOf(deviceName) }
    var newPhrase by remember { mutableStateOf("") }
    var confirmClear by remember { mutableStateOf(false) }
    var voices by remember { mutableStateOf<List<VoiceOption>>(emptyList()) }

    // Voces en español disponibles en el teléfono
    DisposableEffect(Unit) {
        var engine: TextToSpeech? = null
        engine = TextToSpeech(ctx) { st ->
            if (st == TextToSpeech.SUCCESS) {
                voices = try {
                    val es = Locale("es")
                    engine?.voices
                        ?.filter { it.locale.language == "es" }
                        ?.sortedWith(compareBy({ it.locale.country }, { it.name }))
                        ?.mapIndexed { i, v ->
                            val place = v.locale.getDisplayCountry(es)
                                .ifBlank { v.locale.getDisplayLanguage(es) }
                            VoiceOption(v.name, "Voz ${i + 1} · $place")
                        } ?: emptyList()
                } catch (e: Exception) {
                    emptyList()
                }
            }
        }
        onDispose { engine?.shutdown() }
    }
    val voiceOptions = remember(voices) { listOf(VoiceOption("", "Automática")) + voices }

    Column(
        Modifier
            .fillMaxSize()
            .systemBarsPadding()
            .imePadding()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onBack) { Text("← Volver") }
            Text("Ajustes", fontSize = 24.sp, fontWeight = FontWeight.Bold)
        }

        // ---------------- Guante ----------------
        SettingsCard("🧤 Guante") {
            Button(
                onClick = onCalibrate,
                modifier = Modifier.fillMaxWidth().heightIn(min = 68.dp),
                shape = RoundedCornerShape(20.dp)
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("🎯  Calibrar sensores y señas", fontSize = 19.sp, fontWeight = FontWeight.Bold)
                    Text("Enseña tus propias señas al guante", fontSize = 12.sp)
                }
            }
            OutlinedTextField(
                value = nameField,
                onValueChange = { nameField = it },
                label = { Text("Nombre Bluetooth del guante") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            Button(onClick = {
                GloveSettings.setDeviceName(nameField.trim())
                sendToService(ctx, GloveService.ACTION_RESCAN)
            }) { Text("Guardar y buscar de nuevo") }
            Text(
                "Si el nombre no coincide, la app también busca por el servicio del guante.",
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            SliderSetting(
                "Ignorar repeticiones", "$guard ms",
                guard.toFloat(), 0f..2000f
            ) { GloveSettings.setRepeatGuardMs(it.toInt()) }
            Text(
                "Evita que la misma seña se diga muchas veces seguidas. Pon 0 para desactivar.",
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            SwitchSetting("Iniciar al encender el teléfono", bootStart) { GloveSettings.setBootStart(it) }
        }

        // ---------------- Voz ----------------
        SettingsCard("🔊 Voz y volumen") {
            SliderSetting("Velocidad", "%.1f".format(rate), rate, 0.5f..2f) { GloveSettings.setRate(it) }
            SliderSetting("Tono", "%.1f".format(pitch), pitch, 0.5f..2f) { GloveSettings.setPitch(it) }
            SliderSetting("Volumen de la voz", "${(volume * 100).toInt()}%", volume, 0.1f..1f) {
                GloveSettings.setVolume(it)
            }
            SwitchSetting("Forzar bocina del teléfono", forceSpeaker) { GloveSettings.setForceSpeaker(it) }
            Text(
                "Fuerza la salida por la bocina del teléfono aunque haya otros dispositivos de audio conectados, y sube su volumen al máximo.",
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Text("Voz", fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 6.dp))
            VoicePicker(voiceOptions, voiceName) { opt ->
                GloveSettings.setVoiceName(opt.name)
                // Suena como prueba, pero NO se guarda en el chat
                sendToService(ctx, GloveService.ACTION_SPEAK, "Hola, así suena esta voz", preview = true)
            }
            Button(onClick = {
                sendToService(ctx, GloveService.ACTION_SPEAK, "Hola, así suena mi voz", preview = true)
            }) { Text("Probar voz") }
        }

        // ---------------- Burbuja flotante ----------------
        SettingsCard("🔲 Burbuja flotante") {
            val granted = remember(tick) { canDrawOverlays(ctx) }
            SwitchSetting("Mostrar burbuja sobre otras apps", bubbleOn) { on ->
                if (on && !canDrawOverlays(ctx)) openOverlaySettings(ctx)
                GloveSettings.setBubbleEnabled(on)
            }
            Text(
                if (granted) "✓ Permiso concedido" else "✗ Falta el permiso «Mostrar sobre otras apps»",
                fontSize = 14.sp
            )
            if (!granted) {
                Button(onClick = { openOverlaySettings(ctx) }) { Text("Dar permiso") }
            }
            SliderSetting("Tamaño de la burbuja", "%.1fx".format(bubbleScale), bubbleScale, 0.7f..1.6f) {
                GloveSettings.setBubbleScale(it)
            }
            Text(
                "Cuando estés en otra app, aparece un cuadro flotante con lo que se está diciendo y quién lo dijo (🧤 Guante o 🎤 Micrófono). Arrástralo para moverlo, tócalo para volver a la app y usa la ✕ para ocultarlo hasta el siguiente mensaje.",
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        // ---------------- Alertas ----------------
        SettingsCard("📳 Alertas") {
            SwitchSetting("Vibración", vibration) { GloveSettings.setVibration(it) }
            SliderSetting("Intensidad", "${(vibStrength * 100).toInt()}%", vibStrength, 0.2f..1f) {
                GloveSettings.setVibrationStrength(it)
            }
            OutlinedButton(onClick = { AlertKit.haptic(Haptic.TEST, force = true) }) { Text("Probar vibración") }
            SwitchSetting("Flash de la cámara en alertas", flash) { GloveSettings.setFlashAlerts(it) }
            OutlinedButton(onClick = { AlertKit.flash(2, force = true) }) { Text("Probar flash") }
            Text(
                "Cada evento vibra distinto: letra (1 corta), palabra (2 cortas), conectado (2 medias), desconectado (2 largas), pila baja (3), alguien te habló (media y corta).",
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        // ---------------- Pantalla ----------------
        SettingsCard("🎨 Pantalla") {
            SliderSetting("Tamaño de letra", "%.1fx".format(fontScale), fontScale, 1f..2f) {
                GloveSettings.setFontScale(it)
            }
            SwitchSetting("Alto contraste", highContrast) { GloveSettings.setHighContrast(it) }
            Text("Tema", fontWeight = FontWeight.SemiBold)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ToggleChip("Auto", themeMode == 0) { GloveSettings.setThemeMode(0) }
                ToggleChip("Claro", themeMode == 1) { GloveSettings.setThemeMode(1) }
                ToggleChip("Oscuro", themeMode == 2) { GloveSettings.setThemeMode(2) }
            }
        }

        // ---------------- Frases rápidas ----------------
        SettingsCard("💬 Frases rápidas") {
            phrases.forEach { p ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(p, modifier = Modifier.weight(1f), fontSize = 16.sp)
                    TextButton(onClick = { GloveSettings.setPhrases(phrases - p) }) { Text("✕ Quitar") }
                }
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = newPhrase,
                    onValueChange = { newPhrase = it },
                    modifier = Modifier.weight(1f),
                    label = { Text("Nueva frase") },
                    singleLine = true
                )
                Button(onClick = {
                    val t = newPhrase.trim()
                    if (t.isNotEmpty()) {
                        GloveSettings.setPhrases(phrases + t)
                        newPhrase = ""
                    }
                }) { Text("Agregar") }
            }
        }

        // ---------------- Emergencia ----------------
        SettingsCard("🚨 Emergencia") {
            OutlinedTextField(
                value = emergencyText,
                onValueChange = { GloveSettings.setEmergencyText(it) },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("Mensaje de emergencia") }
            )
            val contacts = emergencyContact.split(",").map { it.trim() }.filter { it.isNotEmpty() }
            var newNumber by remember { mutableStateOf("") }
            Text("Contactos de confianza (${contacts.size} de 5)", fontWeight = FontWeight.SemiBold)
            contacts.forEach { number ->
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("📞  $number", fontSize = 16.sp)
                    TextButton(onClick = {
                        GloveSettings.setEmergencyContact((contacts - number).joinToString(","))
                    }) { Text("Quitar") }
                }
            }
            if (contacts.size < 5) {
                OutlinedTextField(
                    value = newNumber,
                    onValueChange = { newNumber = it.filter { c -> c.isDigit() || c == '+' || c == ' ' } },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Agregar número de teléfono") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone)
                )
                OutlinedButton(
                    onClick = {
                        val n = newNumber.trim()
                        if (n.length >= 7 && n !in contacts) {
                            GloveSettings.setEmergencyContact((contacts + n).joinToString(","))
                            newNumber = ""
                        }
                    },
                    enabled = newNumber.trim().length >= 7,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                ) { Text("＋ Agregar contacto") }
            }
            Text(
                "Al activar la emergencia se manda un SMS con tu ubicación a todos los contactos. La app pedirá permiso la primera vez.",
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        // ---------------- Privacidad ----------------
        SettingsCard("🔒 Privacidad") {
            SwitchSetting("Guardar historial de conversaciones", saveHistory) {
                GloveSettings.setSaveHistory(it)
            }
            OutlinedButton(onClick = { confirmClear = true }) { Text("Borrar historial ahora") }
            Text(
                "El historial se queda solo en este teléfono, nunca se sube a ningún lado.",
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        // ---------------- Sistema ----------------
        SettingsCard("⚙ Sistema") {
            val ignoring = remember(tick) { isIgnoringBattery(ctx) }
            Text(
                if (ignoring) "✓ La app puede funcionar en segundo plano sin restricciones"
                else "✗ El sistema podría cerrar la app con la pantalla apagada",
                fontSize = 14.sp
            )
            Button(onClick = { openBatterySettings(ctx) }) { Text("Permitir en segundo plano (batería)") }
            SwitchSetting("Modo debug (terminal y simulador)", debug) { GloveSettings.setDebugMode(it) }
        }

        Spacer(Modifier.height(24.dp))
    }

    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text("¿Borrar el historial?") },
            text = { Text("Se eliminarán todos los mensajes guardados.") },
            confirmButton = {
                Button(onClick = {
                    GloveState.clearMessages()
                    confirmClear = false
                }) { Text("Borrar") }
            },
            dismissButton = {
                TextButton(onClick = { confirmClear = false }) { Text("Cancelar") }
            }
        )
    }
}

// =====================================================================
// Selector de voz: ‹ Voz 3 · México ›  (como cambiar de canción)
// =====================================================================

@Composable
private fun VoicePicker(
    options: List<VoiceOption>,
    selectedName: String,
    onSelect: (VoiceOption) -> Unit
) {
    var showList by remember { mutableStateOf(false) }
    val index = options.indexOfFirst { it.name == selectedName }.coerceAtLeast(0)
    val current = options[index]

    fun move(delta: Int) {
        val n = options.size
        onSelect(options[(index + delta + n) % n])
    }

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        OutlinedButton(
            onClick = { move(-1) },
            modifier = Modifier.size(52.dp),
            contentPadding = PaddingValues(0.dp),
            shape = RoundedCornerShape(14.dp)
        ) { Text("‹", fontSize = 28.sp) }

        Surface(
            color = MaterialTheme.colorScheme.surfaceVariant,
            contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
            shape = RoundedCornerShape(16.dp),
            modifier = Modifier
                .weight(1f)
                .heightIn(min = 52.dp)
                .clickable { showList = true }
        ) {
            Column(
                Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                Text(
                    current.label,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 16.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    "${index + 1} de ${options.size} · toca para ver la lista",
                    fontSize = 11.sp
                )
            }
        }

        OutlinedButton(
            onClick = { move(1) },
            modifier = Modifier.size(52.dp),
            contentPadding = PaddingValues(0.dp),
            shape = RoundedCornerShape(14.dp)
        ) { Text("›", fontSize = 28.sp) }
    }

    if (showList) {
        AlertDialog(
            onDismissRequest = { showList = false },
            title = { Text("Elegir voz") },
            text = {
                LazyColumn(Modifier.heightIn(max = 380.dp)) {
                    itemsIndexed(options) { i, opt ->
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .heightIn(min = 52.dp)
                                .clickable { onSelect(opt) },
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            RadioButton(selected = i == index, onClick = { onSelect(opt) })
                            Column {
                                Text(opt.label, fontSize = 16.sp)
                                if (opt.name.isNotEmpty()) {
                                    Text(
                                        opt.name,
                                        fontSize = 11.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showList = false }) { Text("Cerrar") }
            }
        )
    }
}

// =====================================================================
// Componentes de ajustes
// =====================================================================

@Composable
private fun SettingsCard(title: String, content: @Composable ColumnScope.() -> Unit) {
    Card(
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                title,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.primary,
                fontWeight = FontWeight.Bold
            )
            content()
        }
    }
}

@Composable
private fun SliderSetting(
    label: String,
    valueText: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    onChange: (Float) -> Unit
) {
    Column {
        Text("$label: $valueText", fontSize = 16.sp)
        Slider(value = value, onValueChange = onChange, valueRange = range)
    }
}

@Composable
private fun SwitchSetting(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(label, modifier = Modifier.weight(1f), fontSize = 16.sp)
        Switch(checked = checked, onCheckedChange = onChange)
    }
}
