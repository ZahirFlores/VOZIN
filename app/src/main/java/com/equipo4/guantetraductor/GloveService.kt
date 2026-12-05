package com.equipo4.guantetraductor

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.bluetooth.*
import android.bluetooth.le.*
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.ParcelUuid
import android.os.SystemClock
import android.provider.Settings
import android.speech.tts.TextToSpeech
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import java.util.Locale
import java.util.UUID

/** Quién dijo cada mensaje. */
object Source {
    const val GLOVE = "glove"          // lo señó el usuario con el guante
    const val MIC = "mic"              // lo dijo la otra persona (micrófono)
    const val TYPED = "typed"          // alguien lo escribió en el teléfono
    const val PHRASE = "phrase"        // frase rápida
    const val EMERGENCY = "emergency"  // alerta de emergencia
}

fun sourceLabel(src: String): String = when (src) {
    Source.GLOVE -> "🧤 Guante"
    Source.MIC -> "🎤 Micrófono"
    Source.TYPED -> "⌨ Escrito"
    Source.PHRASE -> "💬 Frase rápida"
    Source.EMERGENCY -> "🚨 Emergencia"
    else -> "Guante Traductor"
}

/** Un mensaje del chat. fromUser = true: lo dijo el teléfono por el usuario; false: lo dijo otra persona. */
data class ChatMessage(
    val text: String,
    val fromUser: Boolean,
    val time: Long = System.currentTimeMillis(),
    val source: String = Source.GLOVE
)

/** Estado compartido que la UI y la burbuja observan. */
object GloveState {
    val running = MutableStateFlow(false)
    val connected = MutableStateFlow(false)
    val status = MutableStateFlow("Detenido")
    val currentWord = MutableStateFlow("")
    val speaking = MutableStateFlow(false)
    val talking = MutableStateFlow(false)          // modo "hablar" activo (botón del guante o de la app)
    val battery = MutableStateFlow(-1)             // -1 = desconocida
    val listening = MutableStateFlow(false)        // micrófono activo
    val partial = MutableStateFlow("")             // lo que se está escuchando ahora
    val appInForeground = MutableStateFlow(false)  // la app está visible
    val resumeTick = MutableStateFlow(0)           // se incrementa al volver a la app
    val messages = MutableStateFlow<List<ChatMessage>>(emptyList())
    val logLines = MutableStateFlow<List<String>>(emptyList())

    fun log(msg: String) {
        logLines.value = (logLines.value + msg).takeLast(200)
    }

    fun addMessage(
        text: String,
        fromUser: Boolean,
        source: String = if (fromUser) Source.GLOVE else Source.MIC
    ) {
        messages.value = (messages.value + ChatMessage(text, fromUser, System.currentTimeMillis(), source))
            .takeLast(200)
        GloveSettings.persistHistory(messages.value)
    }

    fun clearMessages() {
        messages.value = emptyList()
        GloveSettings.persistHistory(emptyList())
    }
}

@SuppressLint("MissingPermission")
class GloveService : Service() {

    companion object {
        const val ACTION_START = "start"
        const val ACTION_STOP = "stop"
        const val ACTION_CANCEL = "cancel"
        const val ACTION_RESCAN = "rescan"
        const val ACTION_LISTEN = "listen"  // extra "on": true/false
        const val ACTION_TALK = "talk"      // extra "on": true/false (modo hablar)
        const val ACTION_SIM = "sim"        // extra "text": palabra a simular
        const val ACTION_TEST = "test"      // simula un mensaje de texto de la ESP32
        const val ACTION_SPEAK = "speak"    // extras: text, emergency, preview, source
        const val CMD_CORRECT = "CORRECT"   // corrige la siguiente palabra
        const val CMD_BATTERY = "BAT:"      // ej. BAT:85

        private const val CHANNEL_ID = "glove_channel"
        private const val ALERT_CHANNEL_ID = "glove_alerts"
        private const val NOTIF_ID = 1
        private const val ALERT_DISCONNECT_ID = 2
        private const val ALERT_BATTERY_ID = 3

        private val BATTERY_SERVICE: UUID = UUID.fromString("0000180f-0000-1000-8000-00805f9b34fb")
        private val BATTERY_CHAR: UUID = UUID.fromString("00002a19-0000-1000-8000-00805f9b34fb")
        private val IGNORED_SERVICES = setOf(
            UUID.fromString("00001800-0000-1000-8000-00805f9b34fb"),
            UUID.fromString("00001801-0000-1000-8000-00805f9b34fb"),
            BATTERY_SERVICE
        )
    }

