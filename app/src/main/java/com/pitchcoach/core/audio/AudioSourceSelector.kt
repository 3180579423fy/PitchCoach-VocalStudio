package com.pitchcoach.core.audio

import android.media.MediaRecorder
import android.os.Build

object AudioSourceSelector {
    /**
     * Prefers low-latency vocal/instrument sources with proper hardware pre-amp gain.
     * `UNPROCESSED` is kept only as a final fallback because on most Android devices it disables
     * pre-amp gain (-12 dB to -24 dB quieter), making soft singing hard to detect.
     */
    fun defaultSources(): List<Int> = buildList {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            add(MediaRecorder.AudioSource.VOICE_PERFORMANCE)
        }
        add(MediaRecorder.AudioSource.MIC)
        add(MediaRecorder.AudioSource.VOICE_RECOGNITION)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            add(MediaRecorder.AudioSource.UNPROCESSED)
        }
    }
}
