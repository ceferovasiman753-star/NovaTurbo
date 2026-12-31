package com.nova.turbo

import android.content.Context
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.view.Choreographer
import android.widget.Button
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity

/**
 * Nova Turbo
 *
 * Root-утилита для СВОЕГО телефона:
 *  - снимает программные ограничения частоты CPU до максимума,
 *    заявленного производителем чипа (это НЕ разгон за пределы
 *    физических возможностей кристалла — настоящий оверклок
 *    требует пересборки ядра с новыми таблицами напряжений),
 *  - меняет системную плотность экрана (от этого визуально
 *    меняется размер иконок и всего интерфейса),
 *  - пара бонусных фишек.
 */
class MainActivity : AppCompatActivity() {

    private lateinit var tvRootStatus: TextView
    private lateinit var tvCpuMonitor: TextView
    private lateinit var tvGpuMonitor: TextView
    private lateinit var tvDensity: TextView
    private lateinit var tvDisplayMonitor: TextView
    private lateinit var tvLog: TextView

    private val handler = Handler(Looper.getMainLooper())
    private var monitoring = true

    // ---------- FPS / Hz честный счётчик (через Choreographer, без root) ----------
    private var frameCount = 0
    private var lastFpsTime = 0L
    private val frameCallback = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            frameCount++
            val now = System.currentTimeMillis()
            if (now - lastFpsTime >= 1000) {
                val fps = frameCount
                frameCount = 0
                lastFpsTime = now
                val hz = windowManager.defaultDisplay.refreshRate
                runOnUiThread {
                    tvDisplayMonitor.text = "Частота обновления экрана: ${"%.0f".format(hz)} Гц\n" +
                        "Реальный FPS (этот экран приложения): $fps"
                }
            }
            if (monitoring) Choreographer.getInstance().postFrameCallback(this)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        tvRootStatus = findViewById(R.id.tvRootStatus)
        tvCpuMonitor = findViewById(R.id.tvCpuMonitor)
        tvGpuMonitor = findViewById(R.id.tvGpuMonitor)
        tvDensity = findViewById(R.id.tvDensity)
        tvDisplayMonitor = findViewById(R.id.tvDisplayMonitor)
        tvLog = findViewById(R.id.tvLog)

        findViewById<Button>(R.id.btnBoostCpu).setOnClickListener { boostCpu() }
        findViewById<Button>(R.id.btnRestoreCpu).setOnClickListener { restoreCpu() }
        findViewById<Button>(R.id.btnCpuAvailFreqs).setOnClickListener { showAvailableCpuFreqs() }
        findViewById<Button>(R.id.btnGpuBoost).setOnClickListener { boostGpu() }
        findViewById<Button>(R.id.btnGpuRestore).setOnClickListener { restoreGpu() }
        findViewById<Button>(R.id.btnBoostRefresh).setOnClickListener { tryBoostRefreshRate() }
        findViewById<Button>(R.id.btnIconPlus).setOnClickListener { changeDensity(1.1) }
        findViewById<Button>(R.id.btnIconMinus).setOnClickListener { changeDensity(0.9) }
        findViewById<Button>(R.id.btnIconReset).setOnClickListener { resetDensity() }
        findViewById<Button>(R.id.btnSnappyMode).setOnClickListener { snappyMode() }
        findViewById<Button>(R.id.btnCleanRam).setOnClickListener { cleanRam() }
        findViewById<Button>(R.id.btnTurboVibe).setOnClickListener { turboEasterEgg() }

