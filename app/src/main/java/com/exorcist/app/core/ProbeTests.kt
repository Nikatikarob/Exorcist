package com.exorcist.app.core

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.util.Log
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

private class TestFft(private val n: Int) {
    private val cosT = DoubleArray(n / 2)
    private val sinT = DoubleArray(n / 2)
    private val rev = IntArray(n)

    init {
        for (i in 0 until n / 2) {
            cosT[i] = cos(-2.0 * Math.PI * i / n)
            sinT[i] = sin(-2.0 * Math.PI * i / n)
        }
        var bits = 0
        while ((1 shl bits) < n) bits++
        for (i in 0 until n) {
            var x = i
            var r = 0
            for (b in 0 until bits) {
                r = (r shl 1) or (x and 1)
                x = x shr 1
            }
            rev[i] = r
        }
    }

    fun forward(re: DoubleArray, im: DoubleArray) {
        for (i in 0 until n) {
            val j = rev[i]
            if (j > i) {
                var t = re[i]; re[i] = re[j]; re[j] = t
                t = im[i]; im[i] = im[j]; im[j] = t
            }
        }
        var size = 2
        while (size <= n) {
            val half = size / 2
            val step = n / size
            var i = 0
            while (i < n) {
                var j = i
                var k = 0
                while (j < i + half) {
                    val l = j + half
                    val tr = re[l] * cosT[k] - im[l] * sinT[k]
                    val ti = re[l] * sinT[k] + im[l] * cosT[k]
                    re[l] = re[j] - tr
                    im[l] = im[j] - ti
                    re[j] += tr
                    im[j] += ti
                    j++
                    k += step
                }
                i += size
            }
            size = size shl 1
        }
    }

    fun inverse(re: DoubleArray, im: DoubleArray) {
        for (i in 0 until n) {
            im[i] = -im[i]
        }
        forward(re, im)
        for (i in 0 until n) {
            re[i] = re[i] / n
            im[i] = -im[i] / n
        }
    }
}

object ProbeTests {

    private const val TAG = "ProbeTests"
    private const val SR = 48000

    private fun median(a: DoubleArray, from: Int, to: Int): Double {
        val n = to - from
        if (n <= 0) return -160.0
        val c = DoubleArray(n)
        System.arraycopy(a, from, c, 0, n)
        c.sort()
        return if (n % 2 == 1) c[n / 2] else 0.5 * (c[n / 2 - 1] + c[n / 2])
    }

    // ---------- ТЕСТ 1: СТЕРЕО ----------

