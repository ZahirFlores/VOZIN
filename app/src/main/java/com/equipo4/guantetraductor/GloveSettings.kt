package com.equipo4.guantetraductor

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONArray
import org.json.JSONObject

/** Ajustes del usuario. Se guardan solos y sobreviven al cerrar la app. */
object GloveSettings {
    private var prefs: SharedPreferences? = null

    val DEFAULT_PHRASES = listOf(
        "Hola",
        "Gracias",
        "Por favor",
        "Necesito ayuda",
        "¿Dónde está el baño?",
        "No entiendo, escríbelo por favor"
    )
    const val DEFAULT_EMERGENCY = "Necesito ayuda. Soy una persona sorda."

    // ---- Voz y volumen ----
    val rate = MutableStateFlow(1.0f)
    val pitch = MutableStateFlow(1.0f)
    val volume = MutableStateFlow(1.0f)
    val forceSpeaker = MutableStateFlow(false)  // forzar bocina aunque haya otros dispositivos de audio
    val voiceName = MutableStateFlow("")        // vacío = voz automática

    // ---- Pantalla ----
    val fontScale = MutableStateFlow(1.0f)
    val highContrast = MutableStateFlow(false)
    val themeMode = MutableStateFlow(0)         // 0 sistema, 1 claro, 2 oscuro

    // ---- Burbuja flotante ----
    val bubbleEnabled = MutableStateFlow(false)
    val bubbleScale = MutableStateFlow(1.0f)

    // ---- Alertas ----
    val vibration = MutableStateFlow(true)
    val vibrationStrength = MutableStateFlow(1.0f)
    val flashAlerts = MutableStateFlow(true)

    // ---- Guante ----
    val deviceName = MutableStateFlow(GloveConfig.DEVICE_NAME)
    val repeatGuardMs = MutableStateFlow(500)   // ignora el mismo mensaje repetido en este tiempo
    val bootStart = MutableStateFlow(false)

    // ---- Otros ----
    val debugMode = MutableStateFlow(false)
    val phrases = MutableStateFlow(DEFAULT_PHRASES)
    val emergencyText = MutableStateFlow(DEFAULT_EMERGENCY)
    val emergencyContact = MutableStateFlow("")
    val saveHistory = MutableStateFlow(true)
    val onboarded = MutableStateFlow(false)

    fun init(context: Context) {
        if (prefs != null) return
        val p = context.applicationContext.getSharedPreferences("glove_settings", Context.MODE_PRIVATE)
        prefs = p

        rate.value = p.getFloat("rate", 1.0f)
        pitch.value = p.getFloat("pitch", 1.0f)
        volume.value = p.getFloat("volume", 1.0f)
        forceSpeaker.value = p.getBoolean("forceSpeaker", false)
        voiceName.value = p.getString("voiceName", "") ?: ""

        fontScale.value = p.getFloat("fontScale", 1.0f)
        highContrast.value = p.getBoolean("highContrast", false)
        themeMode.value = p.getInt("themeMode", 0)

        bubbleEnabled.value = p.getBoolean("bubbleEnabled", false)
        bubbleScale.value = p.getFloat("bubbleScale", 1.0f)

        vibration.value = p.getBoolean("vibration", true)
        vibrationStrength.value = p.getFloat("vibrationStrength", 1.0f)
        flashAlerts.value = p.getBoolean("flashAlerts", true)

        deviceName.value = p.getString("deviceName", GloveConfig.DEVICE_NAME) ?: GloveConfig.DEVICE_NAME
        repeatGuardMs.value = p.getInt("repeatGuardMs", 500)
        bootStart.value = p.getBoolean("bootStart", false)

        debugMode.value = p.getBoolean("debugMode", false)
        emergencyText.value = p.getString("emergencyText", DEFAULT_EMERGENCY) ?: DEFAULT_EMERGENCY
        emergencyContact.value = p.getString("emergencyContact", "") ?: ""
        saveHistory.value = p.getBoolean("saveHistory", true)
        onboarded.value = p.getBoolean("onboarded", false)

        val saved = p.getString("phrases", null)
        phrases.value = if (saved == null) DEFAULT_PHRASES
        else saved.split("\n").filter { it.isNotBlank() }

        if (saveHistory.value) GloveState.messages.value = loadHistory(p)
    }

