package eu.kanade.tachiyomi.ui.reader.actionbutton

import android.app.Activity
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import eu.kanade.tachiyomi.ui.reader.setting.ReaderPreferences
import exh.log.xLogD
import rikka.shizuku.Shizuku
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.i18n.kmk.KMR
import java.io.BufferedReader
import java.io.InputStreamReader
import kotlin.concurrent.thread

/**
 * KMK: Reads the Honor side/action button through Shizuku.
 *
 * MagicOS never dispatches this button to apps (its swipe/zoom mode is gated behind a
 * signature|privileged permission), but the raw kernel device still emits a key pulse outside the
 * camera: KEY_MACRO19 goes DOWN when the finger touches the button and UP when it is released.
 * With Shizuku's shell rights we read /dev/input directly and turn hold/release into scrolling:
 *
 * - Finger down -> start scrolling, finger up -> stop. Hold the button to scroll a long strip.
 * - The reader's invert preference chooses the direction; speed comes from its own setting.
 *
 * Only active while the owning reader is in the foreground; the process is killed on stop.
 */
class ShizukuActionButtonReader(
    private val activity: Activity,
    private val preferences: ReaderPreferences,
    private val onHoldStart: () -> Unit,
    private val onHoldStop: () -> Unit,
) {
    private val main = Handler(Looper.getMainLooper())

    @Volatile
    private var process: Process? = null

    @Volatile
    private var reading = false

    private var holding = false

    private val watchdog = Runnable {
        if (holding) {
            holding = false
            onHoldStop()
        }
    }

    private val permissionListener = Shizuku.OnRequestPermissionResultListener { _, result ->
        if (result == PackageManager.PERMISSION_GRANTED) {
            startReading()
        } else {
            toast(activity.stringResource(KMR.strings.action_button_shizuku_denied))
        }
    }

    fun start() {
        if (reading) return
        if (!preferences.readWithActionButton.get()) return
        Shizuku.addRequestPermissionResultListener(permissionListener)
        when {
            !Shizuku.pingBinder() -> toast(activity.stringResource(KMR.strings.action_button_shizuku_missing))
            Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED -> startReading()
            else -> runCatching { Shizuku.requestPermission(REQUEST_CODE) }
        }
    }

    fun stop() {
        reading = false
        runCatching { Shizuku.removeRequestPermissionResultListener(permissionListener) }
        process?.destroy()
        process = null
        main.removeCallbacks(watchdog)
        if (holding) {
            holding = false
            main.post { onHoldStop() }
        }
    }

    private fun startReading() {
        if (reading) return
        reading = true
        thread(name = "action-button-getevent") {
            try {
                val device = resolveDevice() ?: run {
                    xLogD("ActionButton: side-press device not found")
                    return@thread
                }
                val proc = newProcess("getevent", "-l", device)
                process = proc
                BufferedReader(InputStreamReader(proc.inputStream)).useLines { lines ->
                    for (line in lines) {
                        if (!reading) break
                        handleLine(line)
                    }
                }
            } catch (e: Throwable) {
                xLogD("ActionButton: reader failed: $e")
            }
        }
    }

    /** Resolves the side-press device path by name, so it survives reboots renumbering the nodes. */
    private fun resolveDevice(): String? {
        val proc = newProcess("getevent", "-pl")
        var current: String? = null
        var found: String? = null
        BufferedReader(InputStreamReader(proc.inputStream)).useLines { lines ->
            for (line in lines) {
                val add = ADD_DEVICE.find(line)
                if (add != null) {
                    current = add.groupValues[1]
                } else if (DEVICE_NAME in line && current != null) {
                    found = current
                    break
                }
            }
        }
        runCatching { proc.destroy() }
        return found ?: FALLBACK_DEVICE
    }

    private fun handleLine(line: String) {
        if (KEY_HOLD !in line) return
        when {
            "DOWN" in line -> onDown()
            "UP" in line -> onUp()
        }
    }

    private fun onDown() {
        if (holding) return
        holding = true
        if (preferences.actionButtonDebug.get()) toast("Button down")
        main.removeCallbacks(watchdog)
        main.postDelayed(watchdog, MAX_HOLD_MS)
        main.post { onHoldStart() }
    }

    private fun onUp() {
        if (!holding) return
        holding = false
        if (preferences.actionButtonDebug.get()) toast("Button up")
        main.removeCallbacks(watchdog)
        main.post { onHoldStop() }
    }

    private fun toast(text: String) {
        main.post { Toast.makeText(activity, text, Toast.LENGTH_SHORT).show() }
    }

    private fun newProcess(vararg cmd: String): Process {
        // Shizuku.newProcess is hidden in the public API but available for shell commands.
        val method = Shizuku::class.java.getDeclaredMethod(
            "newProcess",
            Array<String>::class.java,
            Array<String>::class.java,
            String::class.java,
        ).apply { isAccessible = true }
        return method.invoke(null, arrayOf(*cmd), null, null) as Process
    }

    companion object {
        private const val REQUEST_CODE = 4713

        // Safety stop if a release event is ever missed, so scrolling cannot run away.
        private const val MAX_HOLD_MS = 12_000L
        private const val KEY_HOLD = "KEY_MACRO19"
        private const val DEVICE_NAME = "input_spb_press"
        private const val FALLBACK_DEVICE = "/dev/input/event7"
        private val ADD_DEVICE = Regex("""add device \d+: (/dev/input/event\d+)""")
    }
}
