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
import io.github.gustavotm7.obd.support.Scrub
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private fun Context.uriFor(f: File): Uri = FileProvider.getUriForFile(this, "$packageName.files", f)

/** Opens the share sheet for one or more files the app wrote. */
fun shareFiles(context: Context, files: List<File>, mime: String) {
    if (files.isEmpty()) return
    val uris = files.map { context.uriFor(it) }
    val send = if (uris.size == 1) {
        Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, uris.first())
    } else {
        Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
    }
    send.setType(mime).putExtra(Intent.EXTRA_SUBJECT, files.first().nameWithoutExtension).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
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
