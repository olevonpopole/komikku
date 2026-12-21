package eu.kanade.tachiyomi.ui.reader.actionbutton

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.hardware.Sensor
import android.hardware.SensorManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.Button
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import rikka.shizuku.Shizuku
import java.io.BufferedReader
import java.io.InputStreamReader
import kotlin.concurrent.thread

/**
 * KMK: Test-only diagnostics for vendor side buttons. Lists all sensors and, through Shizuku,
 * streams raw kernel input events (`getevent -lt`), which show whether a button gesture exists as
 * an input event at all, even when the system never dispatches it to apps.
 */
class ActionButtonDiagnosticsActivity : Activity() {

    private lateinit var output: TextView
    private lateinit var scroll: ScrollView
    private val main = Handler(Looper.getMainLooper())
    private var process: Process? = null

    private val permissionListener = Shizuku.OnRequestPermissionResultListener { _, result ->
        if (result == PackageManager.PERMISSION_GRANTED) startGetevent() else append("Shizuku permission denied")
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        output = TextView(this).apply {
            typeface = Typeface.MONOSPACE
            textSize = 11f
            setTextIsSelectable(true)
            setPadding(8, 8, 8, 96)
        }
        scroll = ScrollView(this).apply { addView(output) }

        // Shell over Shizuku: presets for finding the driver switch that enables swipe reporting
        val command = EditText(this).apply {
            hint = "shell command"
            textSize = 12f
            typeface = Typeface.MONOSPACE
        }
        val presets = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        PRESETS.forEach { (label, cmd) ->
            presets.addView(
                Button(this).apply {
                    text = label
                    isAllCaps = false
                    setOnClickListener { command.setText(cmd) }
                },
            )
        }
        val actions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(
                Button(this@ActionButtonDiagnosticsActivity).apply {
                    text = "Run"
                    setOnClickListener { runShell(command.text.toString()) }
                },
            )
            addView(
                Button(this@ActionButtonDiagnosticsActivity).apply {
                    text = "Clear"
                    setOnClickListener { output.text = "" }
                },
            )
            addView(
                Button(this@ActionButtonDiagnosticsActivity).apply {
                    text = "Copy all"
                    setOnClickListener {
                        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                        clipboard.setPrimaryClip(android.content.ClipData.newPlainText("diagnostics", output.text))
                    }
                },
            )
        }
        setContentView(
            LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(16, 96, 16, 0)
                addView(HorizontalScrollView(this@ActionButtonDiagnosticsActivity).apply { addView(presets) })
                addView(command)
                addView(actions)
                addView(scroll, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
            },
        )

        append("== Sensors ==")
        val sensors = (getSystemService(Context.SENSOR_SERVICE) as SensorManager).getSensorList(Sensor.TYPE_ALL)
        sensors.forEach { append("${it.type} ${it.stringType} | ${it.name} | ${it.vendor}") }

        append("\n== getevent (Shizuku) ==")
        append("Do not touch the screen. Swipe and press the action button now.\n")
        Shizuku.addRequestPermissionResultListener(permissionListener)
        when {
            !Shizuku.pingBinder() -> append("Shizuku is not running")
            Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED -> startGetevent()
            else -> Shizuku.requestPermission(REQUEST_CODE)
        }
    }

    private fun newProcess(vararg cmd: String): Process {
        // newProcess is hidden in Shizuku API 13, but still available for shell commands
        val method = Shizuku::class.java.getDeclaredMethod(
            "newProcess",
            Array<String>::class.java,
            Array<String>::class.java,
            String::class.java,
        ).apply { isAccessible = true }
        return method.invoke(null, arrayOf(*cmd), null, null) as Process
    }

    private fun runShell(cmd: String) {
        if (cmd.isBlank()) return
        append("\n$ $cmd")
        thread(name = "shell") {
            try {
                val proc = newProcess("sh", "-c", "$cmd 2>&1")
                BufferedReader(InputStreamReader(proc.inputStream)).useLines { lines -> lines.forEach(::append) }
                append("[exit ${proc.waitFor()}]")
            } catch (e: Throwable) {
                append("failed: $e")
            }
        }
    }

    private fun startGetevent() {
        thread(name = "getevent") {
            try {
                fun run(vararg cmd: String) = newProcess(*cmd)

                append("== Input devices (getevent -pl) ==")
                val info = run("getevent", "-pl")
                BufferedReader(InputStreamReader(info.inputStream)).useLines { lines -> lines.forEach(::append) }
                info.waitFor()

                append("\n== Live events (do not touch the screen) ==")
                val proc = run("getevent", "-lt")
                process = proc
                BufferedReader(InputStreamReader(proc.inputStream)).useLines { lines ->
                    lines.forEach { line ->
                        // Skip startup device list and frame separators; keep ABS axes this time
                        if ("SYN_REPORT" !in line && "add device" !in line && "  name:" !in line) append(line)
                    }
                }
                append("getevent exited: ${proc.waitFor()}")
            } catch (e: Throwable) {
                append("getevent failed: $e")
            }
        }
    }

    private fun append(line: String) {
        main.post {
            output.append(line + "\n")
            scroll.post { scroll.fullScroll(ScrollView.FOCUS_DOWN) }
        }
    }

    override fun onDestroy() {
        Shizuku.removeRequestPermissionResultListener(permissionListener)
        process?.destroy()
        super.onDestroy()
    }

    companion object {
        private const val REQUEST_CODE = 4711

        private const val SPB_SNAPSHOT =
            "for f in $(find /sys -ipath '*spb*' -type f 2>/dev/null | head -300); " +
                "do echo \"\$f=$(head -c 120 \$f 2>/dev/null | tr '\\n' ' ')\"; done"

        private val PRESETS = listOf(
            "event7 driver" to "ls -la /sys/class/input/event7/device/ /sys/class/input/event8/device/; " +
                "readlink -f /sys/class/input/event7/device/device",
            "find spb" to "find /sys /proc /dev -iname '*spb*' 2>/dev/null | head -150",
            "spb values" to SPB_SNAPSHOT,
            "values in 10s" to "sleep 10; $SPB_SNAPSHOT",
            "services" to "service list | grep -iE 'spb|key|button|side|press|slide'",
            "props" to "getprop | grep -iE 'spb|sidekey|side_key|camerakey|slide|press'",
            "processes" to "ps -A | grep -iE 'spb|key|button|slide|press|honor|hihonor' | head -60",
            "settings" to "settings list system | grep -iE 'spb|key|button|slide'; " +
                "settings list secure | grep -iE 'spb|key|button|slide'; " +
                "settings list global | grep -iE 'spb|key|button|slide'",
        )

        fun newIntent(context: Context) = Intent(context, ActionButtonDiagnosticsActivity::class.java)
    }
}
