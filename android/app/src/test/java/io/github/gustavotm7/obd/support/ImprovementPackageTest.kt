package io.github.gustavotm7.obd.support

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import io.github.gustavotm7.obd.log.SessionLogger
import io.github.gustavotm7.obd.transport.DemoCar
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipFile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** What leaves the phone to improve the app: everything new, once, and nothing that says whose car it is or where it was. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
class ImprovementPackageTest {
    private val vin = "KMHHT6KD4EU123987" // made up
    private val mac = "8A:DE:51:12:34:56"
    private val dir = Files.createTempDirectory("i").toFile()
    private val prefs = ApplicationProvider.getApplicationContext<Application>().getSharedPreferences("improve", Context.MODE_PRIVATE)
    private val pack = ImprovementPackage(prefs, dir, File(dir, "out"))
    private fun hex(s: String) = s.map { "%02X".format(it.code) }.joinToString(" ")

    private fun log(name: String, vararg rows: String) = File(dir, name).apply { writeText((listOf(SessionLogger.HEADER) + rows).joinToString("\n", postfix = "\n")) }
    private fun read(z: File): Map<String, String> = ZipFile(z).use { f -> f.entries().toList().associate { it.name to f.getInputStream(it).readBytes().decodeToString() } }
    private val inCar = "1,SYS,,connect,SPP VEEPEAK ($mac),,"

    @Test fun nothingPersonalIsInIt() {
        log(
            "OBD_GenesisBK2_20270101_100000.csv", inCar, "2,ELM,,0902,7E8 10 14 49 02 01 ${hex(vin.take(3))} | 7E8 21 ${hex(vin.drop(3).take(7))} | 7E8 22 ${hex(vin.takeLast(7))},90,ms",
            "3,SYS,,vin_plate,$vin,,", "4,DIAG,7E0,identify,22F190 $vin,VIN $vin,", "5,GPS,,fix,-23.55;-46.63;90;5;100,42.0,km/h", "6,LAP,,line,-23.55;-46.63,,",
            "7,SYS,WHEEL_SENSOR,rating,RL fault,wrong: it was the bearing,", "8,CAN,4B1,frame,F0 09 33 CD 00 00 00 F9,,",
        )
        prefs.edit().putString("history_$vin", "run\t5\tBATTERY\tOK\tfine\tBATTERY_REST=12.5").putString("history_" + DemoCar.GENESIS.vin, "run\t6\tBATTERY\tOK\tdemo\t").commit()
        // It does not matter that the user wants the VIN in other files.
        prefs.edit().putBoolean("share_vin", true).commit()
        val got = read(pack.write(pack.newLogs(), listOf("App: 1", "Adapter: $mac"), "crash at $vin $mac").file)
        val all = got.entries.joinToString("\n") { it.key + "\n" + it.value }
        for (secret in listOf(vin, vin.takeLast(6), mac, hex(vin.takeLast(7)), hex(vin.takeLast(3)), "-23.55", DemoCar.GENESIS.vin)) assertFalse(secret, secret in all)
        assertEquals(setOf("about.txt", "crash.txt", "history_1.txt", "logs/OBD_GenesisBK2_20270101_100000.csv"), got.keys)
        assertTrue(got.getValue("history_1.txt"), got.getValue("history_1.txt").startsWith("car\tHyundai / Kia 2014\nrun\t5\tBATTERY"))
        val rows = got.getValue("logs/OBD_GenesisBK2_20270101_100000.csv").trim().lines()
        assertEquals("all but the two with a position", 7, rows.size)
        assertTrue(all, "wrong: it was the bearing" in all && "F0 09 33 CD 00 00 00 F9" in all)
    }

    /** Each log goes out once. One that has grown goes again, the demo never. */
    @Test fun onlyWhatIsNew() {
        prefs.edit().clear().commit()
        val a = log("OBD_GenesisBK2_20270101_100000.csv", inCar)
        val b = log("OBD_AnyCar_20270102_100000.csv", "1,SYS,,connect,Demo adapter,,", "2,SYS,,connect,WiFi 192.168.0.10:35000,,")
        log("OBD_GenesisBK2_20270103_100000.csv", "1,SYS,,connect,Demo adapter,,", "2,SYS,,connect,Replay x.csv,,")
        log("OBD_GenesisBK2_20270104_100000.csv", "1,SYS,,app_start,v1,,")
        val c = log("CAPTURE_20270105_100000.csv", "0,1")
        File(dir, "OBD_GenesisBK2_20261231_100000.csv.deleted").writeText("x")
        assertEquals(listOf(b, a, c).sortedByDescending { it.name }, pack.newLogs())
        assertEquals(null, pack.lastMs)
        val made = pack.write(pack.newLogs(), emptyList(), null, 1000)
        val first = read(made.file)
        // The share sheet was closed without choosing an app: nothing went out, so everything is still new.
        assertEquals(3, pack.newLogs().size)
        assertEquals(null, pack.lastMs)
        pack.sent(made, 1000)
        assertEquals(setOf("about.txt", "logs/${a.name}", "logs/${b.name}", "logs/${c.name}"), first.keys)
        assertEquals(1000L, pack.lastMs)
        assertEquals(emptyList<File>(), pack.newLogs())
        a.appendText("9,SYS,,disconnect,,,\n")
        assertEquals(listOf(a), pack.newLogs())
        assertEquals("all of them again, if one got lost", 3, pack.logs().size)
    }
}
