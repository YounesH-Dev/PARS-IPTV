package com.parsiptv.app.audio

import android.content.Context
import android.media.audiofx.DynamicsProcessing
import android.media.audiofx.LoudnessEnhancer

/**
 * Real, clean hardware/DSP audio booster for Android 12+ devices with weak speakers.
 * Uses Android DynamicsProcessing (Input Gain + Speech Clarity Pre-EQ + 3-Band MBC + Brickwall Limiter)
 * to boost loudness without clipping or speaker distortion, with automatic LoudnessEnhancer fallback.
 */
class AudioBoostManager(context: Context) {

    enum class BoostPreset(val level: Int, val label: String, val gainDb: Float, val shortBadge: String) {
        OFF(0, "خاموش (عادی)", 0f, "تقویت صدا"),
        MILD(1, "ملایم (+۴ dB)", 4f, "تقویت +۴dB"),
        MEDIUM(2, "متوسط (+۸ dB)", 8f, "تقویت +۸dB"),
        STRONG(3, "قوی (+۱۲ dB)", 12f, "تقویت +۱۲dB"),
        MAX(4, "حداکثر تمیز (+۱۵ dB)", 15f, "تقویت +۱۵dB");

        companion object {
            fun fromLevel(level: Int): BoostPreset = entries.firstOrNull { it.level == level } ?: OFF
        }
    }

    companion object {
        private const val PREFS_NAME = "pars_iptv_prefs"
        private const val KEY_BOOST_LEVEL = "audio_boost_level"
    }

    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private var dynamicsProcessing: DynamicsProcessing? = null
    private var loudnessEnhancer: LoudnessEnhancer? = null
    private var currentSessionId: Int = 0

    var activeEngineName: String = "آماده"
        private set

    var currentPreset: BoostPreset
        get() = BoostPreset.fromLevel(prefs.getInt(KEY_BOOST_LEVEL, 0))
        set(value) {
            prefs.edit().putInt(KEY_BOOST_LEVEL, value.level).apply()
            applyPreset(value)
        }

    fun attachToAudioSession(audioSessionId: Int) {
        if (audioSessionId <= 0) return
        if (audioSessionId == currentSessionId && (dynamicsProcessing != null || loudnessEnhancer != null)) {
            applyPreset(currentPreset)
            return
        }

        releaseEffects()
        currentSessionId = audioSessionId

        val dpInitialized = tryInitDynamicsProcessing(audioSessionId)
        if (!dpInitialized) {
            tryInitLoudnessEnhancer(audioSessionId)
        }

        applyPreset(currentPreset)
    }

    private fun tryInitDynamicsProcessing(audioSessionId: Int): Boolean {
        return try {
            val config = DynamicsProcessing.Config.Builder(
                DynamicsProcessing.VARIANT_FAVOR_FREQUENCY_RESOLUTION,
                2,
                true,  // Pre-EQ for clean phone speaker response
                5,
                true,  // 3-band MBC to lift quiet speech cleanly
                3,
                false,
                0,
                true   // Brickwall Limiter to prevent clipping/crackling
            ).build()

            val dp = DynamicsProcessing(0, audioSessionId, config)

            // 5-band Pre-EQ cutoff frequencies: 90Hz, 250Hz, 1200Hz, 3500Hz, 10000Hz
            dp.setPreEqBandAllChannelsTo(0, DynamicsProcessing.EqBand(true, 90f, 0f))
            dp.setPreEqBandAllChannelsTo(1, DynamicsProcessing.EqBand(true, 250f, 0f))
            dp.setPreEqBandAllChannelsTo(2, DynamicsProcessing.EqBand(true, 1200f, 0f))
            dp.setPreEqBandAllChannelsTo(3, DynamicsProcessing.EqBand(true, 3500f, 0f))
            dp.setPreEqBandAllChannelsTo(4, DynamicsProcessing.EqBand(true, 10000f, 0f))

            // 3-band MBC cutoffs: 250Hz (low), 3200Hz (voice), 16000Hz (high)
            dp.setMbcBandAllChannelsTo(
                0,
                DynamicsProcessing.MbcBand(true, 250f, 5f, 80f, 2.0f, -18f, 6f, -90f, 1.0f, 0f, 0f)
            )
            dp.setMbcBandAllChannelsTo(
                1,
                DynamicsProcessing.MbcBand(true, 3200f, 3f, 70f, 2.5f, -20f, 6f, -90f, 1.0f, 0f, 0f)
            )
            dp.setMbcBandAllChannelsTo(
                2,
                DynamicsProcessing.MbcBand(true, 16000f, 3f, 60f, 2.0f, -18f, 6f, -90f, 1.0f, 0f, 0f)
            )

            // Hard/soft brickwall limiter at -1.0 dB prevents speaker rattle & clipping
            val limiter = DynamicsProcessing.Limiter(
                true,
                true,
                0,
                1.0f,   // attackTime ms
                60.0f,  // releaseTime ms
                10.0f,  // ratio
                -1.0f,  // threshold dB
                0.0f    // postGain dB
            )
            dp.setLimiterAllChannelsTo(limiter)

            dynamicsProcessing = dp
            activeEngineName = "DynamicsProcessing + Limiter (تمیز و بدون خش)"
            true
        } catch (_: Throwable) {
            false
        }
    }