    fun stereoTest(progress: (String) -> Unit): String {
        val sb = StringBuilder()
        sb.appendLine("=== ТЕСТ 1: СТЕРЕО-ЗАХВАТ ===")
        sb.appendLine("Протокол: во время каждого замера хлопни СЛЕВА, потом СПРАВА.")
        sb.appendLine("Критерий настоящего стерео: задержка меняет знак/величину.")
        sb.appendLine()

        val sources = ArrayList<Pair<Int, String>>()
        sources.add(Pair(MediaRecorder.AudioSource.CAMCORDER, "CAMCORDER"))
        sources.add(Pair(MediaRecorder.AudioSource.MIC, "MIC"))
        sources.add(Pair(MediaRecorder.AudioSource.VOICE_RECOGNITION, "VOICE_RECOGNITION"))
        if (Build.VERSION.SDK_INT >= 24) {
            sources.add(Pair(MediaRecorder.AudioSource.UNPROCESSED, "UNPROCESSED"))
        }

        val frames = 4096
        val fft = TestFft(frames)
        val win = DoubleArray(frames)
        for (i in 0 until frames) win[i] = 0.5 - 0.5 * cos(2.0 * Math.PI * i / (frames - 1))

        for ((src, name) in sources) {
            progress("СТЕРЕО: $name · хлопни слева, потом справа")
            val minBuf = try {
                AudioRecord.getMinBufferSize(SR, AudioFormat.CHANNEL_IN_STEREO, AudioFormat.ENCODING_PCM_16BIT)
            } catch (e: Exception) { -1 }
            if (minBuf <= 0) {
                sb.appendLine("$name: стерео НЕ поддерживается (minBuf=$minBuf)")
                sb.appendLine()
                continue
            }
            var rec: AudioRecord? = null
            try {
                val candidate = AudioRecord(src, SR, AudioFormat.CHANNEL_IN_STEREO,
                    AudioFormat.ENCODING_PCM_16BIT, max(minBuf, 16384))
                if (candidate.state != AudioRecord.STATE_INITIALIZED) {
                    sb.appendLine("$name: AudioRecord не инициализировался в стерео")
                    candidate.release()
                    sb.appendLine()
                    continue
                }
                rec = candidate
                candidate.startRecording()

                val buf = ShortArray(frames * 2)
                var identical = 0
                var total = 0
                var sumL = 0.0
                var sumR = 0.0
                var lagMin = 999
                var lagMax = -999
                var bestCorr = 0.0
                var bestLag = 0
                var windowsDone = 0

                val windows = 55
                for (w in 0 until windows) {
                    var got = 0
                    while (got < buf.size) {
                        val r = candidate.read(buf, got, buf.size - got)
                        if (r <= 0) break
                        got += r
                    }
                    if (got < buf.size) break
                    windowsDone++

                    val reL = DoubleArray(frames)
                    val imL = DoubleArray(frames)
                    val reR = DoubleArray(frames)
                    val imR = DoubleArray(frames)
                    for (i in 0 until frames) {
                        val l = buf[2 * i].toInt()
                        val r = buf[2 * i + 1].toInt()
                        if (l == r) identical++
                        total++
                        val ld = l.toDouble() / 32768.0
                        val rd = r.toDouble() / 32768.0
                        sumL += ld * ld
                        sumR += rd * rd
                        reL[i] = ld * win[i]
                        reR[i] = rd * win[i]
                    }
                    fft.forward(reL, imL)
                    fft.forward(reR, imR)
                    for (i in 0 until frames) {
                        val cr = reL[i] * reR[i] + imL[i] * imR[i]
                        val ci = imL[i] * reR[i] - reL[i] * imR[i]
                        val m = hypot(cr, ci)
                        if (m > 1e-12) {
                            reL[i] = cr / m
                            imL[i] = ci / m
                        } else {
                            reL[i] = 0.0
                            imL[i] = 0.0
                        }
                    }
                    fft.inverse(reL, imL)
                    var bl = 0
                    var bv = -1e9
                    for (k in -64..64) {
                        val idx = if (k >= 0) k else frames + k
                        if (reL[idx] > bv) { bv = reL[idx]; bl = k }
                    }
                    if (bv > bestCorr) { bestCorr = bv; bestLag = bl }
                    if (bv > 0.15) {
                        lagMin = min(lagMin, bl)
                        lagMax = max(lagMax, bl)
                    }
                }

                val rmsL = 20 * log10(max(Math.sqrt(sumL / max(1, total)), 1e-9))
                val rmsR = 20 * log10(max(Math.sqrt(sumR / max(1, total)), 1e-9))
                val idPct = 100.0 * identical / max(1, total)
                val spread = if (lagMax >= lagMin) lagMax - lagMin else 0

                sb.appendLine("$name: окон $windowsDone · RMS L ${String.format(java.util.Locale.US, "%.1f", rmsL)} dB, R ${String.format(java.util.Locale.US, "%.1f", rmsR)} dB")
                sb.appendLine("   идентичных отсчётов ${String.format(java.util.Locale.US, "%.1f", idPct)}% · GCC-PHAT пик ${String.format(java.util.Locale.US, "%.2f", bestCorr)} на лаге $bestLag")
                if (lagMax >= lagMin) {
                    sb.appendLine("   диапазон лагов $lagMin..$lagMax · разброс $spread отсчётов")
                } else {
                    sb.appendLine("   значимых пиков не было")
                }
                val verdict = when {
                    idPct > 98.0 -> "ФЕЙК: каналы идентичны (копия)"
                    spread >= 3 -> "НАСТОЯЩЕЕ: задержка меняется, пеленг возможен"
                    bestCorr > 0.30 -> "ЕСТЬ корреляция, но лаг стоит · повтори хлопки с разных сторон"
                    else -> "НЕОПРЕДЕЛЁННО: слабый сигнал или вендорская обработка"
                }
                sb.appendLine("   ВЕРДИКТ: $verdict")
            } catch (e: Exception) {
                sb.appendLine("$name: ошибка ${e.message}")
                Log.e(TAG, "stereo $name", e)
            } finally {
                try { rec?.stop() } catch (e: Exception) {}
                try { rec?.release() } catch (e: Exception) {}
            }
            sb.appendLine()
        }
        sb.appendLine("Справка: 1 отсчёт @48k = 0.71 см разности хода. База ~15 см = ±21 отсчёт.")
        return sb.toString()
    }

