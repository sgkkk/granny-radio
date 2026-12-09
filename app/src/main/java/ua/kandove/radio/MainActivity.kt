package ua.kandove.radio

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

class MainActivity : Activity() {

    private lateinit var statusText: TextView
    private lateinit var stopButton: Button
    private lateinit var batteryBannerButton: Button
    private lateinit var stationsContainer: LinearLayout

    private val stateListener: (PlaybackState) -> Unit = { state ->
        runOnUiThread { renderPlaybackState(state) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(buildUi())
        requestNotificationPermissionIfNeeded()
        ShortcutHelper.syncDynamicShortcuts(this)
        refreshStations()
    }

    override fun onStart() {
        super.onStart()
        RadioService.addStateListener(stateListener)
        updateBatteryBanner()
    }

    override fun onStop() {
        RadioService.removeStateListener(stateListener)
        super.onStop()
    }

    private fun buildUi(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#121212"))
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        // Header
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#1B5E20"))
            setPadding(dp(16), dp(18), dp(16), dp(16))
        }
        val title = TextView(this).apply {
            text = getString(R.string.app_name)
            textSize = 22f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
        }
        statusText = TextView(this).apply {
            text = getString(R.string.status_stopped)
            textSize = 15f
            setTextColor(Color.parseColor("#C8E6C9"))
            setPadding(0, dp(4), 0, 0)
        }
        header.addView(title)
        header.addView(statusText)
        root.addView(header)

        // Scrollable body
        val scroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(14), dp(14), dp(24))
        }

        // Big STOP button
        stopButton = makeStyledButton(
            label = getString(R.string.btn_stop_radio),
            bgColor = Color.parseColor("#C62828"),
            textColor = Color.WHITE,
            textSizeSp = 17f
        ).apply {
            setOnClickListener {
                RadioService.stopPlaying(this@MainActivity)
                Toast.makeText(this@MainActivity, getString(R.string.toast_radio_stopped), Toast.LENGTH_SHORT).show()
            }
        }
        content.addView(stopButton, marginBottomParams(dp(10)))

        // Top controls: Add Station + Pin Stop Shortcut
        val addBtn = makeStyledButton(
            label = getString(R.string.btn_add_station),
            bgColor = Color.parseColor("#2E7D32"),
            textColor = Color.WHITE,
            textSizeSp = 16f
        ).apply {
            setOnClickListener { showStationDialog(null) }
        }
        content.addView(addBtn, marginBottomParams(dp(8)))

        val pinStopBtn = makeStyledButton(
            label = getString(R.string.btn_pin_stop),
            bgColor = Color.parseColor("#424242"),
            textColor = Color.WHITE,
            textSizeSp = 15f
        ).apply {
            setOnClickListener { ShortcutHelper.pinStopShortcut(this@MainActivity) }
        }
        content.addView(pinStopBtn, marginBottomParams(dp(10)))

        // Battery optimization banner (visible only if needed)
        batteryBannerButton = makeStyledButton(
            label = getString(R.string.btn_battery_opt),
            bgColor = Color.parseColor("#E65100"),
            textColor = Color.WHITE,
            textSizeSp = 14f
        ).apply {
            visibility = View.GONE
            setOnClickListener { requestIgnoreBatteryOptimizations() }
        }
        content.addView(batteryBannerButton, marginBottomParams(dp(14)))

        // Section label
        val sectionTitle = TextView(this).apply {
            text = getString(R.string.section_my_stations)
            textSize = 15f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#B0BEC5"))
            setPadding(dp(2), dp(4), 0, dp(8))
        }
        content.addView(sectionTitle)

        stationsContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        content.addView(stationsContainer)

        scroll.addView(content)
        root.addView(scroll)
        return root
    }

    private fun renderPlaybackState(state: PlaybackState) {
        statusText.text = when {
            state.isReconnecting -> getString(R.string.status_reconnecting, state.stationName)
            state.isConnecting -> getString(R.string.status_connecting, state.stationName)
            state.isPlaying -> getString(R.string.status_playing, state.stationName)
            else -> getString(R.string.status_stopped)
        }
        val active = state.isPlaying || state.isConnecting || state.isReconnecting
        stopButton.alpha = if (active) 1.0f else 0.7f
    }

    private fun refreshStations() {
        stationsContainer.removeAllViews()
        val stations = StationStore.loadAll(this)
        if (stations.isEmpty()) {
            val empty = TextView(this).apply {
                text = getString(R.string.empty_stations_hint)
                textSize = 15f
                setTextColor(Color.parseColor("#9E9E9E"))
                setPadding(dp(8), dp(12), dp(8), dp(12))
            }
            stationsContainer.addView(empty)
            return
        }

        for (station in stations) {
            stationsContainer.addView(buildStationCard(station), marginBottomParams(dp(10)))
        }
    }

    private fun buildStationCard(station: Station): View {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(12))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#1E1E1E"))
                cornerRadius = dp(10).toFloat()
            }
        }

        val nameView = TextView(this).apply {
            text = station.name
            textSize = 18f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
        }
        val urlView = TextView(this).apply {
            text = station.url
            textSize = 12f
            setTextColor(Color.parseColor("#90A4AE"))
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, dp(2), 0, dp(10))
        }
        card.addView(nameView)
        card.addView(urlView)

        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val playBtn = makeStyledButton(getString(R.string.btn_play), Color.parseColor("#2E7D32"), Color.WHITE, 14f).apply {
            setOnClickListener {
                RadioService.startPlaying(this@MainActivity, station.name, station.url)
            }
        }
        val pinBtn = makeStyledButton(getString(R.string.btn_pin), Color.parseColor("#1565C0"), Color.WHITE, 14f).apply {
            setOnClickListener {
                ShortcutHelper.pinStationShortcut(this@MainActivity, station)
            }
        }
        val editBtn = makeStyledButton("✎", Color.parseColor("#424242"), Color.WHITE, 15f).apply {
            setOnClickListener { showStationDialog(station) }
        }
        val deleteBtn = makeStyledButton("🗑", Color.parseColor("#6D1B1B"), Color.WHITE, 15f).apply {
            setOnClickListener { confirmDelete(station) }
        }

        btnRow.addView(playBtn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginEnd = dp(6)
        })
        btnRow.addView(pinBtn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginEnd = dp(6)
        })
        btnRow.addView(editBtn, LinearLayout.LayoutParams(dp(46), ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            marginEnd = dp(6)
        })
        btnRow.addView(deleteBtn, LinearLayout.LayoutParams(dp(46), ViewGroup.LayoutParams.WRAP_CONTENT))

        card.addView(btnRow)
        return card
    }

    private fun showStationDialog(existing: Station?) {
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(14), dp(20), dp(8))
        }

        val nameLabel = TextView(this).apply {
            text = getString(R.string.label_station_name)
            textSize = 14f
        }
        val nameInput = EditText(this).apply {
            hint = getString(R.string.hint_station_name)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            setText(existing?.name.orEmpty())
        }

        val urlLabel = TextView(this).apply {
            text = getString(R.string.label_station_url)
            textSize = 14f
            setPadding(0, dp(10), 0, 0)
        }
        val urlInput = EditText(this).apply {
            hint = getString(R.string.hint_station_url)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            setText(existing?.url.orEmpty())
        }

        layout.addView(nameLabel)
        layout.addView(nameInput)
        layout.addView(urlLabel)
        layout.addView(urlInput)

        val dialog = AlertDialog.Builder(this)
            .setTitle(
                if (existing == null) getString(R.string.dialog_new_station)
                else getString(R.string.dialog_edit_station)
            )
            .setView(layout)
            .setPositiveButton(getString(R.string.btn_save), null)
            .setNegativeButton(getString(R.string.btn_cancel), null)
            .create()

        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val name = nameInput.text.toString().trim()
                val url = urlInput.text.toString().trim()
                if (name.isBlank()) {
                    Toast.makeText(this, getString(R.string.error_empty_name), Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                if (!url.startsWith("http://", ignoreCase = true) &&
                    !url.startsWith("https://", ignoreCase = true)
                ) {
                    Toast.makeText(this, getString(R.string.error_invalid_url), Toast.LENGTH_LONG).show()
                    return@setOnClickListener
                }

                if (existing == null) {
                    StationStore.add(this, name, url)
                } else {
                    val updated = StationStore.update(this, existing.id, name, url)
                    if (updated != null) {
                        ShortcutHelper.updatePinnedStation(this, updated)
                    }
                }
                ShortcutHelper.syncDynamicShortcuts(this)
                refreshStations()
                dialog.dismiss()
            }
        }
        dialog.show()
    }

    private fun confirmDelete(station: Station) {
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.dialog_delete_title))
            .setMessage(getString(R.string.dialog_delete_message, station.name))
            .setPositiveButton(getString(R.string.btn_delete)) { _, _ ->
                StationStore.delete(this, station.id)
                ShortcutHelper.syncDynamicShortcuts(this)
                refreshStations()
            }
            .setNegativeButton(getString(R.string.btn_cancel), null)
            .show()
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 100)
            }
        }
    }

    private fun updateBatteryBanner() {
        val pm = getSystemService(PowerManager::class.java)
        val ignoring = pm?.isIgnoringBatteryOptimizations(packageName) == true
        batteryBannerButton.visibility = if (ignoring) View.GONE else View.VISIBLE
    }

    @SuppressLint("BatteryLife")
    private fun requestIgnoreBatteryOptimizations() {
        try {
            val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                data = Uri.parse("package:$packageName")
            }
            startActivity(intent)
        } catch (_: Exception) {
            try {
                startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            } catch (_: Exception) {
            }
        }
    }

    private fun makeStyledButton(
        label: String,
        bgColor: Int,
        textColor: Int,
        textSizeSp: Float
    ): Button {
        return Button(this).apply {
            text = label
            textSize = textSizeSp
            isAllCaps = false
            setTextColor(textColor)
            setPadding(dp(12), dp(12), dp(12), dp(12))
            minimumHeight = dp(48)
            background = GradientDrawable().apply {
                setColor(bgColor)
                cornerRadius = dp(8).toFloat()
            }
        }
    }

    private fun marginBottomParams(bottomPx: Int): LinearLayout.LayoutParams {
        return LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply {
            bottomMargin = bottomPx
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
