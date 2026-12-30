package io.github.gustavotm7.obd.ui

import androidx.compose.ui.platform.LocalContext
import androidx.compose.runtime.setValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.core.content.ContextCompat
import android.provider.MediaStore
import android.os.Build
import android.content.IntentSender
import android.content.IntentFilter
import android.content.ContentValues
import android.content.BroadcastReceiver
import android.app.PendingIntent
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
fun shareFiles(context: Context, files: List<File>, mime: String, subject: String? = null, text: String? = null, onChosen: (() -> Unit)? = null) {
    if (files.isEmpty()) return
    val uris = files.map { context.uriFor(it) }
    val send = if (uris.size == 1) {
        Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, uris.first())
    } else {
        Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
    }
    send.setType(mime).putExtra(Intent.EXTRA_SUBJECT, subject ?: files.first().nameWithoutExtension).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    if (text != null) send.putExtra(Intent.EXTRA_TEXT, text)
    context.startActivity(Intent.createChooser(send, if (files.size == 1) files.first().name else "${files.size} files", onChosen?.let { whenChosen(context.applicationContext, it) }))
}

private const val CHOSEN = "io.github.gustavotm7.obd.SHARE_CHOSEN"
private var waiting: BroadcastReceiver? = null

/** Android tells when an app was chosen in the share sheet, and nothing when it was closed. */
private fun whenChosen(app: Context, then: () -> Unit): IntentSender {
    waiting?.let { runCatching { app.unregisterReceiver(it) } }
    val r = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            runCatching { app.unregisterReceiver(this) }
            waiting = null
            then()
        }
    }
    waiting = r
    ContextCompat.registerReceiver(app, r, IntentFilter(CHOSEN), ContextCompat.RECEIVER_NOT_EXPORTED)
    return PendingIntent.getBroadcast(app, 7, Intent(CHOSEN).setPackage(app.packageName), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE).intentSender
}

/**
 * Saves a copy in the phone's Downloads folder, where the browser finds it. True if it worked. Before Android 10 an app
 * may not write there without a permission for all files: then the user picks the place ([saveAs]).
 */
suspend fun saveToDownloads(context: Context, file: File, mime: String): Boolean = withContext(Dispatchers.IO) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return@withContext false
    val resolver = context.contentResolver
    val about = ContentValues().apply {
        put(MediaStore.Downloads.DISPLAY_NAME, file.name)
        put(MediaStore.Downloads.MIME_TYPE, mime)
        put(MediaStore.Downloads.IS_PENDING, 1)
    }
    runCatching {
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, about) ?: return@runCatching false
        val ok = runCatching { resolver.openOutputStream(uri)!!.use { out -> file.inputStream().use { it.copyTo(out) } } }.isSuccess
        if (ok) resolver.update(uri, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null) else resolver.delete(uri, null, null)
        ok
    }.getOrDefault(false)
}

/**
 * Saves files where the user finds them again: in Downloads, or before Android 10 where they say. The answer is the
 * function that does it; [onSaved] gets where it went, or null if it did not work.
 */
@Composable
fun rememberSaver(mime: String): suspend (File, (String?) -> Unit) -> Unit {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var waiting by remember { mutableStateOf<Pair<File, (String?) -> Unit>?>(null) }
    val place = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(mime)) { uri ->
        val (file, onSaved) = waiting ?: return@rememberLauncherForActivityResult
        waiting = null
        if (uri != null) scope.launch { onSaved(if (saveAs(context, file, uri)) "Saved: ${file.name}" else null) }
    }
    return { file, onSaved ->
        if (saveToDownloads(context, file, mime)) onSaved("Saved in Downloads: ${file.name}")
        else { waiting = file to onSaved; place.launch(file.name) }
    }
}

/** Copies a file to where the user wants it. */
suspend fun saveAs(context: Context, file: File, to: Uri): Boolean = withContext(Dispatchers.IO) {
    runCatching { context.contentResolver.openOutputStream(to)!!.use { out -> file.inputStream().use { it.copyTo(out) } } }.isSuccess
}

/** Shares logs, without the VIN and the Bluetooth address unless the user wants them in: as copies, the originals stay as they are. */
fun shareLogs(context: Context, files: List<File>) {
    context.graph.scope.launch {
        val copies = toGiveAway(context, files)
        withContext(Dispatchers.Main) { shareFiles(context, copies, "text/csv") }
    }
}

/** [files] as they may leave the phone: with the VIN and the Bluetooth address only if the user wants that. */
suspend fun toGiveAway(context: Context, files: List<File>): List<File> = withContext(Dispatchers.IO) {
    if (context.graph.shareVin.on.value) return@withContext files
    val dir = File(context.applicationContext.cacheDir, "shared").apply { deleteRecursively(); mkdirs() }
    files.map { f ->
        File(dir, f.name).also { c -> c.bufferedWriter().use { w -> f.useLines { l -> l.forEach { w.write(Scrub.hideInRow(it)); w.write("\n") } } } }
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