    // ---------- ТЕСТ 2: ARCORE ----------

    fun arcoreProbe(context: Context): String {
        val sb = StringBuilder()
        sb.appendLine("=== ТЕСТ 2: ARCORE ===")
        val pm = context.packageManager
        try {
            val pi = pm.getPackageInfo("com.google.ar.core", 0)
            sb.appendLine("Рантайм Google Play Services for AR: УСТАНОВЛЕН, версия ${pi.versionName}")
        } catch (e: Exception) {
            sb.appendLine("Рантайм Google Play Services for AR: НЕ УСТАНОВЛЕН")
        }
        try {
            pm.getPackageInfo("com.android.vending", 0)
            sb.appendLine("Google Play Store: есть")
        } catch (e: Exception) {
            sb.appendLine("Google Play Store: нет")
        }
        sb.appendLine("Feature android.hardware.camera.ar: " +
                (if (pm.hasSystemFeature("android.hardware.camera.ar")) "ЗАЯВЛЕНА" else "не заявлена"))
        sb.appendLine("Feature android.hardware.camera.level.full: " +
                (if (pm.hasSystemFeature("android.hardware.camera.level.full")) "есть" else "нет"))
        sb.appendLine()
        sb.appendLine("ОГРАНИЧЕНИЕ ТЕСТА: без зависимости com.google.ar:core нельзя вызвать")
        sb.appendLine("ArCoreApk.checkAvailability() — именно она говорит SUPPORTED/UNSUPPORTED.")
        sb.appendLine("Если рантайм установлен — следующим шагом добавляем зависимость и проверяем по-настоящему.")
        return sb.toString()
    }

    // ---------- ТЕСТ 3: НИЗЫ И МОДЫ ----------

