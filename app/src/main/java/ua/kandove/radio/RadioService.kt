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
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong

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
    private val resolveExecutor = Executors.newSingleThreadExecutor()
    private val playGeneration = AtomicLong(0L)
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
                val name = intent.getStringExtra(EXTRA_STATION_NAME).orEmpty()
                    .ifBlank { getString(R.string.default_station_name) }
                val url = intent.getStringExtra(EXTRA_STATION_URL).orEmpty().trim()
                if (url.isBlank()) {
                    // Must call startForeground before stopSelf if started via startForegroundService
                    startForegroundCompat(buildNotification(getString(R.string.notif_stopped), ""))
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
                startForegroundCompat(buildNotification(name, getString(R.string.notif_connecting)))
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
        val gen = playGeneration.incrementAndGet()

        exo.stop()
        exo.clearMediaItems()

        updateStateAndNotif(
            PlaybackState(
                isPlaying = false,
                isConnecting = true,
                isReconnecting = isRetry,
                stationName = name,
                stationUrl = url
            )
        )

        if (isPlaylistUrl(url)) {
            resolveExecutor.execute {
                val resolved = resolvePlaylistUrl(url)
                mainHandler.post {
                    if (playGeneration.get() != gen || player == null) return@post
                    if (resolved != null) {
                        playDirectUrl(resolved)
                    } else {
                        scheduleReconnect()
                    }
                }
            }
        } else {
            playDirectUrl(url)
        }
    }

    private fun playDirectUrl(streamUrl: String) {
        val exo = player ?: return
        exo.setMediaItem(MediaItem.fromUri(streamUrl))
        exo.prepare()
        exo.playWhenReady = true
    }

    private fun isPlaylistUrl(url: String): Boolean {
        val cleanPath = url.substringBefore('?').substringBefore('#').lowercase()
        return cleanPath.endsWith(".m3u") || cleanPath.endsWith(".pls")
    }

    private fun resolvePlaylistUrl(playlistUrl: String): String? {
        return try {
            var current = playlistUrl
            var connection: HttpURLConnection? = null
            var redirects = 0
            while (redirects < 5) {
                val conn = (URL(current).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 8_000
                    readTimeout = 8_000
                    instanceFollowRedirects = false
                    setRequestProperty("User-Agent", "KandoveRadio/1.0 (Android)")
                }
                val code = conn.responseCode
                if (code in 300..399) {
                    val loc = conn.getHeaderField("Location")
                    conn.disconnect()
                    if (loc.isNullOrBlank()) return null
                    current = URL(URL(current), loc).toString()
                    redirects++
                } else {
                    connection = conn
                    break
                }
            }
            val conn = connection ?: return null
            val lines = mutableListOf<String>()
            try {
                BufferedReader(InputStreamReader(conn.inputStream)).use { reader ->
                    var line = reader.readLine()
                    while (line != null && lines.size < 200) {
                        lines.add(line.trim())
                        line = reader.readLine()
                    }
                }
            } finally {
                conn.disconnect()
            }

            // If it's actually an HLS playlist served under .m3u, let ExoPlayer play it directly
            if (lines.any {
                    it.startsWith("#EXT-X-VERSION", ignoreCase = true) ||
                        it.startsWith("#EXT-X-STREAM-INF", ignoreCase = true) ||
                        it.startsWith("#EXT-X-TARGETDURATION", ignoreCase = true)
                }
            ) {
                return current
            }

            // .pls format: File1=http://...
            val plsRegex = Regex("^File\\d+\\s*=\\s*(https?://.+)$", RegexOption.IGNORE_CASE)
            for (line in lines) {
                val match = plsRegex.find(line)
                if (match != null) {
                    return match.groupValues[1].trim()
                }
            }

            // .m3u format: first non-comment URL line
            for (line in lines) {
                if (line.isBlank() || line.startsWith("#")) continue
                return if (line.startsWith("http://", ignoreCase = true) ||
                    line.startsWith("https://", ignoreCase = true)
                ) {
                    line
                } else {
                    URL(URL(current), line).toString()
                }
            }
            null
        } catch (_: Exception) {
            null
        }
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
            state.isReconnecting -> getString(R.string.notif_reconnecting)
            state.isConnecting -> getString(R.string.notif_connecting)
            state.isPlaying -> getString(R.string.notif_playing)
            else -> getString(R.string.notif_paused)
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
            getString(R.string.notif_channel_name),
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = getString(R.string.notif_channel_desc)
            setShowBadge(false)
        }
        val nm = getSystemService(NotificationManager::class.java)
        nm?.createNotificationChannel(channel)
    }

    override fun onDestroy() {
        playGeneration.incrementAndGet()
        resolveExecutor.shutdownNow()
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
