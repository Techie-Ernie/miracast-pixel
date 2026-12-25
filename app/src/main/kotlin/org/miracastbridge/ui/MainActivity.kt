package org.miracastbridge.ui

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.InputType
import android.view.View
import android.view.WindowManager
import android.widget.EditText
import android.widget.FrameLayout
import org.miracastbridge.App
import org.miracastbridge.CastLog
import org.miracastbridge.R
import org.miracastbridge.cast.CastOptions
import org.miracastbridge.cast.CastService
import org.miracastbridge.cast.CastState
import org.miracastbridge.cast.Quality
import org.miracastbridge.databinding.ActivityMainBinding
import org.miracastbridge.databinding.ItemReceiverBinding
import org.miracastbridge.discovery.Receiver

/** The whole user interface. [render] draws it from the state in [App], so nothing here can go stale. */
class MainActivity : Activity() {
    private val app get() = application as App
    private lateinit var views: ActivityMainBinding
    private val main = Handler(Looper.getMainLooper())
    private val settings by lazy { getSharedPreferences("settings", MODE_PRIVATE) }

    private var switchingOn = false
    private var switchProblem: String? = null
    private var shownReceivers: List<Receiver>? = null
    private var couldScan = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        views = ActivityMainBinding.inflate(layoutInflater)
        setContentView(views.root)

        views.disconnect.setOnClickListener { CastService.stop(this) }
        views.enterAddress.setOnClickListener { askForAddress() }
        views.useShizuku.setOnClickListener { switchOn(app.sourceMode::viaShizuku) }
        views.useRoot.setOnClickListener { switchOn(app.sourceMode::viaRoot) }
        views.useAdb.setOnClickListener { showAdbCommand() }
        views.appSettings.setOnClickListener {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
        }
        views.copyLog.setOnClickListener { copy(CastLog.text()) }

        views.quality.setSelection(settings.getInt(QUALITY, 0))
        views.sound.isChecked = settings.getBoolean(SOUND, true)