    fun lowFreqTest(progress: (String) -> Unit): String {
        val sb = StringBuilder()
        sb.appendLine("=== ТЕСТ 3: НЧ-ПОЛ И МОДЫ КОМНАТЫ ===")
        sb.appendLine("Протокол: положи телефон на стол/пол и СТУКНИ кулаком по столу 4 раза.")
        sb.appendLine("Стук вводит вибрацию в конструкцию и возбуждает пол-потолок-моду.")
        sb.appendLine()
        progress("НИЗЫ: положи телефон на стол и стукни 4 раза")

        val n = 65536
        val need = n + 3 * (n / 2)
        val total = SR * 7
        val pcm = ShortArray(max(need, total))
        var rec: AudioRecord? = null
        try {
            val minBuf = AudioRecord.getMinBufferSize(SR, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            val candidate = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, SR,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, max(minBuf, 16384))
            if (candidate.state != AudioRecord.STATE_INITIALIZED) {
                candidate.release()
                return sb.toString() + "AudioRecord не инициализировался\n"
            }
            rec = candidate
            candidate.startRecording()
            var got = 0
            while (got < pcm.size) {
                val r = candidate.read(pcm, got, pcm.size - got)
                if (r <= 0) break
                got += r
            }
            if (got < need) {
                return sb.toString() + "Захвачено мало отсчётов: $got из $need\n"
            }
        } catch (e: Exception) {
            return sb.toString() + "Ошибка захвата: ${e.message}\n"
        } finally {
            try { rec?.stop() } catch (e: Exception) {}
            try { rec?.release() } catch (e: Exception) {}
        }

        val half = n / 2
        val fft = TestFft(n)
        val win = DoubleArray(n)
        for (i in 0 until n) win[i] = 0.5 - 0.5 * cos(2.0 * Math.PI * i / (n - 1))
        val acc = DoubleArray(half)
        val re = DoubleArray(n)
        val im = DoubleArray(n)
        var framesDone = 0
        var off = 0
        while (off + n <= pcm.size && framesDone < 4) {
            for (i in 0 until n) {
                re[i] = pcm[off + i].toDouble() / 32768.0 * win[i]
                im[i] = 0.0
            }
            fft.forward(re, im)
            for (i in 0 until half) {
                val m = hypot(re[i], im[i]) * 4.0 / n
                acc[i] += m * m
            }
            framesDone++
            off += n / 2
        }
        val binHz = SR.toDouble() / n
        val db = DoubleArray(half)
        for (i in 0 until half) {
            val p = Math.sqrt(acc[i] / max(1, framesDone))
            db[i] = 20 * log10(max(p, 1e-9))
        }

        sb.appendLine("FFT $n · бин ${String.format(java.util.Locale.US, "%.2f", binHz)} Гц · усреднено кадров $framesDone")
        val bands = arrayOf(20, 40, 60, 80, 120, 200, 300)
        sb.appendLine("Медианы полос, dBFS:")
        for (i in 0 until bands.size - 1) {
            val f0 = (bands[i] / binHz).toInt()
            val f1 = min(half, (bands[i + 1] / binHz).toInt())
            val v = median(db, f0, f1)
            sb.appendLine("   ${bands[i]}–${bands[i + 1]} Гц : ${String.format(java.util.Locale.US, "%.1f", v)}")
        }
        val lf = median(db, (20 / binHz).toInt(), (60 / binHz).toInt())
        sb.appendLine("ВЕРДИКТ ПО НИЗАМ: " +
                (if (lf > -130.0) "НИЗЫ ЖИВЫЕ (пол выше −130 dBFS)" else "НИЗЫ МЁРТВЫЕ · модальный анализ бессмысленен"))

        val from = max(2, (25 / binHz).toInt())
        val to = min(half - 2, (300 / binHz).toInt())
        val prom = DoubleArray(half)
        for (i in from..to) {
            val lo = max(0, i - 25)
            val hi = min(half, i + 25)
            val local = median(db, lo, hi)
            prom[i] = db[i] - local
        }
        val peaks = ArrayList<Pair<Int, Double>>()
        for (i in (from + 1) until to) {
            if (db[i] > db[i - 1] && db[i] >= db[i + 1] && prom[i] > 6.0) {
                peaks.add(Pair(i, prom[i]))
            }
        }
        peaks.sortByDescending { it.second }
        sb.appendLine()
        sb.appendLine("Пиков с превышением >6 dB: ${peaks.size}")
        for (k in 0 until min(10, peaks.size)) {
            val f = peaks[k].first * binHz
            sb.appendLine("   ${String.format(java.util.Locale.US, "%.1f", f)} Гц · +${String.format(java.util.Locale.US, "%.1f", peaks[k].second)} dB · L=${String.format(java.util.Locale.US, "%.2f", 343.0 / (2 * f))} м")
        }

        fun promAt(f: Double): Double {
            if (f < 25 || f > 300) return 0.0
            val c = (f / binHz).toInt()
            val r = max(1, (2.0 / binHz).toInt())
            var best = 0.0
            for (i in max(0, c - r)..min(half - 1, c + r)) if (prom[i] > best) best = prom[i]
            return best
        }

        val ladders = ArrayList<Triple<Double, Double, Int>>()
        var f0 = 25.0
        while (f0 <= 160.0) {
            val p1 = promAt(f0)
            val p2 = promAt(2 * f0)
            val p3 = promAt(3 * f0)
            var harm = 0
            if (p1 > 4) harm++
            if (p2 > 4) harm++
            if (p3 > 4) harm++
            if (harm >= 2) ladders.add(Triple(f0, p1 + p2 + p3, harm))
            f0 += 0.5
        }
        ladders.sortByDescending { it.second }
        val picked = ArrayList<Triple<Double, Double, Int>>()
        for (l in ladders) {
            var dup = false
            for (p in picked) if (abs(p.first - l.first) < 3.0) { dup = true; break }
            if (!dup) picked.add(l)
            if (picked.size >= 5) break
        }
        sb.appendLine()
        sb.appendLine("Гармонических лестниц (f, 2f, 3f): ${picked.size}")
        for (p in picked) {
            sb.appendLine("   f0 ${String.format(java.util.Locale.US, "%.1f", p.first)} Гц · счёт ${String.format(java.util.Locale.US, "%.1f", p.second)} · гармоник ${p.third} · размер ${String.format(java.util.Locale.US, "%.2f", 343.0 / (2 * p.first))} м")
        }
        sb.appendLine("Ожидаемо для комнаты 4×3×2.7: 42.9 / 57.2 / 63.5 Гц и их гармоники.")
        return sb.toString()
    }

