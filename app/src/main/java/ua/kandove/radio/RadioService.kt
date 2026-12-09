package ua.kandove.radio

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import java.util.concurrent.CopyOnWriteArraySet

data class PlaybackState(
    val isPlaying: Boolean = false,
    val isConnecting: Boolean = false,
    val isReconnecting: Boolean = false,
    val stationName: String = "",
    val stationUrl: String = ""
)

class RadioService : Service() {

    companion object {
        const val ACTION_PLAY = "ua.kandove.radio.SERVICE_PLAY"
        const val ACTION_STOP = "ua.kandove.radio.SERVICE_STOP"
        const val EXTRA_STATION_NAME = "station_name"
        const val EXTRA_STATION_URL = "station_url"

        private const val CHANNEL_ID = "kandove_radio_playback"
        private const val NOTIFICATION_ID = 1001

        @Volatile
        var currentState: PlaybackState = PlaybackState()
            private set

        private val listeners = CopyOnWriteArraySet<(PlaybackState) -> Unit>()

        fun addStateListener(listener: (PlaybackState) -> Unit) {
            listeners.add(listener)
            listener(currentState)
        }

        fun removeStateListener(listener: (PlaybackState) -> Unit) {
            listeners.remove(listener)
        }

        private fun updateState(newState: PlaybackState) {
            currentState = newState
            for (listener in listeners) {
                listener(newState)
            }
        }

        fun startPlaying(context: Context, name: String, url: String) {
            val intent = Intent(context, RadioService::class.java).apply {
                action = ACTION_PLAY
                putExtra(EXTRA_STATION_NAME, name)
                putExtra(EXTRA_STATION_URL, url)
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun stopPlaying(context: Context) {
            // Calling stopService directly is completely safe even if service isn't running
            // and avoids ForegroundServiceDidNotStartInTimeException on Android 12+/13+.
            context.stopService(Intent(context, RadioService::class.java))
            updateState(PlaybackState())
        }
    }

    private var player: ExoPlayer? = null
    private val mainHandler = Handler(Looper.getMainLooper())
    private var currentName: String = ""
    private var currentUrl: String = ""
    private var retryCount = 0
    private var isWaitingForReconnect = false
    private var networkCallback: ConnectivityManager.NetworkCallback? = null

    private val reconnectRunnable = Runnable {
        if (currentUrl.isNotBlank()) {
            startStream(currentName, currentUrl, isRetry = true)
        }
    }

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        initPlayer()
        registerNetworkCallback()
    }

    private fun initPlayer() {
        val httpFactory = DefaultHttpDataSource.Factory()
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(10_000)
            .setReadTimeoutMs(15_000)
            .setUserAgent("KandoveRadio/1.0 (Android)")

        val audioAttributes = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
            .build()

        player = ExoPlayer.Builder(this)
            .setMediaSourceFactory(DefaultMediaSourceFactory(httpFactory))
            .setAudioAttributes(audioAttributes, true) // Automatic AudioFocus (pauses on calls)
            .setHandleAudioBecomingNoisy(true)         // Pause if headphones unplugged
            .setWakeMode(C.WAKE_MODE_NETWORK)          // Keep CPU + Wi-Fi alive while playing
            .build()
            .apply {
                addListener(object : Player.Listener {
                    override fun onPlaybackStateChanged(playbackState: Int) {
                        when (playbackState) {
                            Player.STATE_BUFFERING -> {
                                if (currentUrl.isNotBlank()) {
                                    updateStateAndNotif(
                                        PlaybackState(
                                            isPlaying = false,
                                            isConnecting = true,
                                            isReconnecting = isWaitingForReconnect,
                                            stationName = currentName,
                                            stationUrl = currentUrl
                                        )
                                    )
                                }
                            }
                            Player.STATE_READY -> {
                                retryCount = 0
                                isWaitingForReconnect = false
                                mainHandler.removeCallbacks(reconnectRunnable)
                                updateStateAndNotif(
                                    PlaybackState(
                                        isPlaying = playWhenReady,
                                        isConnecting = false,
                                        isReconnecting = false,
                                        stationName = currentName,
                                        stationUrl = currentUrl
                                    )
                                )
                            }
                            Player.STATE_ENDED -> {
                                // Live radio streams shouldn't end; try to reconnect
                                scheduleReconnect()
                            }
                            Player.STATE_IDLE -> Unit
                        }
                    }

                    override fun onPlayerError(error: PlaybackException) {
                        scheduleReconnect()
                    }
                })
            }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_PLAY -> {
                val name = intent.getStringExtra(EXTRA_STATION_NAME).orEmpty().ifBlank { "Радіо" }
                val url = intent.getStringExtra(EXTRA_STATION_URL).orEmpty().trim()
                if (url.isBlank()) {
                    // Must call startForeground before stopSelf if started via startForegroundService
                    startForegroundCompat(buildNotification("Вимкнено", ""))
                    stopSelf()
                    return START_NOT_STICKY
                }
                currentName = name
                currentUrl = url
                retryCount = 0
                isWaitingForReconnect = false
                mainHandler.removeCallbacks(reconnectRunnable)

                val state = PlaybackState(
                    isPlaying = false,
                    isConnecting = true,
                    isReconnecting = false,
                    stationName = name,
                    stationUrl = url
                )
                updateState(state)
                startForegroundCompat(buildNotification(name, "Підключення…"))
                startStream(name, url, isRetry = false)
            }
            else -> {
                if (currentUrl.isBlank()) {
                    stopSelf()
                }
            }
        }
        return START_NOT_STICKY
    }