    private fun tryInitLoudnessEnhancer(audioSessionId: Int): Boolean {
        return try {
            loudnessEnhancer = LoudnessEnhancer(audioSessionId)
            activeEngineName = "LoudnessEnhancer (تقویت استاندارد)"
            true
        } catch (_: Throwable) {
            activeEngineName = "پشتیبانی نشد"
            false
        }
    }

    private fun applyPreset(preset: BoostPreset) {
        val isEnabled = preset != BoostPreset.OFF

        dynamicsProcessing?.let { dp ->
            try {
                if (!isEnabled) {
                    dp.setInputGainAllChannelsTo(0f)
                    dp.enabled = false
                } else {
                    dp.setInputGainAllChannelsTo(preset.gainDb)

                    // Gently tame sub-bass <90Hz on higher boosts so small phone speakers don't distort,
                    // and add subtle vocal presence around 1.2kHz–3.5kHz.
                    val subCut = when (preset) {
                        BoostPreset.MILD -> -1.0f
                        BoostPreset.MEDIUM -> -2.0f
                        BoostPreset.STRONG -> -3.0f
                        BoostPreset.MAX -> -4.0f
                        BoostPreset.OFF -> 0f
                    }
                    val voiceLift = when (preset) {
                        BoostPreset.MILD -> 0.8f
                        BoostPreset.MEDIUM -> 1.5f
                        BoostPreset.STRONG -> 2.0f
                        BoostPreset.MAX -> 2.5f
                        BoostPreset.OFF -> 0f
                    }
                    dp.setPreEqBandAllChannelsTo(0, DynamicsProcessing.EqBand(true, 90f, subCut))
                    dp.setPreEqBandAllChannelsTo(2, DynamicsProcessing.EqBand(true, 1200f, voiceLift))
                    dp.setPreEqBandAllChannelsTo(3, DynamicsProcessing.EqBand(true, 3500f, voiceLift))

                    // Compress speech band slightly more at strong/max levels for consistent volume
                    val voiceRatio = if (preset.level >= 3) 3.2f else 2.0f
                    val voicePost = if (preset.level >= 3) 1.5f else 0.5f
                    dp.setMbcBandAllChannelsTo(
                        1,
                        DynamicsProcessing.MbcBand(
                            true, 3200f, 3f, 70f, voiceRatio, -22f, 6f, -90f, 1.0f, 0f, voicePost
                        )
                    )

                    dp.enabled = true
                }
            } catch (_: Throwable) {
                // Ignore transient HAL state errors
            }
            return
        }

        loudnessEnhancer?.let { le ->
            try {
                if (!isEnabled) {
                    le.setTargetGain(0)
                    le.enabled = false
                } else {
                    // Cap LoudnessEnhancer fallback to +12 dB (1200 mB) to avoid harsh clipping
                    val gainMb = (preset.gainDb.coerceAtMost(12f) * 100f).toInt()
                    le.setTargetGain(gainMb)
                    le.enabled = true
                }
            } catch (_: Throwable) {
                // Ignore transient HAL state errors
            }
        }
    }

    fun cycleNextPreset(): BoostPreset {
        val nextLevel = (currentPreset.level + 1) % BoostPreset.entries.size
        val next = BoostPreset.fromLevel(nextLevel)
        currentPreset = next
        return next
    }

    private fun releaseEffects() {
        try {
            dynamicsProcessing?.release()
        } catch (_: Throwable) {
        }
        dynamicsProcessing = null

        try {
            loudnessEnhancer?.release()
        } catch (_: Throwable) {
        }
        loudnessEnhancer = null
    }

    fun release() {
        releaseEffects()
        currentSessionId = 0
    }
}
