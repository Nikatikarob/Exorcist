package com.exorcist.app.ui

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Bundle
import android.view.WindowManager
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.exorcist.app.core.ProbeTests
import com.exorcist.app.databinding.ActivityProbeTestsBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class ProbeTestsActivity : AppCompatActivity() {

    private lateinit var b: ActivityProbeTestsBinding
    private val report = StringBuilder()
    private var busy = false

    companion object { private const val REQ = 601 }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityProbeTestsBinding.inflate(layoutInflater)
        setContentView(b.root)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        b.btnStereo.setOnClickListener { withMic { runTest("СТЕРЕО") { p -> ProbeTests.stereoTest(p) } } }
        b.btnLow.setOnClickListener { withMic { runTest("НИЗЫ") { p -> ProbeTests.lowFreqTest(p) } } }
        b.btnSar.setOnClickListener { runTest("SAR") { p -> ProbeTests.vendorTest(this, p) } }
        b.btnArcore.setOnClickListener {
            if (busy) return@setOnClickListener
            append(ProbeTests.arcoreProbe(this))
            status("ARCORE ГОТОВО", "#7CFF3D")
        }

        b.btnCopy.setOnClickListener {
            if (report.isEmpty()) {
                Toast.makeText(this, "Отчётов пока нет", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("tests", report.toString()))
            Toast.makeText(this, "Скопировано", Toast.LENGTH_SHORT).show()
        }
        b.btnBack.setOnClickListener { finish() }
    }

    private fun status(text: String, color: String) {
        b.tvStatus.text = text
        b.tvStatus.setTextColor(Color.parseColor(color))
    }

    private fun append(s: String) {
        report.append(s)
        report.append("\n")
        b.tvReport.text = report.toString()
    }

    private fun withMic(action: () -> Unit) {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            action()
        } else {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.RECORD_AUDIO), REQ)
        }
    }

    override fun onRequestPermissionsResult(rc: Int, p: Array<out String>, g: IntArray) {
        super.onRequestPermissionsResult(rc, p, g)
        if (rc == REQ && g.isNotEmpty() && g[0] == PackageManager.PERMISSION_GRANTED) {
            Toast.makeText(this, "Разрешение есть. Нажми тест снова", Toast.LENGTH_LONG).show()
        }
    }

    private fun runTest(name: String, work: ((String) -> Unit) -> String) {
        if (busy) {
            Toast.makeText(this, "Дождись окончания текущего теста", Toast.LENGTH_SHORT).show()
            return
        }
        busy = true
        status("ИДЁТ $name · НЕ ТРОГАЙ КНОПКИ", "#FFB020")
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                try {
                    work { msg -> runOnUiThread { status(msg, "#00E5C0") } }
                } catch (e: Exception) {
                    "ОШИБКА $name: ${e.message}\n"
                }
            }
            append(result)
            busy = false
            status("$name ГОТОВО · можно копировать", "#7CFF3D")
        }
    }
}