    private fun startStream(name: String, url: String, isRetry: Boolean) {
        val exo = player ?: return
        exo.stop()
        exo.clearMediaItems()
        exo.setMediaItem(MediaItem.fromUri(url))
        exo.prepare()
        exo.playWhenReady = true

        updateStateAndNotif(
            PlaybackState(
                isPlaying = false,
                isConnecting = true,
                isReconnecting = isRetry,
                stationName = name,
                stationUrl = url
            )
        )
    }

    private fun scheduleReconnect() {
        if (currentUrl.isBlank()) return
        isWaitingForReconnect = true
        retryCount++
        val delayMs = when (retryCount) {
            1 -> 3_000L
            2 -> 5_000L
            3 -> 8_000L
            else -> 10_000L
        }
        updateStateAndNotif(
            PlaybackState(
                isPlaying = false,
                isConnecting = false,
                isReconnecting = true,
                stationName = currentName,
                stationUrl = currentUrl
            )
        )
        mainHandler.removeCallbacks(reconnectRunnable)
        mainHandler.postDelayed(reconnectRunnable, delayMs)
    }

    private fun registerNetworkCallback() {
        try {
            val cm = getSystemService(ConnectivityManager::class.java) ?: return
            val callback = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    mainHandler.post {
                        if (isWaitingForReconnect && currentUrl.isNotBlank()) {
                            mainHandler.removeCallbacks(reconnectRunnable)
                            startStream(currentName, currentUrl, isRetry = true)
                        }
                    }
                }
            }
            cm.registerDefaultNetworkCallback(callback)
            networkCallback = callback
        } catch (_: Exception) {
            // Safe fallback: timer-based reconnect still works
        }
    }

    private fun updateStateAndNotif(state: PlaybackState) {
        updateState(state)
        val statusText = when {
            state.isReconnecting -> "Перепідключення…"
            state.isConnecting -> "Підключення…"
            state.isPlaying -> "Грає зараз"
            else -> "Пауза"
        }
        val nm = getSystemService(NotificationManager::class.java)
        nm?.notify(NOTIFICATION_ID, buildNotification(state.stationName, statusText))
    }

    private fun startForegroundCompat(notification: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun buildNotification(title: String, subtitle: String): Notification {
        val openAppIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, RadioService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notif_radio)
            .setContentTitle(title.ifBlank { getString(R.string.app_name) })
            .setContentText(subtitle)
            .setOngoing(true)
            .setSilent(true)
            .setContentIntent(openAppIntent)
            .addAction(0, getString(R.string.stop_shortcut_label), stopIntent)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    private fun createNotificationChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Відтворення радіо",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Показує активну радіостанцію та кнопку вимкнення"
            setShowBadge(false)
        }
        val nm = getSystemService(NotificationManager::class.java)
        nm?.createNotificationChannel(channel)
    }

    override fun onDestroy() {
        mainHandler.removeCallbacks(reconnectRunnable)
        networkCallback?.let { cb ->
            try {
                getSystemService(ConnectivityManager::class.java)?.unregisterNetworkCallback(cb)
            } catch (_: Exception) {
            }
        }
        networkCallback = null
        player?.release()
        player = null
        currentUrl = ""
        currentName = ""
        stopForeground(STOP_FOREGROUND_REMOVE)
        updateState(PlaybackState())
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
