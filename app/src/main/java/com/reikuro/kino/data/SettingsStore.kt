package com.reikuro.kino.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class KinoSettings(
    val torEnabled: Boolean = false,
    val torAutoOnion: Boolean = true,
    val torHost: String = "127.0.0.1",
    val torPort: Int = 9050,
    val doubleTapSeekSec: Int = 10,
    val resumePlayback: Boolean = true,
    val backgroundPlay: Boolean = false,
    val preferSoftwareDecoder: Boolean = false,
    val termsAccepted: Boolean = false,
    val tutorialDone: Boolean = false,
)

class SettingsStore(context: Context) {
    private val prefs = context.getSharedPreferences("kino_settings", Context.MODE_PRIVATE)
    private val _state = MutableStateFlow(load())
    val state: StateFlow<KinoSettings> = _state.asStateFlow()

    private fun load(): KinoSettings = KinoSettings(
        torEnabled = prefs.getBoolean("torEnabled", false),
        torAutoOnion = prefs.getBoolean("torAutoOnion", true),
        torHost = prefs.getString("torHost", "127.0.0.1") ?: "127.0.0.1",
        torPort = prefs.getInt("torPort", 9050),
        doubleTapSeekSec = prefs.getInt("doubleTapSeekSec", 10),
        resumePlayback = prefs.getBoolean("resumePlayback", true),
        backgroundPlay = prefs.getBoolean("backgroundPlay", false),
        preferSoftwareDecoder = prefs.getBoolean("preferSoftwareDecoder", false),
        termsAccepted = prefs.getBoolean("termsAccepted", false),
        tutorialDone = prefs.getBoolean("tutorialDone", false),
    )

    fun update(transform: (KinoSettings) -> KinoSettings) {
        val next = transform(_state.value)
        _state.value = next
        prefs.edit()
            .putBoolean("torEnabled", next.torEnabled)
            .putBoolean("torAutoOnion", next.torAutoOnion)
            .putString("torHost", next.torHost)
            .putInt("torPort", next.torPort)
            .putInt("doubleTapSeekSec", next.doubleTapSeekSec)
            .putBoolean("resumePlayback", next.resumePlayback)
            .putBoolean("backgroundPlay", next.backgroundPlay)
            .putBoolean("preferSoftwareDecoder", next.preferSoftwareDecoder)
            .putBoolean("termsAccepted", next.termsAccepted)
            .putBoolean("tutorialDone", next.tutorialDone)
            .apply()
    }
}
