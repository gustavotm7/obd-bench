package io.github.gustavotm7.obd.ui

import android.content.Intent
import android.content.IntentSender
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithText
import io.github.gustavotm7.obd.log.DEC_28_REPORT
import io.github.gustavotm7.obd.wheels.Recorded
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.Shadows.shadowOf

/** The logs as a book to read, and what leaves the phone. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = GenesisProfileTest.App::class, qualifiers = "w411dp-h891dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LogPagesTest : ScreenRig() {
    @Test fun readShareAndDelete() {
        val drive = File(vm.logDir, "OBD_GenesisBK2_20261228_174721.csv").apply { writeText(Recorded.text("genesis_20261228_174721.csv.gz").trimEnd() + "\n1798498041000,SYS,,connect,SPP VEEPEAK,,\n" + (1..30).joinToString("") { "17984980${41000 + it},SYS,,repair,,part $it,\n" } + DEC_28_REPORT) }
        File(vm.logDir, "OBD_AnyCar_20261227_090000.csv").writeText("t_ms,source,id,name,raw_hex,value,unit\n1798362000000,SYS,,app_start,v1,,\n")
        tap("Logs")
        rule.waitUntil(30_000) { has("RL fault reproduced at 52 km/h") }
        shows("No car connected")
        shot("l-list")

        // Send, and close the share sheet: nothing went out, everything is still new.
        rule.waitUntil(20_000) { has("1 new log") }
        tap("Send")
        rule.waitUntil(30_000) { shadowOf(rule.activity).peekNextStartedActivity() != null }
        rule.waitForIdle()
        shows("1 new log")
        // The same again, and an app is chosen: Android says so.
        shadowOf(rule.activity).nextStartedActivity
        tap("Send")
        rule.waitUntil(30_000) { shadowOf(rule.activity).peekNextStartedActivity() != null }
        val chooser = shadowOf(rule.activity).nextStartedActivity
        // Newer versions of Android tell more than the app that was chosen, under another name.
        val tell = listOf(Intent.EXTRA_CHOSEN_COMPONENT_INTENT_SENDER, Intent.EXTRA_CHOOSER_RESULT_INTENT_SENDER).firstNotNullOf { chooser.getParcelableExtra(it, IntentSender::class.java) }
        tell.sendIntent(rule.activity, 0, null, null, null)
        rule.waitUntil(20_000) { has("sends the log again") }

        // The page of the drive.
        tap("RL fault reproduced at 52 km/h", whole = false)
        rule.waitUntil(20_000) { has("Analyse drive") }
        shows("Repair: part 1")
        shot("l-session")
        tap("Download")
        rule.waitUntil(20_000) { has("Saved in Downloads: ${drive.name}") }
        rule.onNodeWithText("Saved in Downloads: ${drive.name}").assertIsDisplayed()
        tap("Delete")
        rule.waitForIdle()
        assertTrue(!drive.exists())
        tap("Undo")
        assertTrue(drive.exists())
        assertEquals(2, vm.logDir.listFiles { f -> f.name in setOf(drive.name, "OBD_AnyCar_20261227_090000.csv") }!!.size)
    }
}
