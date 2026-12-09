package ua.kandove.radio

import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat

object ShortcutHelper {

    const val STOP_SHORTCUT_ID = "kandove_stop_radio"

    fun stationShortcutId(stationId: String): String = "kandove_station_$stationId"

    fun buildStationShortcut(context: Context, station: Station): ShortcutInfoCompat {
        val intent = Intent(context, ShortcutActionActivity::class.java).apply {
            action = ShortcutActionActivity.ACTION_PLAY_STATION
            putExtra(ShortcutActionActivity.EXTRA_STATION_ID, station.id)
            putExtra(ShortcutActionActivity.EXTRA_STATION_NAME, station.name)
            putExtra(ShortcutActionActivity.EXTRA_STATION_URL, station.url)
        }
        return ShortcutInfoCompat.Builder(context, stationShortcutId(station.id))
            .setShortLabel(station.name)
            .setLongLabel(station.name)
            .setIcon(IconCompat.createWithResource(context, R.drawable.ic_radio_shortcut))
            .setIntent(intent)
            .build()
    }

    fun buildStopShortcut(context: Context): ShortcutInfoCompat {
        val label = context.getString(R.string.stop_shortcut_label)
        val intent = Intent(context, ShortcutActionActivity::class.java).apply {
            action = ShortcutActionActivity.ACTION_STOP_RADIO
        }
        return ShortcutInfoCompat.Builder(context, STOP_SHORTCUT_ID)
            .setShortLabel(label)
            .setLongLabel(label)
            .setIcon(IconCompat.createWithResource(context, R.drawable.ic_stop_shortcut))
            .setIntent(intent)
            .build()
    }

    fun pinStationShortcut(context: Context, station: Station) {
        if (!ShortcutManagerCompat.isRequestPinShortcutSupported(context)) {
            Toast.makeText(
                context,
                context.getString(R.string.toast_pin_unsupported),
                Toast.LENGTH_LONG
            ).show()
            return
        }
        val shortcut = buildStationShortcut(context, station)
        val ok = ShortcutManagerCompat.requestPinShortcut(context, shortcut, null)
        if (ok) {
            Toast.makeText(
                context,
                context.getString(R.string.toast_pin_sent, station.name),
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    fun pinStopShortcut(context: Context) {
        if (!ShortcutManagerCompat.isRequestPinShortcutSupported(context)) {
            Toast.makeText(
                context,
                context.getString(R.string.toast_pin_unsupported),
                Toast.LENGTH_LONG
            ).show()
            return
        }
        val shortcut = buildStopShortcut(context)
        val ok = ShortcutManagerCompat.requestPinShortcut(context, shortcut, null)
        if (ok) {
            Toast.makeText(
                context,
                context.getString(
                    R.string.toast_pin_sent,
                    context.getString(R.string.stop_shortcut_label)
                ),
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    fun updatePinnedStation(context: Context, station: Station) {
        try {
            ShortcutManagerCompat.updateShortcuts(
                context,
                listOf(buildStationShortcut(context, station))
            )
        } catch (_: Exception) {
        }
    }

    fun syncDynamicShortcuts(context: Context) {
        try {
            val stations = StationStore.loadAll(context)
            val list = mutableListOf<ShortcutInfoCompat>()
            list.add(buildStopShortcut(context))
            for (station in stations.take(3)) {
                list.add(buildStationShortcut(context, station))
            }
            ShortcutManagerCompat.setDynamicShortcuts(context, list)
        } catch (_: Exception) {
        }
    }
}
