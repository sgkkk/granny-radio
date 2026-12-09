package ua.kandove.radio

import android.app.Activity
import android.content.Context
import android.os.Build
import android.os.Bundle
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.widget.Toast

class ShortcutActionActivity : Activity() {

    companion object {
        const val ACTION_PLAY_STATION = "ua.kandove.radio.ACTION_PLAY_STATION"
        const val ACTION_STOP_RADIO = "ua.kandove.radio.ACTION_STOP_RADIO"
        const val EXTRA_STATION_ID = "station_id"
        const val EXTRA_STATION_NAME = "station_name"
        const val EXTRA_STATION_URL = "station_url"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        when (intent?.action) {
            ACTION_PLAY_STATION -> {
                val id = intent.getStringExtra(EXTRA_STATION_ID)
                val saved = StationStore.findById(this, id)
                val name = saved?.name
                    ?: intent.getStringExtra(EXTRA_STATION_NAME).orEmpty()
                        .ifBlank { getString(R.string.default_station_name) }
                val url = saved?.url ?: intent.getStringExtra(EXTRA_STATION_URL).orEmpty()

                if (url.isNotBlank()) {
                    vibrateShort()
                    RadioService.startPlaying(this, name, url)
                    Toast.makeText(this, "▶ $name", Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(this, getString(R.string.toast_station_not_found), Toast.LENGTH_SHORT).show()
                }
            }
            ACTION_STOP_RADIO -> {
                vibrateStop()
                RadioService.stopPlaying(this)
                Toast.makeText(this, getString(R.string.toast_radio_stopped), Toast.LENGTH_SHORT).show()
            }
        }

        finish()
        @Suppress("DEPRECATION")
        overridePendingTransition(0, 0)
    }

    private fun vibrateShort() {
        try {
            val vibrator = getVibrator() ?: return
            vibrator.vibrate(VibrationEffect.createOneShot(40, VibrationEffect.DEFAULT_AMPLITUDE))
        } catch (_: Exception) {
        }
    }

    private fun vibrateStop() {
        try {
            val vibrator = getVibrator() ?: return
            vibrator.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 35, 50, 35), -1))
        } catch (_: Exception) {
        }
    }

    private fun getVibrator(): Vibrator? {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val vm = getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
            vm?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
        }
    }
}