    // ---------- ТЕСТ 4: SAR И VENDOR ----------

    fun vendorTest(context: Context, progress: (String) -> Unit): String {
        val sb = StringBuilder()
        sb.appendLine("=== ТЕСТ 4: SAR-БАМПЕР И VENDOR-ДАТЧИКИ ===")
        sb.appendLine("Протокол: 5 раз поднеси телефон вплотную к стене/мебели и отведи.")
        sb.appendLine("Потом положи на стол и подними. Смотри переходы SAR values[1].")
        sb.appendLine()
        progress("SAR: поднеси к стене и отведи 5 раз, потом положи/подними")

        val sm = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
        val keys = listOf("sar", "putdown", "raiseup", "smartprox", "vivo_activity",
            "amd", "vivomotion", "und_virprox", "imu_virprox", "thresh_rv")
        val targets = ArrayList<Sensor>()
        for (s in sm.getSensorList(Sensor.TYPE_ALL)) {
            val st = s.stringType.lowercase()
            for (k in keys) if (st.contains(k)) { targets.add(s); break }
        }

        val counts = HashMap<String, Int>()
        val transitions = HashMap<String, Int>()
        val lastVal = HashMap<String, Float>()
        val minV = HashMap<String, Float>()
        val maxV = HashMap<String, Float>()
        val lastSeen = HashMap<String, String>()
        val registered = HashMap<String, Boolean>()

        val listener = object : SensorEventListener {
            override fun onSensorChanged(e: SensorEvent) {
                val key = e.sensor.name
                synchronized(counts) {
                    counts[key] = (counts[key] ?: 0) + 1
                    val v = if (e.values.size > 1) e.values[1] else e.values[0]
                    val prev = lastVal[key]
                    if (prev != null && abs(prev - v) > 0.001f) {
                        transitions[key] = (transitions[key] ?: 0) + 1
                    }
                    lastVal[key] = v
                    val mn = minV[key]
                    val mx = maxV[key]
                    minV[key] = if (mn == null) v else min(mn, v)
                    maxV[key] = if (mx == null) v else max(mx, v)
                    lastSeen[key] = e.values.take(3).joinToString("/") {
                        String.format(java.util.Locale.US, "%.2f", it)
                    }
                }
            }
            override fun onAccuracyChanged(s: Sensor?, a: Int) {}
        }

        for (s in targets) {
            val ok = try {
                sm.registerListener(listener, s, SensorManager.SENSOR_DELAY_FASTEST)
            } catch (e: Exception) { false }
            registered[s.name] = ok
        }

        Thread.sleep(14000)
        try { sm.unregisterListener(listener) } catch (e: Exception) {}

        synchronized(counts) {
            for (s in targets) {
                val ok = registered[s.name] ?: false
                val c = counts[s.name] ?: 0
                val t = transitions[s.name] ?: 0
                sb.append("${s.name} [${s.stringType}] type=${s.type}")
                if (!ok) {
                    sb.appendLine(" · ОТКАЗ РЕГИСТРАЦИИ")
                    continue
                }
                if (c == 0) {
                    sb.appendLine(" · зарегистрирован, НЕТ СОБЫТИЙ")
                    continue
                }
                sb.appendLine(" · событий $c · переходов $t")
                sb.appendLine("   значения ${lastSeen[s.name]} · мин ${String.format(java.util.Locale.US, "%.2f", minV[s.name] ?: 0f)} · макс ${String.format(java.util.Locale.US, "%.2f", maxV[s.name] ?: 0f)}")
            }
        }
        var sarTrans = 0
        for (e in transitions.entries) {
            if (e.key.contains("sar", true)) sarTrans += e.value
        }
        sb.appendLine()
        sb.appendLine("ВЕРДИКТ ПО БАМПЕРУ: " +
                (if (sarTrans >= 3) "SAR ПЕРЕКЛЮЧАЕТСЯ ($sarTrans переходов) · годится как контактный якорь"
                else "SAR не реагирует ($sarTrans переходов) · как бампер не годится"))
        return sb.toString()
    }
}