    private data class Pending(
        val text: String,
        val emergency: Boolean,
        val preview: Boolean,
        val source: String
    )

    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private val pendingSpeech = mutableListOf<Pending>()
    private var correctNext = false
    private var lastSpeechEnd = 0L

    private var gatt: BluetoothGatt? = null
    private var scanner: BluetoothLeScanner? = null
    private var scanning = false
    private val pendingSubs = ArrayDeque<BluetoothGattCharacteristic>()
    private var batteryChar: BluetoothGattCharacteristic? = null
    private var cmdChar: BluetoothGattCharacteristic? = null

    private val handler = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val buffer = StringBuilder()
    private val rxBuffer = StringBuilder()

    private var lastMsg = ""
    private var lastMsgTime = 0L
    private var warned20 = false
    private var warned10 = false
    private var baseStatus = "Detenido"

    private lateinit var audioManager: AudioManager
    private var voiceInput: VoiceInput? = null
    private var bubble: OverlayBubble? = null
    private var bubbleDismissed = false

    private val nm by lazy { getSystemService(NotificationManager::class.java) }

    // ------------------------------------------------------------------
    // Ciclo de vida
    // ------------------------------------------------------------------

    override fun onCreate() {
        super.onCreate()
        GloveSettings.init(this)
        GloveEngine.init(this)
        AlertKit.init(this)
        createChannels()
        audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager

        // El motor avisa cada letra confirmada y cuándo empieza y termina el modo "hablar"
        GloveEngine.onLetter = { letter -> handleMessage(letter) }
        GloveEngine.onTalkStart = {
            buffer.clear()
            GloveState.currentWord.value = ""
            AlertKit.haptic(Haptic.LETTER)
        }
        GloveEngine.onTalkEnd = { flushWord() }

        voiceInput = VoiceInput(this) { text -> handleHeard(text) }

        bubble = OverlayBubble(this).apply {
            onTap = {
                startActivity(
                    Intent(this@GloveService, MainActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                )
            }
            onClose = {
                bubbleDismissed = true
                refreshBubble()
            }
        }
        // Un mensaje nuevo vuelve a mostrar la burbuja si se había ocultado con la ✕
        scope.launch {
            GloveState.messages.collect {
                bubbleDismissed = false
                refreshBubble()
            }
        }
        watch(GloveSettings.bubbleEnabled)
        watch(GloveState.appInForeground)
        watch(GloveState.running)
        watch(GloveState.listening)
        watch(GloveState.partial)
        watch(GloveState.currentWord)

        tts = TextToSpeech(this) { status ->
            if (status == TextToSpeech.SUCCESS) {
                val r = tts?.setLanguage(Locale("es", "MX"))
                GloveState.log("Idioma TTS resultado: $r")
                tts?.setOnUtteranceProgressListener(object : android.speech.tts.UtteranceProgressListener() {
                    override fun onStart(id: String?) { GloveState.speaking.value = true }
                    override fun onDone(id: String?) {
                        lastSpeechEnd = SystemClock.elapsedRealtime()
                        GloveState.speaking.value = false
                    }
                    @Deprecated("Deprecated in Java")
                    override fun onError(id: String?) {
                        lastSpeechEnd = SystemClock.elapsedRealtime()
                        GloveState.speaking.value = false
                    }
                })
                ttsReady = true
                val waiting = pendingSpeech.toList()
                pendingSpeech.clear()
                waiting.forEach { speak(it.text, it.emergency, it.preview, it.source) }
            } else {
                GloveState.log("Error al iniciar TTS")
            }
        }
    }

    private fun <T> watch(flow: Flow<T>) {
        scope.launch { flow.collect { refreshBubble() } }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_CANCEL -> { cancelSpeech(); return START_STICKY }
            ACTION_TEST -> {
                intent?.getStringExtra("text")?.let { handleMessage(it) }
                return START_STICKY
            }
            ACTION_SPEAK -> {
                val text = intent?.getStringExtra("text")
                val emergency = intent?.getBooleanExtra("emergency", false) ?: false
                val preview = intent?.getBooleanExtra("preview", false) ?: false
                val source = intent?.getStringExtra("source") ?: Source.PHRASE
                if (!text.isNullOrBlank()) speak(text, emergency, preview, source)
                return START_STICKY
            }
            ACTION_TALK -> {
                val on = intent?.getBooleanExtra("on", true) ?: true
                val sent = GloveState.connected.value && cmdChar != null &&
                    writeCommand(if (on) "ACT:1" else "ACT:0")
                // Con guante conectado, él confirma en su siguiente paquete.
                // Sin guante, el modo hablar se activa aquí mismo (útil para pruebas).
                if (!sent) GloveEngine.setActive(on)
                return START_STICKY
            }
            ACTION_SIM -> {
                GloveEngine.simulateWord(intent?.getStringExtra("text") ?: "")
                return START_STICKY
            }
            ACTION_LISTEN -> {
                val on = intent?.getBooleanExtra("on", true) ?: true
                if (on) startListening() else stopListening()
                return START_STICKY
            }
            ACTION_RESCAN -> {
                if (GloveState.running.value) {
                    disconnectAll()
                    setStatus("Buscando guante...")
                    handler.postDelayed({ if (hasBlePermissions()) startScan() }, 500)
                }
                return START_STICKY
            }
            ACTION_STOP -> {
                disconnectAll()
                GloveState.running.value = false
                GloveState.status.value = "Detenido"
                if (GloveState.listening.value) {
                    // El micrófono sigue activo: el servicio se queda
                    try { refreshForeground() } catch (e: Exception) { }
                    return START_STICKY
                }
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
        }

        // Arranque normal del guante
        GloveState.running.value = true
        baseStatus = "Buscando guante..."
        try {
            refreshForeground()
        } catch (e: Exception) {
            GloveState.log("No se pudo iniciar en primer plano: ${e.message}")
            GloveState.running.value = false
            GloveState.status.value = "Falta permiso: Dispositivos cercanos"
            if (!GloveState.listening.value) stopSelf()
            return START_NOT_STICKY
        }
        if (hasBlePermissions()) startScan() else setStatus("Faltan permisos Bluetooth")
        return START_STICKY
    }

    override fun onDestroy() {
        disconnectAll()
        voiceInput?.stop()
        bubble?.hide()
        GloveEngine.onLetter = null
        GloveEngine.onTalkStart = null
        GloveEngine.onTalkEnd = null
        GloveState.running.value = false
        GloveState.listening.value = false
        GloveState.partial.value = ""
        handler.removeCallbacksAndMessages(null)
        scope.cancel()
        tts?.shutdown()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    // ------------------------------------------------------------------
    // Micrófono (la otra persona)
    // ------------------------------------------------------------------

    private fun hasMicPermission(): Boolean =
        checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    private fun startListening() {
        GloveState.listening.value = true
        try {
            refreshForeground()
        } catch (e: Exception) {
            GloveState.log("No se pudo activar el micrófono: ${e.message}")
            GloveState.listening.value = false
            if (!GloveState.running.value) stopSelf()
            return
        }
        val v = voiceInput
        if (!hasMicPermission() || v == null || !v.isAvailable()) {
            GloveState.log("Micrófono o reconocimiento de voz no disponible")
            stopListening()
            return
        }
        v.start()
    }

    private fun stopListening() {
        voiceInput?.stop()
        GloveState.listening.value = false
        if (GloveState.running.value) {
            try { refreshForeground() } catch (e: Exception) { }
        } else {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    /** Lo que escuchó el micrófono. Se ignora si es el eco de la voz del propio teléfono. */
    private fun handleHeard(text: String) {
        val now = SystemClock.elapsedRealtime()
        if (GloveState.speaking.value || now - lastSpeechEnd < 1500) {
            GloveState.log("Ignorado (eco de la propia voz): $text")
            return
        }
        GloveState.addMessage(text, false, Source.MIC)
        AlertKit.haptic(Haptic.RECEIVED)
    }

    // ------------------------------------------------------------------
    // Burbuja flotante
    // ------------------------------------------------------------------

    private fun refreshBubble() {
        val b = bubble ?: return
        val should = GloveSettings.bubbleEnabled.value &&
            !GloveState.appInForeground.value &&
            (GloveState.running.value || GloveState.listening.value) &&
            Settings.canDrawOverlays(this) &&
            !bubbleDismissed
        if (!should) {
            b.hide()
            return
        }
        val partial = GloveState.partial.value
        val word = GloveState.currentWord.value
        val last = GloveState.messages.value.lastOrNull()
        val label: String
        val text: String
        when {
            partial.isNotEmpty() -> { label = "🎤 Micrófono · escuchando"; text = partial }
            word.isNotEmpty() -> { label = "🧤 Guante · escribiendo"; text = word }
            last != null -> { label = sourceLabel(last.source); text = last.text }
            else -> { label = "Guante Traductor"; text = "Esperando…" }
        }
        b.show()
        b.update(label, text)
    }

    // ------------------------------------------------------------------
    // Notificaciones y primer plano
    // ------------------------------------------------------------------

    private fun createChannels() {
        val low = NotificationChannel(CHANNEL_ID, "Guante traductor", NotificationManager.IMPORTANCE_LOW)
        val alerts = NotificationChannel(ALERT_CHANNEL_ID, "Alertas del guante", NotificationManager.IMPORTANCE_HIGH)
        alerts.enableVibration(true)
        alerts.vibrationPattern = longArrayOf(0, 500, 200, 500)
        alerts.enableLights(true)
        nm.createNotificationChannel(low)
        nm.createNotificationChannel(alerts)
    }

    private fun openAppIntent(): PendingIntent = PendingIntent.getActivity(
        this, 0,
        Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE
    )

    private fun currentNotificationText(): String {
        val parts = mutableListOf<String>()
        if (GloveState.running.value) {
            val b = GloveState.battery.value
            parts += if (b >= 0 && GloveState.connected.value) "$baseStatus · Pila $b%" else baseStatus
        }
        if (GloveState.listening.value) parts += "🎤 Micrófono activo"
        return if (parts.isEmpty()) "Guante traductor" else parts.joinToString(" · ")
    }

    private fun buildNotification(text: String): Notification {
        val cancelIntent = PendingIntent.getService(
            this, 1, Intent(this, GloveService::class.java).setAction(ACTION_CANCEL),
            PendingIntent.FLAG_IMMUTABLE
        )
        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Guante traductor")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentIntent(openAppIntent())
            .addAction(android.R.drawable.ic_media_pause, "Cancelar habla", cancelIntent)
            .setOngoing(true)
        if (GloveState.listening.value) {
            val micOff = PendingIntent.getService(
                this, 2,
                Intent(this, GloveService::class.java).setAction(ACTION_LISTEN).putExtra("on", false),
                PendingIntent.FLAG_IMMUTABLE
            )
            builder.addAction(android.R.drawable.ic_btn_speak_now, "Parar micrófono", micOff)
        }
        return builder.build()
    }

    /** Pone o actualiza el servicio en primer plano con los tipos que correspondan. */
    private fun refreshForeground() {
        val n = buildNotification(currentNotificationText())
        if (Build.VERSION.SDK_INT >= 29) {
            var types = 0
            if (GloveState.running.value && hasBlePermissions()) {
                types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
            }
            if (Build.VERSION.SDK_INT >= 30 && GloveState.listening.value) {
                types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            }
            if (types == 0) throw IllegalStateException("Sin permisos para el servicio")
            startForeground(NOTIF_ID, n, types)
        } else {
            startForeground(NOTIF_ID, n)
        }
    }

    private fun pushNotification() {
        if (!GloveState.running.value && !GloveState.listening.value) return
        nm.notify(NOTIF_ID, buildNotification(currentNotificationText()))
    }

    private fun setStatus(text: String) {
        baseStatus = text
        GloveState.status.value = text
        GloveState.log("STATUS: $text")
        pushNotification()
    }

    private fun alert(id: Int, title: String, text: String) {
        val n = NotificationCompat.Builder(this, ALERT_CHANNEL_ID)
            .setContentTitle(title)
            .setContentText(text)
            .setSmallIcon(android.R.drawable.stat_sys_warning)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setContentIntent(openAppIntent())
            .setAutoCancel(true)
            .build()
        nm.notify(id, n)
    }

    // ------------------------------------------------------------------
    // Permisos
    // ------------------------------------------------------------------

    private fun hasBlePermissions(): Boolean {
        return if (Build.VERSION.SDK_INT >= 31) {
            checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED &&
                checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
        } else {
            checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        }
    }

    // ------------------------------------------------------------------
    // Escaneo
    // ------------------------------------------------------------------

    private val switchToLowPower = Runnable {
        if (scanning) {
            stopScan()
            startScan(lowPower = true)
        }
    }

    private fun startScan(lowPower: Boolean = false) {
        val adapter = (getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter
        if (adapter == null || !adapter.isEnabled) {
            setStatus("Bluetooth apagado")
            return
        }
        if (scanning) return
        scanner = adapter.bluetoothLeScanner

        // Filtros con lógica OR: por nombre, o por el servicio del guante
        val filters = mutableListOf<ScanFilter>()
        val name = GloveSettings.deviceName.value.trim()
        if (name.isNotEmpty()) filters.add(ScanFilter.Builder().setDeviceName(name).build())
        filters.add(ScanFilter.Builder().setServiceUuid(ParcelUuid(GloveConfig.SERVICE_UUID)).build())

        val settings = ScanSettings.Builder()
            .setScanMode(if (lowPower) ScanSettings.SCAN_MODE_LOW_POWER else ScanSettings.SCAN_MODE_LOW_LATENCY)
            .build()
        scanner?.startScan(filters, settings, scanCallback)
        scanning = true
        if (!lowPower) handler.postDelayed(switchToLowPower, 30_000)
        setStatus("Buscando guante...")
    }

    private fun stopScan() {
        handler.removeCallbacks(switchToLowPower)
        if (scanning) {
            try { scanner?.stopScan(scanCallback) } catch (e: Exception) { }
            scanning = false
        }
    }

    private val scanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            stopScan()
            GloveState.log("Encontrado: ${result.device.name ?: result.device.address}")
            connect(result.device)
        }

        override fun onScanFailed(errorCode: Int) {
            scanning = false
            GloveState.log("Falló el escaneo: $errorCode")
        }
    }

    // ------------------------------------------------------------------
    // Conexión GATT
    // ------------------------------------------------------------------

    private fun connect(device: BluetoothDevice) {
        setStatus("Conectando...")
        gatt = device.connectGatt(this, false, gattCallback, BluetoothDevice.TRANSPORT_LE)
    }

    private fun onGattDisconnected(g: BluetoothGatt) {
        try { g.close() } catch (e: Exception) { }
        if (gatt === g) gatt = null
        val wasConnected = GloveState.connected.value
        GloveState.connected.value = false
        GloveState.battery.value = -1
        cmdChar = null
        GloveEngine.onDisconnected()
        pendingSubs.clear()
        handler.removeCallbacks(pollBattery)
        if (!GloveState.running.value) return

        if (wasConnected) {
            AlertKit.haptic(Haptic.DISCONNECTED)
            AlertKit.flash(3)
            alert(ALERT_DISCONNECT_ID, "Guante desconectado", "Buscando el guante de nuevo…")
        }
        setStatus("Guante desconectado, buscando...")
        handler.postDelayed({
            if (GloveState.running.value && hasBlePermissions()) startScan()
        }, 1000)
    }

    private val gattCallback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                g.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_HIGH)
                if (!g.requestMtu(185)) g.discoverServices()
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                handler.post { onGattDisconnected(g) }
            }
        }

