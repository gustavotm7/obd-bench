package io.github.gustavotm7.obd.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.platform.LocalView
import androidx.core.content.FileProvider
import io.github.gustavotm7.obd.graph
import io.github.gustavotm7.obd.log.SessionLogger
import io.github.gustavotm7.obd.log.fileStamp
import io.github.gustavotm7.obd.support.Scrub
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private fun Context.uriFor(f: File): Uri = FileProvider.getUriForFile(this, "$packageName.files", f)

/** Opens the share sheet for one or more files the app wrote, with [text] if there is something to say about them. */
fun shareFiles(context: Context, files: List<File>, mime: String, subject: String? = null, text: String? = null) {
    if (files.isEmpty()) return
    val uris = files.map { context.uriFor(it) }
    val send = if (uris.size == 1) {
        Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, uris.first())
    } else {
        Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
    }
    send.setType(mime).putExtra(Intent.EXTRA_SUBJECT, subject ?: files.first().nameWithoutExtension).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    if (text != null) send.putExtra(Intent.EXTRA_TEXT, text)
    context.startActivity(Intent.createChooser(send, if (files.size == 1) files.first().name else "${files.size} files"))
}

/** Shares logs, without the VIN and the Bluetooth address unless the user wants them in: as copies, the originals stay as they are. */
fun shareLogs(context: Context, files: List<File>) {
    if (context.graph.shareVin.on.value) return shareFiles(context, files, "text/csv")
    val app = context.applicationContext
    context.graph.scope.launch {
        val dir = File(app.cacheDir, "shared").apply { deleteRecursively(); mkdirs() }
        val copies = files.map { f ->
            File(dir, f.name).also { c -> c.bufferedWriter().use { w -> f.useLines { l -> l.forEach { w.write(Scrub.hideInRow(it)); w.write("\n") } } } }
        }
        withContext(Dispatchers.Main) { shareFiles(context, copies, "text/csv") }
    }
}

/**
 * Shares a result: the text, and with it what was logged for just this part, so that whoever gets it can check it.
 * [tool] goes into the name of the file; [more]: rows about it that stand somewhere else in the log.
 */
fun shareResult(context: Context, title: String, tool: String, text: String, log: File?, fromMs: Long, toMs: Long, more: List<String> = emptyList()) {
    if (log == null) return shareText(context, title, text)
    val app = context.applicationContext
    val vin = context.graph.shareVin.on.value
    context.graph.scope.launch {
        context.graph.logger.flush()
        val dir = File(app.cacheDir, "shared").apply { deleteRecursively(); mkdirs() }
        // OBD_<car>_<when>_<tool>.csv, beside the log it is from when sorted by name.
        val name = log.name.split('_').take(2).joinToString("_") + "_" + fileStamp(fromMs) + "_" + tool.filter { it.isLetterOrDigit() } + ".csv"
        val file = runCatching { SessionLogger.part(log, fromMs, toMs, File(dir, name), more) { if (vin) it else Scrub.hideInRow(it) } }.getOrNull()
        withContext(Dispatchers.Main) { if (file == null) shareText(context, title, text) else shareFiles(context, listOf(file), "text/csv", title, if (vin) text else Scrub.hide(text)) }
    }
}

fun shareLog(context: Context, file: File) = shareLogs(context, listOf(file))

fun sharePdf(context: Context, file: File) = shareFiles(context, listOf(file), "application/pdf")

/** Opens the share sheet for plain text. */
fun shareText(context: Context, subject: String, text: String) {
    @Suppress("NAME_SHADOWING") val text = if (context.graph.shareVin.on.value) text else Scrub.hide(text)
    val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_SUBJECT, subject).putExtra(Intent.EXTRA_TEXT, text)
    context.startActivity(Intent.createChooser(send, subject))
}

/** Keeps the screen on while [on], for reading values without touching the phone. */
@Composable
fun KeepScreenOn(on: Boolean = true) {
    val view = LocalView.current
    DisposableEffect(on) {
        view.keepScreenOn = on
        onDispose { view.keepScreenOn = false }
    }
}

/** The system page for this app: permissions, storage. */
fun openAppSettings(context: Context) =
    context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)))
