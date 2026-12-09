package com.exorcist.app.core

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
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
        for (i in 0 until n) im[i] = -im[i]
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

    private fun openMono(): AudioRecord? {
        val minBuf = AudioRecord.getMinBufferSize(SR, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        if (minBuf <= 0) return null
        val r = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, SR,
            AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, max(minBuf, 16384))
        if (r.state != AudioRecord.STATE_INITIALIZED) { r.release(); return null }
        return r
    }

    // ---------- ТЕСТ 1: МИКРОФОНЫ — КОПИИ ИЛИ РАЗНЫЕ ----------

    fun stereoTest(progress: (String) -> Unit): String {
        val sb = StringBuilder()
        sb.appendLine("=== ТЕСТ 1: РАЗНЫЕ ЛИ МИКРОФОНЫ ===")
        sb.appendLine("Фаза A: три пальцем НИЖНИЙ микрофон (у разъёма зарядки).")
        sb.appendLine("Фаза B: три пальцем ВЕРХНИЙ микрофон (у разговорного динамика).")
        sb.appendLine("Критерий: соотношение L/R меняется между фазами = разные микрофоны.")
        sb.appendLine()

        val minBuf = AudioRecord.getMinBufferSize(SR, AudioFormat.CHANNEL_IN_STEREO, AudioFormat.ENCODING_PCM_16BIT)
        if (minBuf <= 0) return sb.toString() + "Стерео не поддерживается вовсе.\n"

        var rec: AudioRecord? = null
        try {
            val cand = AudioRecord(MediaRecorder.AudioSource.CAMCORDER, SR,
                AudioFormat.CHANNEL_IN_STEREO, AudioFormat.ENCODING_PCM_16BIT, max(minBuf, 16384))
            if (cand.state != AudioRecord.STATE_INITIALIZED) {
                cand.release()
                return sb.toString() + "CAMCORDER стерео не открылся.\n"
            }
            rec = cand
            cand.startRecording()

            val frames = 4096
            val fft = TestFft(frames)
            val win = DoubleArray(frames)
            for (i in 0 until frames) win[i] = 0.5 - 0.5 * cos(2.0 * Math.PI * i / (frames - 1))
            val buf = ShortArray(frames * 2)

            val phaseRmsL = DoubleArray(2)
            val phaseRmsR = DoubleArray(2)
            val phaseN = IntArray(2)
            val phaseLag = DoubleArray(2)
            val phaseLagN = IntArray(2)
            val phaseCoh = DoubleArray(2)

            for (phase in 0..1) {
                progress(if (phase == 0) "ФАЗА A: три НИЖНИЙ микрофон" else "ФАЗА B: три ВЕРХНИЙ микрофон")
                val windows = 47
                for (w in 0 until windows) {
                    var got = 0
                    while (got < buf.size) {
                        val r = cand.read(buf, got, buf.size - got)
                        if (r <= 0) break
                        got += r
                    }
                    if (got < buf.size) break

                    val reL = DoubleArray(frames)
                    val imL = DoubleArray(frames)
                    val reR = DoubleArray(frames)
                    val imR = DoubleArray(frames)
                    var sl = 0.0
                    var sr2 = 0.0
                    for (i in 0 until frames) {
                        val ld = buf[2 * i].toDouble() / 32768.0
                        val rd = buf[2 * i + 1].toDouble() / 32768.0
                        sl += ld * ld
                        sr2 += rd * rd
                        reL[i] = ld * win[i]
                        reR[i] = rd * win[i]
                    }
                    phaseRmsL[phase] += sl
                    phaseRmsR[phase] += sr2
                    phaseN[phase] += frames

                    fft.forward(reL, imL)
                    fft.forward(reR, imR)
                    for (i in 0 until frames) {
                        val cr = reL[i] * reR[i] + imL[i] * imR[i]
                        val ci = imL[i] * reR[i] - reL[i] * imR[i]
                        val m = hypot(cr, ci)
                        if (m > 1e-12) { reL[i] = cr / m; imL[i] = ci / m }
                        else { reL[i] = 0.0; imL[i] = 0.0 }
                    }
                    fft.inverse(reL, imL)
                    var bl = 0
                    var bv = -1e9
                    for (k in -64..64) {
                        val idx = if (k >= 0) k else frames + k
                        if (reL[idx] > bv) { bv = reL[idx]; bl = k }
                    }
                    if (bv > 0.2) {
                        val i0 = if (bl >= 0) bl else frames + bl
                        val im1 = if (i0 - 1 >= 0) i0 - 1 else frames - 1
                        val ip1 = if (i0 + 1 < frames) i0 + 1 else 0
                        val a = reL[im1]; val b = reL[i0]; val c = reL[ip1]
                        val den = a - 2 * b + c
                        val frac = if (abs(den) > 1e-12) 0.5 * (a - c) / den else 0.0
                        phaseLag[phase] += bl + frac
                        phaseLagN[phase]++
                        phaseCoh[phase] += bv
                    }
                }
            }

            for (phase in 0..1) {
                val n = max(1, phaseN[phase])
                val rl = 20 * log10(max(Math.sqrt(phaseRmsL[phase] / n), 1e-9))
                val rr = 20 * log10(max(Math.sqrt(phaseRmsR[phase] / n), 1e-9))
                val lag = if (phaseLagN[phase] > 0) phaseLag[phase] / phaseLagN[phase] else 0.0
                val coh = if (phaseLagN[phase] > 0) phaseCoh[phase] / phaseLagN[phase] else 0.0
                sb.appendLine((if (phase == 0) "A НИЖНИЙ" else "B ВЕРХНИЙ") +
                        ": RMS L ${String.format(java.util.Locale.US, "%.1f", rl)} dB · R ${String.format(java.util.Locale.US, "%.1f", rr)} dB" +
                        " · L−R ${String.format(java.util.Locale.US, "%+.1f", rl - rr)} dB")
                sb.appendLine("   субдискретный лаг ${String.format(java.util.Locale.US, "%.2f", lag)} отсч · когерентность ${String.format(java.util.Locale.US, "%.2f", coh)} · окон ${phaseLagN[phase]}")
            }
            val nA = max(1, phaseN[0]); val nB = max(1, phaseN[1])
            val ratioA = 20 * log10(max(Math.sqrt(phaseRmsL[0] / nA), 1e-9)) - 20 * log10(max(Math.sqrt(phaseRmsR[0] / nA), 1e-9))
            val ratioB = 20 * log10(max(Math.sqrt(phaseRmsL[1] / nB), 1e-9)) - 20 * log10(max(Math.sqrt(phaseRmsR[1] / nB), 1e-9))
            val delta = abs(ratioA - ratioB)
            sb.appendLine()
            sb.appendLine("Смена соотношения L−R между фазами: ${String.format(java.util.Locale.US, "%.1f", delta)} dB")
            sb.appendLine("ВЕРДИКТ: " + when {
                delta > 3.0 -> "РАЗНЫЕ МИКРОФОНЫ · пеленг по уровню (ILD) возможен"
                delta > 1.5 -> "СЛАБОЕ различие · нужен повтор с более сильным трением"
                else -> "КОПИИ ОДНОГО МИКРОФОНА · пеленг невозможен, канал закрыт"
            })
        } catch (e: Exception) {
            sb.appendLine("Ошибка: ${e.message}")
            Log.e(TAG, "rub", e)
        } finally {
            try { rec?.stop() } catch (e: Exception) {}
            try { rec?.release() } catch (e: Exception) {}
        }
        return sb.toString()
    }

    // ---------- ТЕСТ 2: ARCORE НАСТОЯЩИЙ ----------

    fun arcoreProbe(context: Context): String {
        val sb = StringBuilder()
        sb.appendLine("=== ТЕСТ 2: ARCORE · checkAvailability ===")
        try {
            val apk = com.google.ar.core.ArCoreApk.getInstance()
            val avail = apk.checkAvailability(context)
            sb.appendLine("Результат: $avail")
            sb.appendLine("ВЕРДИКТ: " + when (avail.toString()) {
                "SUPPORTED_INSTALLED" -> "ПОДДЕРЖАНО И УСТАНОВЛЕНО · можно строить VIO-геометрию"
                "SUPPORTED_NOT_INSTALLED" -> "ПОДДЕРЖАНО, рантайм ставится из Play Store"
                "SUPPORTED_APK_TOO_OLD" -> "ПОДДЕРЖАНО, нужно обновить рантайм"
                "UNSUPPORTED_DEVICE_NOT_CAPABLE" -> "НЕ ПОДДЕРЖАНО · камера-геометрия закрыта"
                "UNKNOWN_CHECKING" -> "ещё проверяется · НАЖМИ КНОПКУ ЕЩЁ РАЗ через 3 секунды"
                else -> "не определено: $avail"
            })
        } catch (e: Throwable) {
            sb.appendLine("Вызов ARCore не удался: ${e.javaClass.simpleName}: ${e.message}")
            sb.appendLine("ВЕРДИКТ: библиотека не загрузилась · камера-геометрия под вопросом")
        }
        try {
            val pi = context.packageManager.getPackageInfo("com.google.ar.core", 0)
            sb.appendLine("Рантайм установлен, версия ${pi.versionName}")
        } catch (e: Exception) {
            sb.appendLine("Рантайм не установлен")
        }
        return sb.toString()
    }

    // ---------- ТЕСТ 3: МОДЫ, УСИЛЕННЫЙ ----------

    fun lowFreqTest(progress: (String) -> Unit): String {
        val sb = StringBuilder()
        sb.appendLine("=== ТЕСТ 3: МОДЫ КОМНАТЫ · УСИЛЕННЫЙ ===")
        sb.appendLine("Протокол: телефон на стол, СТУКАЙ кулаком по столешнице ровно 8 раз")
        sb.appendLine("за 10 секунд, равномерно. Стук возбуждает конструкции и моды.")
        sb.appendLine()
        progress("МОДЫ: телефон на стол, 8 стуков за 10 секунд")

        val seconds = 10
        val pcm = ShortArray(SR * seconds)
        val rec = openMono() ?: return sb.toString() + "AudioRecord не открылся\n"
        try {
            rec.startRecording()
            var got = 0
            while (got < pcm.size) {
                val r = rec.read(pcm, got, pcm.size - got)
                if (r <= 0) break
                got += r
            }
            if (got < 200000) return sb.toString() + "Мало отсчётов: $got\n"
        } catch (e: Exception) {
            return sb.toString() + "Ошибка захвата: ${e.message}\n"
        } finally {
            try { rec.stop() } catch (e: Exception) {}
            try { rec.release() } catch (e: Exception) {}
        }

        val n = 65536
        val half = n / 2
        val fft = TestFft(n)
        val win = DoubleArray(n)
        for (i in 0 until n) win[i] = 0.5 - 0.5 * cos(2.0 * Math.PI * i / (n - 1))
        val acc = DoubleArray(half)
        val re = DoubleArray(n)
        val im = DoubleArray(n)
        var framesDone = 0
        var off = 0
        while (off + n <= pcm.size && framesDone < 12) {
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
            off += 16384
        }
        val binHz = SR.toDouble() / n
        val db = DoubleArray(half)
        for (i in 0 until half) db[i] = 20 * log10(max(Math.sqrt(acc[i] / max(1, framesDone)), 1e-9))

        sb.appendLine("FFT $n · бин ${String.format(java.util.Locale.US, "%.2f", binHz)} Гц · кадров $framesDone")

        val prom = DoubleArray(half)
        val from = max(2, (30 / binHz).toInt())
        val to = min(half - 2, (600 / binHz).toInt())
        for (i in from..to) {
            prom[i] = db[i] - median(db, max(0, i - 25), min(half, i + 25))
        }

        fun promAt(f: Double): Double {
            if (f < 30 || f > 600) return 0.0
            val c = (f / binHz).toInt()
            val r = max(1, (1.5 / binHz).toInt())
            var best = 0.0
            for (i in max(0, c - r)..min(half - 1, c + r)) if (prom[i] > best) best = prom[i]
            return best
        }

        val ladders = ArrayList<Triple<Double, Double, Int>>()
        var f0 = 35.0
        while (f0 <= 160.0) {
            val p1 = promAt(f0)
            if (p1 > 4.0) {
                var harm = 1
                var score = p1
                for (k in 2..4) {
                    val p = promAt(f0 * k)
                    if (p > 4.0) { harm++; score += p }
                }
                if (harm >= 3) ladders.add(Triple(f0, score, harm))
            }
            f0 += 0.25
        }
        ladders.sortByDescending { it.second }
        val picked = ArrayList<Triple<Double, Double, Int>>()
        for (l in ladders) {
            var dup = false
            for (p in picked) if (abs(p.first - l.first) < 2.5) { dup = true; break }
            if (!dup) picked.add(l)
            if (picked.size >= 6) break
        }
        sb.appendLine()
        sb.appendLine("Лестниц с 3+ гармониками: ${picked.size}")
        for (p in picked) {
            sb.appendLine("   f0 ${String.format(java.util.Locale.US, "%.2f", p.first)} Гц · гармоник ${p.third} · счёт ${String.format(java.util.Locale.US, "%.1f", p.second)} · РАЗМЕР ${String.format(java.util.Locale.US, "%.2f", 343.0 / (2 * p.first))} м")
        }
        sb.appendLine()
        sb.appendLine("Проверка гипотез (размер → ожидаемая f0 и её превышение):")
        val hyp = doubleArrayOf(2.50, 2.70, 3.00, 3.41, 3.61, 4.00, 5.36, 5.90)
        for (l in hyp) {
            val f = 343.0 / (2 * l)
            sb.appendLine("   ${String.format(java.util.Locale.US, "%.2f", l)} м → ${String.format(java.util.Locale.US, "%.1f", f)} Гц · +${String.format(java.util.Locale.US, "%.1f", promAt(f))} dB")
        }
        sb.appendLine()
        sb.appendLine("Прошлый прогон дал 47.5 Гц → 3.61 м (3 гармоники). Ищем подтверждение и высоту.")
        return sb.toString()
    }

    // ---------- ТЕСТ 4: SAR — СТЕНА ИЛИ ТЕЛО ----------

    fun vendorTest(context: Context, progress: (String) -> Unit): String {
        val sb = StringBuilder()
        sb.appendLine("=== ТЕСТ 4: SAR · СТЕНА ИЛИ ТЕЛО ===")
        sb.appendLine("Фаза A: держи телефон ЗА ВЕРХНЮЮ часть, нижней гранью коснись стены 3 раза.")
        sb.appendLine("Фаза B: телефон неподвижен, поднеси ЛАДОНЬ к нижней грани 3 раза.")
        sb.appendLine()

        val sm = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
        var sar: Sensor? = null
        for (s in sm.getSensorList(Sensor.TYPE_ALL)) {
            if (s.stringType.lowercase().contains("sar")) { sar = s; break }
        }
        if (sar == null) return sb.toString() + "SAR-датчик не найден.\n"

        val counts = IntArray(2)
        val lastV = FloatArray(1) { Float.NaN }
        var phase = 0
        val log = ArrayList<String>()

        val listener = object : SensorEventListener {
            override fun onSensorChanged(e: SensorEvent) {
                val v = if (e.values.size > 1) e.values[1] else e.values[0]
                synchronized(counts) {
                    if (!lastV[0].isNaN() && abs(lastV[0] - v) > 0.001f) {
                        counts[phase]++
                        log.add("фаза ${if (phase == 0) "A" else "B"}: ${lastV[0]} → $v")
                    }
                    lastV[0] = v
                }
            }
            override fun onAccuracyChanged(s: Sensor?, a: Int) {}
        }

        val ok = try {
            sm.registerListener(listener, sar, SensorManager.SENSOR_DELAY_FASTEST)
        } catch (e: Exception) { false }
        if (!ok) return sb.toString() + "SAR: отказ регистрации.\n"

        progress("ФАЗА A: коснись СТЕНЫ нижней гранью 3 раза, держи за верх")
        Thread.sleep(9000)
        synchronized(counts) { phase = 1 }
        progress("ФАЗА B: телефон неподвижен, ЛАДОНЬ к нижней грани 3 раза")
        Thread.sleep(9000)
        try { sm.unregisterListener(listener) } catch (e: Exception) {}

        synchronized(counts) {
            sb.appendLine("Переходов в фазе A (стена): ${counts[0]}")
            sb.appendLine("Переходов в фазе B (ладонь): ${counts[1]}")
            for (l in log) sb.appendLine("   $l")
            sb.appendLine()
            sb.appendLine("ВЕРДИКТ: " + when {
                counts[0] >= 3 && counts[0] >= counts[1] -> "РЕАГИРУЕТ НА СТЕНУ · годится как контактный якорь без наклеек"
                counts[0] >= 3 -> "реагирует на всё · якорь возможен, но нужна проверка от руки"
                counts[1] >= 3 -> "ТОЛЬКО ТЕЛО · как якорь стены не годится"
                else -> "не реагирует · канал закрыт"
            })
        }
        return sb.toString()
    }
}