        override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) {
            g.discoverServices()
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            handler.post { setupNotifications(g) }
        }

        override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) {
            handler.post { subscribeNext(g) }
        }

        // Android 13+
        override fun onCharacteristicChanged(
            g: BluetoothGatt, ch: BluetoothGattCharacteristic, value: ByteArray
        ) {
            dispatch(ch, value)
        }

        // Android 12 y menor
        @Deprecated("Deprecated in Java")
        override fun onCharacteristicChanged(g: BluetoothGatt, ch: BluetoothGattCharacteristic) {
            @Suppress("DEPRECATION")
            ch.value?.let { dispatch(ch, it) }
        }

        // Android 13+
        override fun onCharacteristicRead(
            g: BluetoothGatt, ch: BluetoothGattCharacteristic, value: ByteArray, status: Int
        ) {
            if (status == BluetoothGatt.GATT_SUCCESS) dispatch(ch, value)
        }

        // Android 12 y menor
        @Deprecated("Deprecated in Java")
        override fun onCharacteristicRead(g: BluetoothGatt, ch: BluetoothGattCharacteristic, status: Int) {
            @Suppress("DEPRECATION")
            if (status == BluetoothGatt.GATT_SUCCESS) ch.value?.let { dispatch(ch, it) }
        }
    }

    private fun dispatch(ch: BluetoothGattCharacteristic, value: ByteArray) {
        val copy = value.copyOf()
        if (ch.uuid == BATTERY_CHAR) {
            handler.post { if (copy.isNotEmpty()) handleBattery(copy[0].toInt() and 0xFF) }
        } else if (ch.uuid == GloveConfig.CHAR_DATA_UUID) {
            // Datos crudos del guante (dedos + IMU): los procesa el motor
            handler.post { PacketParser.parse(copy)?.let { DataRecorder.onFrame(it); GloveEngine.process(it) } }
        } else {
            onDataReceived(copy)
        }
    }

    /** Escribe una orden de texto en la característica de comandos del guante. */
    private fun writeCommand(text: String): Boolean {
        val g = gatt ?: return false
        val c = cmdChar ?: return false
        val bytes = text.toByteArray(Charsets.UTF_8)
        if (Build.VERSION.SDK_INT >= 33) {
            return g.writeCharacteristic(c, bytes, BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT) ==
                BluetoothStatusCodes.SUCCESS
        }
        @Suppress("DEPRECATION")
        c.value = bytes
        @Suppress("DEPRECATION")
        c.writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
        @Suppress("DEPRECATION")
        val ok = g.writeCharacteristic(c)
        return ok
    }

    /** Se suscribe a la característica de texto y a la de datos. Si no existen, a cualquiera que notifique. */
    private fun setupNotifications(g: BluetoothGatt) {
        pendingSubs.clear()
        batteryChar = null

        val svc = g.getService(GloveConfig.SERVICE_UUID)
        val main = svc?.getCharacteristic(GloveConfig.CHAR_SIGN_UUID)
        val data = svc?.getCharacteristic(GloveConfig.CHAR_DATA_UUID)
        cmdChar = svc?.getCharacteristic(GloveConfig.CHAR_CMD_UUID)

        if (main != null) {
            pendingSubs.add(main)
        } else {
            GloveState.log("UUID del guante no encontrado: usando cualquier característica con notificaciones")
            for (s in g.services) {
                if (s.uuid in IGNORED_SERVICES) continue
                for (c in s.characteristics) {
                    val p = c.properties
                    if ((p and BluetoothGattCharacteristic.PROPERTY_NOTIFY) != 0 ||
                        (p and BluetoothGattCharacteristic.PROPERTY_INDICATE) != 0
                    ) pendingSubs.add(c)
                }
            }
        }
        if (data != null && !pendingSubs.contains(data)) pendingSubs.add(data)

        val bat = g.getService(BATTERY_SERVICE)?.getCharacteristic(BATTERY_CHAR)
        if (bat != null) {
            batteryChar = bat
            if ((bat.properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY) != 0) pendingSubs.add(bat)
        }

        if (pendingSubs.isEmpty()) {
            setStatus("El dispositivo no manda datos (sin notificaciones)")
            return
        }

        GloveState.connected.value = true
        setStatus("Guante conectado")
        nm.cancel(ALERT_DISCONNECT_ID)
        AlertKit.haptic(Haptic.CONNECTED)
        AlertKit.flash(1)
        subscribeNext(g)
    }

    private fun subscribeNext(g: BluetoothGatt) {
        val ch = pendingSubs.removeFirstOrNull()
        if (ch == null) {
            // Ya terminó de suscribirse: lee la batería y, si no notifica, la consulta cada minuto
            batteryChar?.let { bc ->
                g.readCharacteristic(bc)
                if ((bc.properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY) == 0) {
                    handler.postDelayed(pollBattery, 60_000)
                }
            }
            return
        }
        g.setCharacteristicNotification(ch, true)
        val cccd = ch.getDescriptor(GloveConfig.CCCD_UUID)
        if (cccd == null) {
            subscribeNext(g)
            return
        }
        val value = if ((ch.properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY) != 0)
            BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
        else BluetoothGattDescriptor.ENABLE_INDICATION_VALUE

        if (Build.VERSION.SDK_INT >= 33) {
            val r = g.writeDescriptor(cccd, value)
            if (r != BluetoothStatusCodes.SUCCESS) subscribeNext(g)
        } else {
            @Suppress("DEPRECATION")
            cccd.value = value
            @Suppress("DEPRECATION")
            if (!g.writeDescriptor(cccd)) subscribeNext(g)
        }
    }

    private val pollBattery = object : Runnable {
        override fun run() {
            val g = gatt
            val c = batteryChar
            if (g != null && c != null && GloveState.connected.value) {
                g.readCharacteristic(c)
                handler.postDelayed(this, 60_000)
            }
        }
    }

    // ------------------------------------------------------------------
    // Batería del guante
    // ------------------------------------------------------------------

    private fun handleBattery(level: Int) {
        val lvl = level.coerceIn(0, 100)
        GloveState.battery.value = lvl
        pushNotification()
        if (lvl > 25) {
            warned20 = false
            warned10 = false
        }
        if (lvl <= 10 && !warned10) {
            warned10 = true
            warned20 = true
            AlertKit.haptic(Haptic.LOW_BATTERY)
            AlertKit.flash(5)
            alert(ALERT_BATTERY_ID, "Pila del guante casi vacía", "Queda $lvl%. Conéctalo a cargar.")
        } else if (lvl <= 20 && !warned20) {
            warned20 = true
            AlertKit.haptic(Haptic.LOW_BATTERY)
            AlertKit.flash(3)
            alert(ALERT_BATTERY_ID, "Pila del guante baja", "Queda $lvl%.")
        }
    }

    // ------------------------------------------------------------------
    // Texto que llega del guante
    // ------------------------------------------------------------------

    /** Si el guante manda texto sin "\n", se procesa solo tras una pausa corta. */
    private val flushRx = Runnable {
        val rest = rxBuffer.toString().trim()
        rxBuffer.clear()
        if (rest.isNotEmpty()) handleMessage(rest)
    }

    private fun onDataReceived(bytes: ByteArray) {
        handler.post {
            rxBuffer.append(String(bytes, Charsets.UTF_8))
            while (true) {
                val i = rxBuffer.indexOf("\n")
                if (i < 0) break
                val msg = rxBuffer.substring(0, i).trim()
                rxBuffer.delete(0, i + 1)
                if (msg.isNotEmpty()) handleMessage(msg)
            }
            handler.removeCallbacks(flushRx)
            if (rxBuffer.isNotEmpty()) handler.postDelayed(flushRx, 150)
        }
    }

    private fun handleMessage(msg: String) {
        GloveState.log("RX: $msg")
        val up = msg.uppercase()
        when {
            up == GloveConfig.CMD_CANCEL -> {
                cancelSpeech()
                AlertKit.haptic(Haptic.CANCEL)
            }
            up == GloveConfig.CMD_SPACE -> flushWord()
            up == CMD_CORRECT -> {
                correctNext = true
                GloveState.log("Corrección activada: la siguiente palabra irá con 'quise decir'")
                AlertKit.haptic(Haptic.CORRECT)
            }
            up.startsWith(CMD_BATTERY) -> {
                up.removePrefix(CMD_BATTERY).trim().toIntOrNull()?.let { handleBattery(it) }
            }
            // Eventos del botón del guante: el estado real llega en los paquetes de datos
            up.startsWith("BTN:") || up.startsWith("ACT:") -> { }
            else -> {
                val now = SystemClock.elapsedRealtime()
                val guard = GloveSettings.repeatGuardMs.value
                if (guard > 0 && msg == lastMsg && now - lastMsgTime < guard) {
                    GloveState.log("Repetición ignorada: $msg")
                    return
                }
                lastMsg = msg
                lastMsgTime = now
                if (msg.length == 1) {
                    buffer.append(msg)
                    GloveState.currentWord.value = buffer.toString()
                    AlertKit.haptic(Haptic.LETTER)
                } else {
                    speak(msg)
                }
            }
        }
    }

    private fun flushWord() {
        if (buffer.isNotEmpty()) {
            // En minúsculas para que la voz lo lea como palabra y no letra por letra
            val word = buffer.toString().lowercase(Locale("es", "MX"))
                .replaceFirstChar { it.uppercase() }
            buffer.clear()
            GloveState.currentWord.value = ""
            speak(word)
        }
    }

    // ------------------------------------------------------------------
    // Texto a voz
    // ------------------------------------------------------------------

    private fun applyVoice(engine: TextToSpeech) {
        val name = GloveSettings.voiceName.value
        if (name.isBlank()) return
        try {
            if (engine.voice?.name == name) return
            engine.voices?.firstOrNull { it.name == name }?.let { engine.voice = it }
        } catch (e: Exception) {
            // se queda con la voz actual
        }
    }

    /** Bocina normal o forzada (USAGE_ALARM sale por la bocina aunque haya otros dispositivos de audio). */
    private fun applyAudio(engine: TextToSpeech, emergency: Boolean) {
        val speaker = GloveSettings.forceSpeaker.value || emergency
        val usage = if (speaker) AudioAttributes.USAGE_ALARM else AudioAttributes.USAGE_MEDIA
        engine.setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(usage)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()
        )
        try {
            if (speaker) {
                audioManager.setStreamVolume(
                    AudioManager.STREAM_ALARM,
                    audioManager.getStreamMaxVolume(AudioManager.STREAM_ALARM),
                    0
                )
            }
            if (emergency) {
                audioManager.setStreamVolume(
                    AudioManager.STREAM_MUSIC,
                    audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC),
                    0
                )
            }
        } catch (e: Exception) {
            GloveState.log("No se pudo cambiar el volumen: ${e.message}")
        }
    }

    /**
     * preview = voz de prueba desde Ajustes: suena pero NO se guarda en el chat.
     * source = quién lo dice (guante, frase rápida, escrito...).
     */
    private fun speak(
        text: String,
        emergency: Boolean = false,
        preview: Boolean = false,
        source: String = Source.GLOVE
    ) {
        val engine = tts
        if (!ttsReady || engine == null) {
            pendingSpeech.add(Pending(text, emergency, preview, source))
            GloveState.log("TTS iniciando, queda en espera: $text")
            return
        }

        var toSay = text
        if (!preview && !emergency && source == Source.GLOVE && correctNext) {
            toSay = "Perdón, quise decir $text"
            correctNext = false
        }
        GloveState.log(if (preview) "TTS (prueba): $toSay" else "TTS: $toSay")

        engine.setSpeechRate(GloveSettings.rate.value)
        engine.setPitch(GloveSettings.pitch.value)
        applyVoice(engine)
        applyAudio(engine, emergency)

        val params = Bundle()
        params.putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, if (emergency) 1f else GloveSettings.volume.value)
        val mode = if (emergency || preview) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
        engine.speak(toSay, mode, params, "u${System.nanoTime()}")

        if (preview) return

        GloveState.addMessage(toSay, true, if (emergency) Source.EMERGENCY else source)
        if (emergency) {
            AlertKit.haptic(Haptic.EMERGENCY, force = true, full = true)
            AlertKit.flash(6, force = true)
        } else {
            AlertKit.haptic(Haptic.WORD)
        }
    }

    private fun cancelSpeech() {
        tts?.stop()
        buffer.clear()
        pendingSpeech.clear()
        correctNext = false
        GloveState.currentWord.value = ""
        GloveState.speaking.value = false
        GloveState.log("Habla cancelada")
    }

    // ------------------------------------------------------------------
    // Limpieza
    // ------------------------------------------------------------------

    private fun disconnectAll() {
        stopScan()
        handler.removeCallbacks(pollBattery)
        handler.removeCallbacks(flushRx)
        gatt?.let {
            try { it.disconnect(); it.close() } catch (e: Exception) { }
        }
        gatt = null
        cmdChar = null
        pendingSubs.clear()
        GloveState.connected.value = false
        GloveState.battery.value = -1
        GloveEngine.onDisconnected()
    }
}
