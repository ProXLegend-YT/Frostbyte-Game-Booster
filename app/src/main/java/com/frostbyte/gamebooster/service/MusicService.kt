package com.frostbyte.gamebooster.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.frostbyte.gamebooster.MainActivity
import com.frostbyte.gamebooster.R
import com.frostbyte.gamebooster.data.Prefs

/**
 * Loops the bundled song "My Ordinary Life" by The Living Tombstone while the Music switch is on.
 * Runs as a mediaPlayback foreground service so playback survives switching to Roblox and closing FrostByte.
 */
class MusicService : Service() {

    companion object {
        private const val CH = "frostbyte_music"
        private const val NOTIF = 7
        private const val VOLUME = 0.55f
        const val ACTION_START = "com.frostbyte.gamebooster.MUSIC_START"
        const val ACTION_STOP = "com.frostbyte.gamebooster.MUSIC_STOP"

        fun start(c: Context) {
            val i = Intent(c, MusicService::class.java).setAction(ACTION_START)
            if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i) else c.startService(i)
        }

        fun stop(c: Context) = c.stopService(Intent(c, MusicService::class.java))
    }

    private var player: MediaPlayer? = null
    private var audioManager: AudioManager? = null
    private var focusRequest: AudioFocusRequest? = null
    private var focusListener: AudioManager.OnAudioFocusChangeListener? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            Prefs.setMusicEnabled(this, false)
            stopSelf()
            return START_NOT_STICKY
        }
        startMusic()
        return START_STICKY
    }

    private fun startMusic() {
        showNotification()
        if (player == null) {
            player = MediaPlayer.create(this, R.raw.ordinary_life)?.apply {
                isLooping = true
                setVolume(VOLUME, VOLUME)
            }
        }
        requestFocus()
        try { if (player?.isPlaying != true) player?.start() } catch (_: Exception) { }
    }

    private fun requestFocus() {
        val am = audioManager ?: (getSystemService(Context.AUDIO_SERVICE) as AudioManager).also { audioManager = it }
        val listener = AudioManager.OnAudioFocusChangeListener { change ->
            when (change) {
                AudioManager.AUDIOFOCUS_LOSS, AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> player?.pause()
                AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> player?.setVolume(0.2f, 0.2f)
                AudioManager.AUDIOFOCUS_GAIN -> {
                    player?.setVolume(VOLUME, VOLUME)
                    try { if (player?.isPlaying != true) player?.start() } catch (_: Exception) { }
                }
            }
        }
        focusListener = listener
        if (Build.VERSION.SDK_INT >= 26) {
            val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build(),
                )
                .setOnAudioFocusChangeListener(listener)
                .build()
            focusRequest = req
            am.requestAudioFocus(req)
        } else {
            @Suppress("DEPRECATION")
            am.requestAudioFocus(listener, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN)
        }
    }

    private fun showNotification() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(
            NotificationChannel(CH, "FrostByte Music", NotificationManager.IMPORTANCE_LOW).apply { setShowBadge(false) },
        )
        val open = PendingIntent.getActivity(
            this, 12, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val stop = PendingIntent.getService(
            this, 13, Intent(this, MusicService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val n: Notification = NotificationCompat.Builder(this, CH)
            .setSmallIcon(R.drawable.ic_stat_frost)
            .setContentTitle("My Ordinary Life")
            .setContentText("The Living Tombstone \u00B7 looping \u00B7 tap Stop to turn off")
            .setContentIntent(open)
            .addAction(R.drawable.ic_stat_frost, "Stop", stop)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
        if (Build.VERSION.SDK_INT >= 34) startForeground(NOTIF, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        else startForeground(NOTIF, n)
    }

    override fun onDestroy() {
        player?.let {
            try { if (it.isPlaying) it.stop(); it.release() } catch (_: Exception) { }
        }
        player = null
        audioManager?.let { am ->
            if (Build.VERSION.SDK_INT >= 26) focusRequest?.let { am.abandonAudioFocusRequest(it) }
            else @Suppress("DEPRECATION") focusListener?.let { am.abandonAudioFocus(it) }
        }
        focusRequest = null
        focusListener = null
        super.onDestroy()
    }
}
