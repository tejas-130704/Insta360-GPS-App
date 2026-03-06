package com.survey.s2p.survey360.core

import android.content.Context
import android.media.AudioAttributes
import android.media.SoundPool
import android.os.Handler
import android.os.Looper
import com.survey.s2p.R

/**
 * Small helper for short UI sounds (connect/disconnect/recording/error).
 */
object UiSoundManager {

    private var soundPool: SoundPool? = null
    private var initialized = false

    private var connectId: Int = 0
    private var disconnectId: Int = 0
    private var connectionErrorId: Int = 0
    private var disconnectWarningId: Int = 0
    private var startRecordingId: Int = 0
    private var stopRecordingId: Int = 0

    private val handler = Handler(Looper.getMainLooper())

    // When user explicitly taps "Disconnect", suppress the next warning beep for a short window
    private var suppressDisconnectWarningUntilMs: Long = 0L

    fun init(context: Context) {
        if (initialized) return
        val attrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()
        val pool = SoundPool.Builder()
            .setMaxStreams(4)
            .setAudioAttributes(attrs)
            .build()
        soundPool = pool
        connectId = pool.load(context, R.raw.connect, 1)
        disconnectId = pool.load(context, R.raw.disconnect, 1)
        connectionErrorId = pool.load(context, R.raw.connection_error_beep, 1)
        disconnectWarningId = pool.load(context, R.raw.disconnect_warning_beep, 1)
        startRecordingId = pool.load(context, R.raw.start_recording, 1)
        stopRecordingId = pool.load(context, R.raw.stop_recording, 1)
        initialized = true
    }

    private fun play(id: Int, loop: Int = 0) {
        val pool = soundPool ?: return
        if (id == 0) return
        pool.play(id, 1f, 1f, /*priority=*/1, loop, 1f)
    }

    fun playConnect() = play(connectId)

    fun playDisconnect() = play(disconnectId)

    fun playConnectionError() = play(connectionErrorId)

    fun playStartRecording() = play(startRecordingId)

    fun playStopRecording() = play(stopRecordingId)

    fun markUserInitiatedDisconnect() {
        suppressDisconnectWarningUntilMs = System.currentTimeMillis() + 2000L
    }

    fun playDisconnectWarningIfNotSuppressed() {
        val now = System.currentTimeMillis()
        if (now < suppressDisconnectWarningUntilMs) return
        val pool = soundPool ?: return
        if (disconnectWarningId == 0) return
        // Loop for 3 seconds, then stop.
        val streamId = pool.play(disconnectWarningId, 1f, 1f, 1, /*loop=*/-1, 1f)
        if (streamId != 0) {
            handler.postDelayed({ pool.stop(streamId) }, 3000L)
        }
    }
}

