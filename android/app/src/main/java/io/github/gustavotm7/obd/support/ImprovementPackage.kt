package io.github.gustavotm7.obd.support

import android.content.SharedPreferences
import io.github.gustavotm7.obd.log.Source
import io.github.gustavotm7.obd.log.fileStamp
import io.github.gustavotm7.obd.obd.ObdService
import io.github.gustavotm7.obd.vin.Makes
import java.io.File
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Everything that helps to improve the app, in one file to share: the logs since the last time, the history of each car,
 * what the user said about the results, and the last crash. Without VIN, Bluetooth addresses and positions, whatever the
 * switch for shared files says. It is made and sent only when the user asks for it.
 */
class ImprovementPackage(private val prefs: SharedPreferences, private val logDir: File, private val outDir: File) {
    /** The logs of this phone that were not in a package yet, or have grown since, newest first. Only those with a real adapter. */
    fun newLogs(): List<File> {
        val sent = sent()
        return logs().filter { sent[it.name] != it.length() }
    }

    fun logs(): List<File> = logDir.listFiles { f -> f.name.endsWith(".csv") }.orEmpty().sortedByDescending { it.name }.filter { it.name.startsWith("CAPTURE_") || real(it) }

    /** When the last package was made, or null. */
    val lastMs: Long? get() = prefs.getLong(LAST, 0).takeIf { it > 0 }

    /** A package that was written: [sizes] is how much of each log is in it. */
    class Written(val file: File, val sizes: Map<String, Long>)

    /** Writes the package of [files]. It counts as sent only with [sent]: until then its logs stay new. [about]: the app, the phone, the adapter; [crash]: the last one, if there was one. */
    fun write(files: List<File>, about: List<String>, crash: String?, nowMs: Long = System.currentTimeMillis()): Written {
        outDir.deleteRecursively()
        outDir.mkdirs()
        // Before reading: what is added to the current log in the meantime belongs to the next package.
        val sizes = files.associate { it.name to it.length() }
        val out = File(outDir, "OBDBench_improve_${fileStamp(nowMs)}.zip")
        ZipOutputStream(out.outputStream().buffered()).use { zip ->
            zip.text("about.txt", (about + "Logs: ${files.size}" + "Package before: ${lastMs?.let(::fileStamp) ?: "none"}").joinToString("\n", postfix = "\n") { Scrub.hide(it) })
            crash?.let { zip.text("crash.txt", Scrub.hide(it)) }
            histories().forEachIndexed { i, (car, text) -> zip.text("history_${i + 1}.txt", "car\t$car\n" + Scrub.hide(text) + "\n") }
            for (f in files) {
                zip.putNextEntry(ZipEntry("logs/${f.name}"))
                val w = zip.bufferedWriter()
                f.useLines { lines -> lines.forEach { l -> if (!position(l)) { w.write(Scrub.hideInRow(l)); w.write("\n") } } }
                w.flush()
                zip.closeEntry()
            }
        }
        return Written(out, sizes)
    }

    /** An app was chosen for the package, or it was saved. */
    fun sent(p: Written, nowMs: Long = System.currentTimeMillis()) {
        val all = sent() + p.sizes
        prefs.edit().putString(SENT, all.entries.joinToString("\n") { "${it.key}\t${it.value}" }).putLong(LAST, nowMs).apply()
    }

    private fun sent(): Map<String, Long> = prefs.getString(SENT, null).orEmpty().lines().mapNotNull { l -> l.split('\t').takeIf { it.size == 2 }?.let { (n, s) -> s.toLongOrNull()?.let { n to it } } }.toMap()

    /** Each car by make and year: the VIN stays here. The demo cars have nothing to tell. */
    private fun histories(): List<Pair<String, String>> = prefs.all.entries.filter { it.key.startsWith(HISTORY) }.sortedBy { it.key }.mapNotNull { (key, v) ->
        val car = key.removePrefix(HISTORY)
        if (Scrub.isDemo(car)) return@mapNotNull null
        val name = if (car.length == 17) listOfNotNull(Makes.brand(car).label, ObdService.modelYear(car)?.toString()).joinToString(" ") else car
        (v as? String)?.let { name to it }
    }

    private fun position(row: String) = row.split(',', limit = 3).getOrNull(1).let { it == Source.GPS || it == Source.LAP }

    /** A session with an adapter in a car. The demo and replays say nothing new. */
    private fun real(f: File): Boolean = runCatching {
        f.useLines { l -> l.any { row -> ",${Source.SYS},,connect," in row && SIMULATED.none { ",connect,$it" in row || ",connect,\"$it" in row } } }
    }.getOrDefault(false)

    private fun ZipOutputStream.text(name: String, text: String) {
        putNextEntry(ZipEntry(name))
        (this as OutputStream).write(text.toByteArray())
        closeEntry()
    }

    private companion object {
        const val SENT = "improve_sent"
        const val LAST = "improve_last"
        const val HISTORY = "history_"
        val SIMULATED = listOf("Demo adapter", "Replay ", "Record of ")
    }
}
