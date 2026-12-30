package com.reikuro.kino.player

import android.media.audiofx.Equalizer
import android.media.audiofx.LoudnessEnhancer

class AudioEffectsManager {
    private var enhancer: LoudnessEnhancer? = null
    private var equalizer: Equalizer? = null
    private var sessionId: Int = 0

    var boostPercent: Int = 100
        private set

    var eqEnabled: Boolean = false
        private set

    var bandLevels: ShortArray = ShortArray(5) { 0 }
        private set

    var bandFreqsHz: IntArray = intArrayOf(60, 230, 910, 3600, 14000)
        private set

    var minLevelMb: Short = -1500
        private set

    var maxLevelMb: Short = 1500
        private set

    fun attach(audioSessionId: Int) {
        if (audioSessionId == 0 || audioSessionId == sessionId) return
        release()
        sessionId = audioSessionId
        try {
            enhancer = LoudnessEnhancer(audioSessionId).apply {
                applyBoost(boostPercent)
            }
        } catch (_: Throwable) {
            enhancer = null
        }
        try {
            equalizer = Equalizer(0, audioSessionId).apply {
                val n = numberOfBands.toInt().coerceAtMost(5)
                minLevelMb = bandLevelRange[0]
                maxLevelMb = bandLevelRange[1]
                bandFreqsHz = IntArray(n) { i -> getCenterFreq(i.toShort()) / 1000 }
                bandLevels = ShortArray(n) { i -> getBandLevel(i.toShort()) }
                enabled = eqEnabled
            }
        } catch (_: Throwable) {
            equalizer = null
        }
    }

    fun setVolumeBoost(percent: Int) {
        boostPercent = percent.coerceIn(100, 200)
        applyBoost(boostPercent)
    }

    private fun applyBoost(percent: Int) {
        val e = enhancer ?: return
        try {
            val gainMb = ((percent - 100) * 15).coerceIn(0, 1500)
            e.setTargetGain(gainMb)
            e.enabled = gainMb > 0
        } catch (_: Throwable) {}
    }

    fun setEqEnabled(enabled: Boolean) {
        eqEnabled = enabled
        try {
            equalizer?.enabled = enabled
        } catch (_: Throwable) {}
    }

    fun setBandLevel(bandIndex: Int, levelMb: Short) {
        if (bandIndex < 0 || bandIndex >= bandLevels.size) return
        val clamped = levelMb.coerceIn(minLevelMb, maxLevelMb)
        bandLevels[bandIndex] = clamped
        try {
            equalizer?.setBandLevel(bandIndex.toShort(), clamped)
        } catch (_: Throwable) {}
    }

    fun applyPreset(name: String) {
        val preset = when (name) {
            "Bass Boost" -> shortArrayOf(900, 600, 100, 0, 0)
            "Cinema" -> shortArrayOf(500, 200, 300, 400, 500)
            "Voice" -> shortArrayOf(-300, 100, 700, 600, 100)
            "Treble" -> shortArrayOf(0, 0, 200, 600, 900)
            else -> shortArrayOf(0, 0, 0, 0, 0)
        }
        setEqEnabled(name != "Flat")
        for (i in 0 until minOf(bandLevels.size, preset.size)) {
            setBandLevel(i, preset[i])
        }
    }

    fun release() {
        try { enhancer?.release() } catch (_: Throwable) {}
        try { equalizer?.release() } catch (_: Throwable) {}
        enhancer = null
        equalizer = null
        sessionId = 0
    }
}
