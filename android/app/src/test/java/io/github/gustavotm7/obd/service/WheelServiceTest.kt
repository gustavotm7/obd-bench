package io.github.gustavotm7.obd.service

import android.app.Application
import android.app.NotificationManager
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import io.github.gustavotm7.obd.elm.SessionState
import io.github.gustavotm7.obd.graph
import io.github.gustavotm7.obd.transport.DemoTransport
import io.github.gustavotm7.obd.wheels.FaultyMonitor
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.time.Duration
import kotlin.concurrent.thread
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import org.robolectric.shadows.ShadowPowerManager
import org.robolectric.shadows.ShadowSystemClock

/** A recording with the phone in the pocket: it goes on, comes first, and does not end in silence. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class WheelServiceTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val g = app.graph
    private val diag = g.controllers.diag

    @After fun close() = runBlocking { g.wheels.stop(); g.wheels.join(); g.session.disconnect() }

    private fun until(what: String, ok: () -> Boolean) {
        val end = System.nanoTime() + 40_000_000_000
        while (!ok()) {
            assertTrue("never: $what", System.nanoTime() < end)
            ShadowLooper.idleMainLooper()
            Thread.sleep(10)
        }
    }

    private fun connect(): FaultyMonitor {
        val t = FaultyMonitor(DemoTransport(responseDelayMs = 1, startMonitoring = false, speedKmh = 110.0))
        runBlocking { g.connect(t) }
        return t
    }

    private fun titles() = shadowOf(app.getSystemService(NotificationManager::class.java)).allNotifications.map { it.extras.getCharSequence("android.title").toString() }

    @Test fun aRecordingComesFirstAndSaysWhenItEnds() {
        connect()
        until("the first scan") { diag.scan.value.let { it.lastScanMs != null && it.busy == null } }
        g.wheels.start()
        // However it was started, also by the guided test: the service keeps it going.
        val started: Intent = shadowOf(app).nextStartedService
        assertEquals(WheelService::class.java.name, started.component?.className)
        val service = Robolectric.buildService(WheelService::class.java, started).create().startCommand(0, 1)
        until("frames") { (g.wheels.state.value.report?.frames ?: 0) > 40 }
        assertTrue(titles().toString(), titles().any { it.startsWith("Wheel monitor") })

        // Awake with the screen off, however long it takes: 20 hours, looked at every 5 minutes.
        val lock = ShadowPowerManager.getLatestWakeLock()
        repeat(240) {
            ShadowSystemClock.advanceBy(Duration.ofMinutes(5))
            val had = g.wheels.state.value.report!!.frames
            until("still recording") { (g.wheels.state.value.report?.frames ?: 0) > had + 5 }
            assertTrue("asleep after ${(it + 1) * 5} minutes", lock.isHeld)
        }

        // The connection is back: nothing else may take the adapter now.
        val t = connect()
        val had = g.wheels.state.value.report!!.frames
        until("it records on") { (g.wheels.state.value.report?.frames ?: 0) > had + 60 }
        assertNull("no scan of its own", diag.scan.value.lastScanMs)
        assertNull(diag.scan.value.busy)

        t.drop() // and there is no real adapter to connect to again
        until("the end") { !g.wheels.isRunning }
        until("the notification") { "Wheel recording ended" in titles() }
        assertTrue(g.session.state.value is SessionState.Failed)
        service.destroy()
        assertFalse("let go in the end", lock.isHeld)
    }

    /** A Wi-Fi adapter in a car that drives at 110 km/h, on this computer: the app connects to it like to a real one. */
    private class WifiAdapter : AutoCloseable {
        private val server = ServerSocket(0, 5, InetAddress.getLoopbackAddress())
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        @Volatile private var link: Socket? = null
        val address = "127.0.0.1:${server.localPort}"
        @Volatile var connections = 0
            private set

        init {
            thread(isDaemon = true) {
                while (true) {
                    val s = try { server.accept() } catch (_: IOException) { break }
                    link = s
                    connections++
                    val car = DemoTransport(responseDelayMs = 1, startMonitoring = false, speedKmh = 110.0)
                    scope.launch {
                        car.connect()
                        launch { runCatching { for (piece in car.incoming) s.getOutputStream().write(piece) } }
                        val buffer = ByteArray(256)
                        runCatching { while (true) { val n = s.getInputStream().read(buffer); if (n < 0) break; car.write(buffer.copyOf(n)) } }
                        car.close()
                    }
                }
            }
        }

        /** Out of reach for a moment. */
        fun cut() { link?.close() }

        /** Gone. */
        override fun close() { server.close(); cut(); scope.cancel() }
    }

    @Test fun theSameAdapterIsConnectedAgainButNoOtherCar() {
        WifiAdapter().use { adapter ->
            assertTrue(g.controllers.connection.connectWifi(adapter.address))
            until("the first scan") { diag.scan.value.let { it.lastScanMs != null && it.busy == null } }
            g.wheels.start()
            until("frames") { (g.wheels.state.value.report?.frames ?: 0) > 40 }
            val had = g.wheels.state.value.report!!.frames
            adapter.cut()
            until("connected again") { adapter.connections == 2 && (g.wheels.state.value.report?.frames ?: 0) > had + 60 }
            assertTrue(g.wheels.isRunning && g.wheels.state.value.error == null)
            assertNull("no scan while it records", diag.scan.value.lastScanMs)
        }
        until("it waits") { "connecting again" in g.wheels.state.value.status }
        val real = g.wheels.state.value.report!!.frames
        g.controllers.connection.demoDelayMs = 1
        g.controllers.connection.connectDemo()
        until("the demo car is read") { diag.scan.value.let { it.lastScanMs != null && it.busy == null } }
        assertFalse(g.wheels.isRunning)
        assertEquals("nothing of the demo in the drive", real, g.wheels.state.value.report!!.frames)
    }
}