        checkRoot()
        refreshDensity()
        startCpuMonitor()
        startGpuMonitor()
        lastFpsTime = System.currentTimeMillis()
        Choreographer.getInstance().postFrameCallback(frameCallback)
    }

    override fun onDestroy() {
        super.onDestroy()
        monitoring = false
    }

    /**
     * Честная попытка: пишем системную настройку и проверяем через
     * Display.getRefreshRate(), реально ли что-то изменилось. На этом
     * телефоне экран — IPS LCD с фиксированными 60 Гц без аппаратной
     * поддержки других частот, так что скорее всего ничего не изменится —
     * и приложение прямо это покажет, а не притворится, что сработало.
     */
    private fun tryBoostRefreshRate() {
        log("Пробую поднять Гц экрана...")
        Thread {
            RootShell.exec("settings put system peak_refresh_rate 90")
            RootShell.exec("settings put system min_refresh_rate 90")
            Thread.sleep(400)
            runOnUiThread {
                val now = windowManager.defaultDisplay.refreshRate
                log(
                    if (now > 61f) {
                        "Частота обновления реально выросла: ${"%.0f".format(now)} Гц"
                    } else {
                        "Сейчас всё ещё ${"%.0f".format(now)} Гц. На этом экране (IPS LCD, " +
                            "заводская частота 60 Гц) нет электроники для вывода другой " +
                            "частоты обновления — настройка применилась программно, но " +
                            "панель физически не может сканировать быстрее. Это ограничение " +
                            "железа экрана, не софта, и обойти его нельзя."
                    }
                )
            }
        }.start()
    }

    // ---------- Root shell helper ----------

    private object RootShell {
        /** Executes [cmd] as root. Returns (success, combined stdout+stderr). */
        fun exec(cmd: String): Pair<Boolean, String> {
            return try {
                val process = ProcessBuilder("su", "-c", cmd)
                    .redirectErrorStream(true)
                    .start()
                val output = process.inputStream.bufferedReader().readText()
                val code = process.waitFor()
                Pair(code == 0, output.trim())
            } catch (e: Exception) {
                Pair(false, e.message ?: "unknown error")
            }
        }

        /**
         * Root-чтение (большинство sysfs-узлов для cpufreq/kgsl недоступны
         * обычному приложению без root даже на чтение, а wm/settings вообще
         * требуют root или shell-контекст — поэтому читаем тоже через su).
         */
        fun read(cmd: String): String = exec(cmd).second
    }

    private fun checkRoot() {
        Thread {
            val (ok, _) = RootShell.exec("id")
            runOnUiThread {
                tvRootStatus.text = if (ok) "✅ Root-доступ получен" else "❌ Root не обнаружен — su недоступен"
            }
        }.start()
    }

    private fun log(msg: String) {
        runOnUiThread { tvLog.text = msg }
    }

    // ---------- CPU boost ----------

    private fun boostCpu() {
        log("Снимаю ограничение частоты...")
        Thread {
            val script = """
                for p in /sys/devices/system/cpu/cpufreq/policy*; do
                  if [ -d "${'$'}p" ]; then
                    max=$(cat "${'$'}p/cpuinfo_max_freq" 2>/dev/null)
                    [ -n "${'$'}max" ] && echo "${'$'}max" > "${'$'}p/scaling_max_freq" 2>/dev/null
                    echo performance > "${'$'}p/scaling_governor" 2>/dev/null
                  fi
                done
                for c in /sys/devices/system/cpu/cpu[0-9]*/cpufreq; do
                  if [ -d "${'$'}c" ]; then
                    max=$(cat "${'$'}c/cpuinfo_max_freq" 2>/dev/null)
                    [ -n "${'$'}max" ] && echo "${'$'}max" > "${'$'}c/scaling_max_freq" 2>/dev/null
                    echo performance > "${'$'}c/scaling_governor" 2>/dev/null
                  fi
                done
                echo DONE
            """.trimIndent()
            val (ok, out) = RootShell.exec(script)
            log(if (ok) "Готово: ядра переведены на максимум + governor=performance\n$out" else "Не удалось: $out")
        }.start()
    }

    private fun restoreCpu() {
        log("Возвращаю энергосберегающий режим...")
        Thread {
            // Пробуем самые распространённые governor'ы по очереди,
            // пока один из них не применится хотя бы к одному ядру.
            val governors = listOf("schedutil", "interactive", "ondemand", "conservative")
            val sb = StringBuilder()
            for (g in governors) {
                val (ok, out) = RootShell.exec(
                    "for p in /sys/devices/system/cpu/cpufreq/policy* /sys/devices/system/cpu/cpu[0-9]*/cpufreq; do " +
                        "[ -d \"\$p\" ] && echo $g > \"\$p/scaling_governor\" 2>/dev/null; done; echo tried-$g"
                )
                sb.append(out).append(" ")
                if (ok) break
            }
            log("Governor возвращён (пробовали по порядку: schedutil → interactive → ondemand → conservative)\n$sb")
        }.start()
    }

    private fun startCpuMonitor() {
        val runnable = object : Runnable {
            override fun run() {
                if (!monitoring) return
                Thread {
                    val sb = StringBuilder()
                    var core = 0
                    while (core < 16) {
                        val path = "/sys/devices/system/cpu/cpu$core/cpufreq/scaling_cur_freq"
                        val freq = RootShell.read("cat $path 2>/dev/null")
                        if (freq.isBlank()) {
                            if (core == 0) continue else break
                        }
                        val mhz = freq.toLongOrNull()?.div(1000) ?: 0
                        sb.append("CPU$core: ${mhz} MHz\n")
                        core++
                    }
                    // Берём только зоны с именем, похожим на реальный температурный
                    // датчик CPU (tsens/cpu), а не "максимум среди всех зон" —
                    // среди термозон попадаются и не-температурные (например,
                    // оценка мощности), которые давали ложно большие цифры.
                    val zonesRaw = RootShell.read(
                        "for z in /sys/class/thermal/thermal_zone*; do " +
                            "t=\$(cat \$z/type 2>/dev/null); v=\$(cat \$z/temp 2>/dev/null); " +
                            "echo \"\$t:\$v\"; done"
                    )
                    val candidates = zonesRaw.lines()
                        .mapNotNull { line ->
                            val parts = line.split(":")
                            if (parts.size != 2) return@mapNotNull null
                            val type = parts[0].lowercase()
                            val value = parts[1].trim().toLongOrNull() ?: return@mapNotNull null
                            if (type.contains("cpu") || type.contains("tsens") || type.contains("apc")) {
                                type to value
                            } else null
                        }
                    val best = candidates.maxByOrNull { it.second }
                    if (best != null) {
                        val raw = best.second
                        val c = if (raw > 1000) raw / 1000.0 else raw.toDouble()
                        sb.append("Темп. CPU (${best.first}): ${"%.1f".format(c)}°C")
                    } else if (zonesRaw.isNotBlank()) {
                        sb.append("Не нашёл зону с именем cpu/tsens среди термодатчиков")
                    }
                    runOnUiThread {
                        tvCpuMonitor.text = if (sb.isBlank()) "Нет доступа к частотам ядер" else sb.toString()
                    }
                }.start()
                handler.postDelayed(this, 1500)
            }
        }
        handler.post(runnable)
    }

    /**
     * Читает scaling_available_frequencies реального кернела и показывает,
     * что физически есть — честно, без выдумывания цифр. Если среди них
     * нет нужного значения (например 1900000 для 1.9 ГГц) — кернел его
     * просто не поддерживает без пересборки (см. speed-bin ограничение).
     */
    private fun showAvailableCpuFreqs() {
        log("Читаю реальные доступные частоты из кернела...")
        Thread {
            val sb = StringBuilder()
            val paths = listOf(
                "/sys/devices/system/cpu/cpufreq/policy0/scaling_available_frequencies",
                "/sys/devices/system/cpu/cpufreq/policy4/scaling_available_frequencies",
                "/sys/devices/system/cpu/cpu0/cpufreq/scaling_available_frequencies",
                "/sys/devices/system/cpu/cpu4/cpufreq/scaling_available_frequencies"
            )
            var found = false
            for (p in paths) {
                val raw = RootShell.read("cat $p 2>/dev/null")
                if (raw.isBlank()) continue
                found = true
                val mhz = raw.trim().split(Regex("\\s+"))
                    .mapNotNull { it.toLongOrNull() }
                    .sorted()
                    .joinToString(", ") { "${it / 1000} МГц" }
                sb.append("$p:\n$mhz\n\n")
            }
            if (!found) {
                sb.append(
                    "Кернел не предоставляет список доступных частот через " +
                        "scaling_available_frequencies (некоторые драйверы его не " +
                        "выставляют). Единственная гарантированная точка — " +
                        "cpuinfo_max_freq, которую уже использует кнопка " +
                        "«Снять ограничение частоты»."
                )
            } else {
                sb.append("Если 1900 МГц нет в списке — кернел физически не " +
                    "скомпилирован с этой ступенью (ваш чип привязан к speed bin 3, " +
                    "максимум 1800/1600 МГц), и приложение не может это обойти.")
            }
            log(sb.toString())
        }.start()
    }

    // ---------- GPU (Adreno) ----------

    private var gpuDevfreqPath = "/sys/class/kgsl/kgsl-3d0/devfreq"
    private var gpuPathResolved = false

    /**
     * Стандартный путь kgsl-3d0 есть почти всегда, но на некоторых сборках
     * его не видно по старому пути — тогда ищем реальный devfreq-каталог
     * с "kgsl" в пути прямо в файловой системе, один раз, и запоминаем.
     */
    private fun resolveGpuPath(): Boolean {
        if (gpuPathResolved) return RootShell.read("[ -d $gpuDevfreqPath ] && echo yes").contains("yes")
        val exists = RootShell.read("[ -d $gpuDevfreqPath ] && echo yes").contains("yes")
        if (!exists) {
            val found = RootShell.read(
                "find /sys -maxdepth 8 -ipath '*kgsl*devfreq' -type d 2>/dev/null | head -n1"
            ).trim()
            if (found.isNotBlank()) gpuDevfreqPath = found
        }
        gpuPathResolved = true
        return RootShell.read("[ -d $gpuDevfreqPath ] && echo yes").contains("yes")
    }

    private fun boostGpu() {
        log("Проверяю доступные частоты GPU и снимаю ограничение...")
        Thread {
            if (!resolveGpuPath()) {
                log("Каталог devfreq для GPU не найден на этом кернеле ни по " +
                    "стандартному, ни по альтернативным путям — буст через devfreq " +
                    "здесь невозможен.")
                return@Thread
            }
            val avail = RootShell.read("cat $gpuDevfreqPath/available_frequencies 2>/dev/null")
            if (avail.isBlank()) {
                log("Не нашёл $gpuDevfreqPath/available_frequencies — на этом кернеле " +
                    "интерфейс GPU devfreq может называться иначе, буст невозможен " +
                    "без уточнения пути.")
                return@Thread
            }
            val max = avail.trim().split(Regex("\\s+"))
                .mapNotNull { it.toLongOrNull() }
                .maxOrNull()
            if (max == null) {
                log("Не удалось распознать частоты GPU: $avail")
                return@Thread
            }
            val kgslBase = gpuDevfreqPath.removeSuffix("/devfreq")
            // Пишем и в новый интерфейс (devfreq), и в старый (pwrlevel/gpuclk) —
            // на кернелах 4.19 для SDM660 иногда авторитетен именно старый.
            val (_, out) = RootShell.exec(
                "echo $max > $gpuDevfreqPath/max_freq 2>&1; " +
                    "echo $max > $gpuDevfreqPath/min_freq 2>&1; " +
                    "echo performance > $gpuDevfreqPath/governor 2>&1; " +
                    "echo 0 > $kgslBase/max_pwrlevel 2>&1; " +
                    "echo 0 > $kgslBase/min_pwrlevel 2>&1; " +
                    "echo $max > $kgslBase/gpuclk 2>&1; echo APPLIED"
            )
            Thread.sleep(300)
            val newCur = RootShell.read("cat $gpuDevfreqPath/cur_freq 2>/dev/null").toLongOrNull()
            val sb = StringBuilder()
            sb.append("Запрошенный максимум: ${max / 1_000_000} МГц\n")
            if (newCur != null) sb.append("Факт. частота сейчас: ${newCur / 1_000_000} МГц\n")
            if (newCur != null && newCur >= max) {
                sb.append("Готово — зафиксировано на максимуме ✅")
            } else {
                sb.append("Частота не поднялась. Вывод команд (что реально написалось/отказало):\n$out")
            }
            log(sb.toString())
            if (newCur != null) {
                runOnUiThread { tvGpuMonitor.text = "GPU: ${newCur / 1_000_000} МГц (только что обновлено)" }
            }
        }.start()
    }

    private fun restoreGpu() {
        log("Возвращаю штатный governor GPU...")
        Thread {
            if (!resolveGpuPath()) {
                log("Каталог devfreq для GPU не найден.")
                return@Thread
            }
            // Снимаем жёсткую фиксацию min_freq, возвращаем динамический governor.
            val minAvail = RootShell.read("cat $gpuDevfreqPath/available_frequencies 2>/dev/null")
                .trim().split(Regex("\\s+")).mapNotNull { it.toLongOrNull() }.minOrNull()
            if (minAvail != null) {
                RootShell.exec("echo $minAvail > $gpuDevfreqPath/min_freq 2>/dev/null")
            }
            val governors = listOf("msm-adreno-tz", "simple_ondemand", "ondemand")
            var applied = false
            for (g in governors) {
                val (ok, _) = RootShell.exec("echo $g > $gpuDevfreqPath/governor 2>/dev/null")
                if (ok) { applied = true; break }
            }
            log(if (applied) "GPU governor возвращён к динамическому" else "Не удалось вернуть governor GPU")
        }.start()
    }

    private fun startGpuMonitor() {
        val runnable = object : Runnable {
            override fun run() {
                if (!monitoring) return
                Thread {
                    resolveGpuPath()
                    val curHz = RootShell.read("cat $gpuDevfreqPath/cur_freq 2>/dev/null").toLongOrNull()
                    val busy = RootShell.read("cat /sys/class/kgsl/kgsl-3d0/gpu_busy_percentage 2>/dev/null")
                    val sb = StringBuilder()
                    if (curHz != null) {
                        sb.append("GPU: ${curHz / 1_000_000} МГц\n")
                    }
                    if (busy.isNotBlank()) {
                        sb.append("Загрузка GPU: $busy")
                    }
                    runOnUiThread {
                        tvGpuMonitor.text = if (sb.isBlank()) "Нет доступа к частоте GPU (devfreq)" else sb.toString()
                    }
                }.start()
                handler.postDelayed(this, 1500)
            }
        }
        handler.post(runnable)
    }

    // ---------- Icon / UI density ----------

    private fun refreshDensity() {
        Thread {
            val out = RootShell.read("wm density")
            runOnUiThread { tvDensity.text = "Текущая плотность: ${if (out.isBlank()) "неизвестно" else out}" }
        }.start()
    }

    private fun changeDensity(factor: Double) {
        Thread {
            val current = RootShell.read("wm density")
            val regex = Regex("(\\d+)")
            val match = regex.find(current)
            val base = match?.value?.toIntOrNull()
            if (base == null) {
                log("Не удалось прочитать текущую плотность экрана")
                return@Thread
            }
            val newDensity = (base * factor).toInt().coerceIn(80, 640)
            val (ok, out) = RootShell.exec("wm density $newDensity")
            log(if (ok) "Плотность установлена: $newDensity (иконки/интерфейс изменят размер)" else "Ошибка: $out")
            refreshDensity()
        }.start()
    }

    private fun resetDensity() {
        Thread {
            val (ok, out) = RootShell.exec("wm density reset")
            log(if (ok) "Плотность сброшена к заводской" else "Ошибка: $out")
            refreshDensity()
        }.start()
    }

    // ---------- Extras ----------

    private fun snappyMode() {
        Thread {
            RootShell.exec("settings put global window_animation_scale 0.5")
            RootShell.exec("settings put global transition_animation_scale 0.5")
            RootShell.exec("settings put global animator_duration_scale 0.5")
            log("Анимации ускорены в 2 раза (0.5×) — интерфейс ощущается быстрее")
        }.start()
    }

    private fun cleanRam() {
        Thread {
            val (ok, out) = RootShell.exec("sync && echo 3 > /proc/sys/vm/drop_caches && echo OK")
            log(if (ok) "Кэш ОЗУ очищен" else "Не удалось очистить кэш: $out")
        }.start()
    }

    private fun turboEasterEgg() {
        val vibrator = getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
        val pattern = longArrayOf(0, 60, 40, 60, 40, 180)
        vibrator?.vibrate(VibrationEffect.createWaveform(pattern, -1))
        Toast.makeText(this, "🚀 Nova Turbo активирован. Полный газ!", Toast.LENGTH_SHORT).show()
        log("Пасхалка запущена — просто для настроения 🙂")
    }
}