    // ---- Guardado ----
    private fun saveF(k: String, v: Float) { prefs?.edit()?.putFloat(k, v)?.apply() }
    private fun saveB(k: String, v: Boolean) { prefs?.edit()?.putBoolean(k, v)?.apply() }
    private fun saveS(k: String, v: String) { prefs?.edit()?.putString(k, v)?.apply() }
    private fun saveI(k: String, v: Int) { prefs?.edit()?.putInt(k, v)?.apply() }

    fun setRate(v: Float) { rate.value = v; saveF("rate", v) }
    fun setPitch(v: Float) { pitch.value = v; saveF("pitch", v) }
    fun setVolume(v: Float) { volume.value = v; saveF("volume", v) }
    fun setForceSpeaker(v: Boolean) { forceSpeaker.value = v; saveB("forceSpeaker", v) }
    fun setVoiceName(v: String) { voiceName.value = v; saveS("voiceName", v) }

    fun setFontScale(v: Float) { fontScale.value = v; saveF("fontScale", v) }
    fun setHighContrast(v: Boolean) { highContrast.value = v; saveB("highContrast", v) }
    fun setThemeMode(v: Int) { themeMode.value = v; saveI("themeMode", v) }

    fun setBubbleEnabled(v: Boolean) { bubbleEnabled.value = v; saveB("bubbleEnabled", v) }
    fun setBubbleScale(v: Float) { bubbleScale.value = v; saveF("bubbleScale", v) }

    fun setVibration(v: Boolean) { vibration.value = v; saveB("vibration", v) }
    fun setVibrationStrength(v: Float) { vibrationStrength.value = v; saveF("vibrationStrength", v) }
    fun setFlashAlerts(v: Boolean) { flashAlerts.value = v; saveB("flashAlerts", v) }

    fun setDeviceName(v: String) { deviceName.value = v; saveS("deviceName", v) }
    fun setRepeatGuardMs(v: Int) { repeatGuardMs.value = v; saveI("repeatGuardMs", v) }
    fun setBootStart(v: Boolean) { bootStart.value = v; saveB("bootStart", v) }

    fun setDebugMode(v: Boolean) { debugMode.value = v; saveB("debugMode", v) }
    fun setEmergencyText(v: String) { emergencyText.value = v; saveS("emergencyText", v) }
    fun setEmergencyContact(v: String) { emergencyContact.value = v; saveS("emergencyContact", v) }
    fun setOnboarded(v: Boolean) { onboarded.value = v; saveB("onboarded", v) }
    fun setPhrases(v: List<String>) {
        phrases.value = v
        saveS("phrases", v.joinToString("\n"))
    }
    fun setSaveHistory(v: Boolean) {
        saveHistory.value = v
        saveB("saveHistory", v)
        persistHistory(GloveState.messages.value)
    }

    // ---- Historial ----
    fun persistHistory(list: List<ChatMessage>) {
        val p = prefs ?: return
        if (!saveHistory.value) {
            p.edit().remove("history").apply()
            return
        }
        val arr = JSONArray()
        list.takeLast(200).forEach {
            arr.put(
                JSONObject()
                    .put("t", it.text)
                    .put("u", it.fromUser)
                    .put("ts", it.time)
                    .put("s", it.source)
            )
        }
        p.edit().putString("history", arr.toString()).apply()
    }

    private fun loadHistory(p: SharedPreferences): List<ChatMessage> {
        val s = p.getString("history", null) ?: return emptyList()
        return try {
            val arr = JSONArray(s)
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                val fromUser = o.getBoolean("u")
                ChatMessage(
                    o.getString("t"),
                    fromUser,
                    o.optLong("ts", 0L),
                    o.optString("s", if (fromUser) Source.GLOVE else Source.MIC)
                )
            }
        } catch (e: Exception) {
            emptyList()
        }
    }
}
