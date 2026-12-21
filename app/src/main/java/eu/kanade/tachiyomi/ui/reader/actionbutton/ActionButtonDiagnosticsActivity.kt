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
            setPadding(24, 96, 24, 96)
        }
        scroll = ScrollView(this).apply { addView(output) }
        setContentView(scroll)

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

    private fun startGetevent() {
        thread(name = "getevent") {
            try {
                // newProcess is hidden in Shizuku API 13, but still available for shell commands
                val method = Shizuku::class.java.getDeclaredMethod(
                    "newProcess",
                    Array<String>::class.java,
                    Array<String>::class.java,
                    String::class.java,
                ).apply { isAccessible = true }
                fun run(vararg cmd: String) = method.invoke(null, arrayOf(*cmd), null, null) as Process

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

        fun newIntent(context: Context) = Intent(context, ActionButtonDiagnosticsActivity::class.java)
    }
}