        val missing = arrayOf(Manifest.permission.NEARBY_WIFI_DEVICES, Manifest.permission.POST_NOTIFICATIONS).filterNot(::isGranted)
        if (missing.isNotEmpty() && savedInstanceState == null) requestPermissions(missing.toTypedArray(), REQUEST_BASICS)
    }

    override fun onStart() {
        super.onStart()
        app.onChanged = ::render
        app.lan.start()
        startWifiDirect()
        render()
    }

    override fun onStop() {
        super.onStop()
        main.removeCallbacksAndMessages(null)
        app.onChanged = {}
        app.lan.stop()
        app.p2p.stopDiscovery()
        settings.edit().putInt(QUALITY, views.quality.selectedItemPosition).putBoolean(SOUND, views.sound.isChecked).apply()
    }

    private fun startWifiDirect() {
        if (!isGranted(Manifest.permission.NEARBY_WIFI_DEVICES)) return
        app.p2p.open()
        app.restoreSourceMode()
        keepDiscovering()
    }

    /** Android ends each Wi-Fi Direct scan after two minutes. */
    private fun keepDiscovering() {
        if (app.castState is CastState.Idle) app.p2p.discover()
        main.postDelayed(::keepDiscovering, RESCAN_MS)
    }

    // ---- Drawing ----

    private fun render() {
        val state = app.castState
        val idle = state is CastState.Idle
        // A Wi-Fi Direct session or a break in Wi-Fi ends the scan, so do not wait for the next regular one.
        val canScan = idle && app.p2p.isAvailable
        if (canScan && !couldScan) main.postDelayed(app.p2p::discover, RESCAN_SOON_MS)
        couldScan = canScan
        views.chooser.visibility = visibleIf(idle)
        views.session.visibility = visibleIf(!idle)
        val message = (state as? CastState.Idle)?.message
        views.message.visibility = visibleIf(message != null)
        views.message.text = message

        when (state) {
            is CastState.Idle -> Unit
            is CastState.Connecting -> {
                views.sessionTitle.text = getString(R.string.connecting_to, state.receiverName)
                views.sessionDetail.setText(
                    when (state.step) {
                        CastState.Step.REACHING_RECEIVER -> R.string.step_reaching
                        CastState.Step.WAITING_FOR_RECEIVER -> R.string.step_waiting
                        CastState.Step.NEGOTIATING -> R.string.step_negotiating
                    },
                )
                views.disconnect.setText(R.string.cancel)
            }
            is CastState.Casting -> {
                views.sessionTitle.text = getString(R.string.casting_to, state.receiverName)
                views.sessionDetail.text = state.format
                views.disconnect.setText(R.string.disconnect)
            }
        }
        renderReceivers(app.lan.receivers + app.p2p.receivers)
        renderWifiDirect()
    }

    private fun renderReceivers(receivers: List<Receiver>) {
        views.noReceivers.visibility = visibleIf(receivers.isEmpty())
        // Leaving unchanged rows alone keeps a finger or a screen reader on the right one.
        if (receivers == shownReceivers) return
        shownReceivers = receivers
        views.receivers.removeAllViews()
        for (receiver in receivers) {
            val row = ItemReceiverBinding.inflate(layoutInflater, views.receivers, true)
            row.name.text = receiver.name
            // Any device can claim any name, so show the address as well.
            row.route.text = if (receiver is Receiver.Lan) getString(R.string.over_lan, receiver.address.hostString) else getString(R.string.over_wifi_direct)
            row.root.setOnClickListener { castTo(receiver) }
        }
    }

    private fun renderWifiDirect() {
        val p2p = app.p2p
        val on = p2p.isSourceMode
        val allowed = isGranted(Manifest.permission.NEARBY_WIFI_DEVICES)
        views.appSettings.visibility = visibleIf(p2p.isSupported && !allowed)
        views.wifiDirectButtons.visibility = visibleIf(p2p.isAvailable && !on && !switchingOn)
        views.useShizuku.visibility = visibleIf(app.sourceMode.isShizukuRunning)
        views.wifiDirectStatus.text = when {
            !p2p.isSupported -> getString(R.string.wifi_direct_unsupported)
            !allowed -> getString(R.string.nearby_denied)
            !p2p.isAvailable -> getString(R.string.wifi_direct_unavailable)
            on -> getString(R.string.wifi_direct_on)
            switchingOn -> getString(R.string.wifi_direct_working)
            else -> listOfNotNull(switchProblem?.let { getString(R.string.wifi_direct_failed, it) }, getString(R.string.wifi_direct_off)).joinToString("\n\n")
        }
    }

    // ---- Wi-Fi Direct source mode ----

    private fun switchOn(route: ((String?) -> Unit) -> Unit) {
        switchingOn = true
        render()
        route { problem ->
            switchingOn = false
            switchProblem = problem
            app.p2p.refreshSourceMode()
            render()
        }
    }

    private fun showAdbCommand() {
        val command = app.sourceMode.shellCommand
        AlertDialog.Builder(this)
            .setTitle(R.string.adb_title)
            .setMessage(getString(R.string.adb_text, command))
            .setPositiveButton(R.string.copy) { _, _ -> copy(command) }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    // ---- Starting a cast: receiver, then sound permission, then screen capture consent ----

    private fun askForAddress() {
        val input = EditText(this).apply {
            setHint(R.string.address_hint)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            setText(settings.getString(ADDRESS, ""))
            setSelectAllOnFocus(true)
        }
        val margin = (24 * resources.displayMetrics.density).toInt()
        val frame = FrameLayout(this).apply { setPadding(margin, 0, margin, 0); addView(input) }
        val dialog = AlertDialog.Builder(this).setTitle(R.string.enter_address).setView(frame)
            .setPositiveButton(R.string.connect, null).setNegativeButton(R.string.cancel, null).create()
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
        dialog.show()
        // Set after show() so that a wrong address does not close the dialog.
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val receiver = Receiver.fromUserInput(input.text.toString())
            if (receiver == null) {
                input.error = getString(R.string.address_invalid)
            } else {
                settings.edit().putString(ADDRESS, input.text.toString().trim()).apply()
                dialog.dismiss()
                castTo(receiver)
            }
        }
    }

    private fun castTo(receiver: Receiver) {
        if (receiver is Receiver.WifiDirect && !app.p2p.isSourceMode) {
            // The TV would let the phone join and then refuse to talk to it.
            app.castState = CastState.Idle(getString(R.string.wifi_direct_needed, receiver.name))
            return
        }
        app.chosen = receiver
        if (views.sound.isChecked && !isGranted(Manifest.permission.RECORD_AUDIO)) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQUEST_AUDIO)
        } else {
            askForScreen()
        }
    }

    private fun askForScreen() {
        val manager = getSystemService(MediaProjectionManager::class.java)
        // Miracast mirrors the screen, so do not offer to share a single app where that can be avoided.
        val request = if (Build.VERSION.SDK_INT >= 34) manager.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())
        else manager.createScreenCaptureIntent()
        @Suppress("DEPRECATION") // The replacement needs AndroidX.
        startActivityForResult(request, REQUEST_SCREEN)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        when (requestCode) {
            REQUEST_BASICS -> { startWifiDirect(); render() }
            // Without the permission the cast still works, silently.
            REQUEST_AUDIO -> if (app.chosen != null) askForScreen()
        }
    }

    @Deprecated("The replacement needs AndroidX")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        if (requestCode != REQUEST_SCREEN) return
        val receiver = app.chosen
        app.chosen = null
        if (resultCode != RESULT_OK || data == null) return
        if (receiver == null) {
            // Android restarted the app behind its own dialog.
            app.castState = CastState.Idle(getString(R.string.choose_again))
            return
        }
        val options = CastOptions(Quality.entries[views.quality.selectedItemPosition], views.sound.isChecked && isGranted(Manifest.permission.RECORD_AUDIO))
        CastService.start(this, receiver, options, resultCode, data)
    }

    // ---- Small things ----

    private fun copy(text: String) = getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(getString(R.string.app_name), text))
    private fun isGranted(permission: String) = checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
    private fun visibleIf(condition: Boolean) = if (condition) View.VISIBLE else View.GONE

    private companion object {
        const val REQUEST_BASICS = 1
        const val REQUEST_AUDIO = 2
        const val REQUEST_SCREEN = 3
        const val QUALITY = "quality"
        const val SOUND = "sound"
        const val ADDRESS = "address"
        const val RESCAN_MS = 60_000L
        const val RESCAN_SOON_MS = 2_000L
    }
}
