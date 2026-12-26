package io.github.gustavotm7.obd.wheels

import io.github.gustavotm7.obd.elm.ElmSession
import io.github.gustavotm7.obd.log.SessionLogger
import io.github.gustavotm7.obd.transport.DemoTransport
import io.github.gustavotm7.obd.transport.LinkState
import io.github.gustavotm7.obd.transport.Transport
import io.github.gustavotm7.obd.vehicles.Vehicles
import java.io.IOException
import java.nio.file.Files
import java.util.Random
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The adapter as [demo], until a test makes it refuse ATMA or lose the connection. */
class FaultyMonitor(private val demo: DemoTransport) : Transport by demo {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    override val incoming = Channel<ByteArray>(Channel.UNLIMITED)
    private val link = MutableStateFlow(LinkState.IDLE)
    override val state: StateFlow<LinkState> = link

    /** How many more ATMA get "?" for an answer. */
    @Volatile var refuse = 0
    @Volatile var asked = 0
        private set

    override suspend fun connect() {
        demo.connect()
        link.value = LinkState.CONNECTED
        scope.launch { for (p in demo.incoming) incoming.trySend(p) }
    }

    /** From now on one command in [oneIn] meets trouble, each kind as often as the others. */
    fun trouble(oneIn: Int, seed: Long) { random = Random(seed); this.oneIn = oneIn }
    @Volatile private var random: Random? = null
    private var oneIn = 0
    @Volatile var troubles = 0
        private set

    override suspend fun write(bytes: ByteArray) {
        if (link.value != LinkState.CONNECTED) throw IOException("not connected")
        random?.takeIf { it.nextInt(oneIn) == 0 }?.let { r ->
            troubles++
            val text = String(bytes, Charsets.ISO_8859_1)
            if (text == "X") return // the stop character is lost
            return when (r.nextInt(3)) {
                0 -> demo.write(r.nextInt(text.length - 1).let { text.removeRange(it, it + 1) }.toByteArray())
                1 -> demo.restart()
                else -> { incoming.trySend("?\r\r>".toByteArray()); Unit }
            }
        }
        if (String(bytes, Charsets.ISO_8859_1) == "ATMA\r") {
            asked++
            if (refuse > 0) {
                refuse--
                incoming.trySend("?\r\r>".toByteArray())
                return
            }
        }
        demo.write(bytes)
    }

    /** As when the phone and the adapter lose each other. */
    fun drop() {
        link.value = LinkState.DISCONNECTED
        incoming.close()
    }

    override suspend fun close() {
        demo.close()
        drop()
    }
}

/**
 * A recording goes on when the adapter stumbles. In the car the Veepeak answered one ATMA with "?" after
 * 59 seconds, and the run was over without a word to whoever was driving.
 */
class WheelRecordingTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val log = SessionLogger(Files.createTempDirectory("wr").toFile(), "GenesisBK2")
    private val session = ElmSession(scope, log)

    private fun car() = FaultyMonitor(DemoTransport(responseDelayMs = 3, speedKmh = 110.0))
    private suspend fun connect(t: Transport) = session.connect(t, Vehicles.GenesisBK2)
    private fun monitor(reconnect: suspend () -> Boolean? = { null }) =
        WheelMonitor(scope, session, log, Vehicles.GenesisBK2, 2.0, windowMs = 300, reconnect = reconnect)

    private suspend fun until(what: String, ok: () -> Boolean) = try {
        withTimeout(20_000) { while (!ok()) delay(10) }
    } catch (e: Exception) {
        throw AssertionError("never: $what", e)
    }

    private fun WheelMonitor.frames() = state.value.report?.frames ?: 0
    private fun csv() = log.run { flush(); file.readText() }

    /** More frames than now, and the right speed: it really records again. */
    private suspend fun WheelMonitor.goesOn() {
        val had = frames()
        until("more frames") { frames() > had + 60 && state.value.speeds != null }
        assertEquals(110.0, state.value.speeds!![RL], 12.0)
        assertTrue(isRunning && state.value.error == null)
    }

    private suspend fun WheelMonitor.end(): DriveReport {
        stop()
        join()
        assertNull(state.value.speeds)
        return state.value.report!!
    }

    @Test fun oneRefusalIsNotNoticed() = runBlocking {
        val t = car()
        connect(t)
        val m = monitor()
        m.start()
        until("frames") { m.frames() > 40 }
        t.refuse = 1
        until("refused") { t.refuse == 0 }
        m.goesOn()
        val r = m.end()
        assertNull(r.endedBy)
        assertEquals("nothing is missing: ${r.longestGapMs} ms", 0.0, r.missedS, 0.0)
        assertFalse(r.verdict(), "ended" in r.verdict() || "not recorded" in r.verdict())
    }

    @Test fun severalSecondsOfRefusals() = runBlocking {
        val t = car()
        connect(t)
        val m = monitor()
        m.start()
        until("frames") { m.frames() > 40 }
        t.refuse = 32 // three at a time, with half a second in between: five seconds, too long to know how far the car went
        until("it says so") { "trying again" in m.state.value.status }
        assertNull("no old speed is shown", m.state.value.speeds)
        m.goesOn()
        val r = m.end()
        assertNull(r.endedBy)
        assertTrue("missed ${r.missedS} s", r.missedS > 3)
        assertTrue(r.verdict(), "not recorded" in r.verdict())
        assertEquals(r.durationS, r.recordedS + r.missedS, 0.001)
        assertTrue(csv().contains(",wheel_monitor_trouble,"))
    }

    @Test fun anAdapterThatCannotListenSaysSoSoon() = runBlocking {
        val t = car().apply { refuse = Int.MAX_VALUE }
        connect(t)
        val m = monitor()
        m.start()
        until("the end") { !m.isRunning }
        assertEquals("Adapter rejected ATMA", m.state.value.error)
        assertEquals("three times three", 9, t.asked)
        assertTrue(m.state.value.report!!.verdict(), "ended by itself" in m.state.value.report!!.verdict())
    }

    @Test fun theAdapterStartsAgain() = runBlocking {
        val demo = DemoTransport(responseDelayMs = 3, speedKmh = 110.0)
        connect(demo)
        val m = monitor()
        m.start()
        until("frames") { m.frames() > 40 }
        demo.restart()
        m.goesOn()
        assertNull(m.end().endedBy)
        assertTrue("the protocol was set again", csv().substringAfter("wheel_monitor_start").contains(",ATSP6,OK,"))
    }

    /** Trouble with every sixth command, for as long as the test may take: it records on, and invents no fault. */
    @Test fun aBadDayOnTheRoad() = runBlocking {
        (1L..4).map { seed ->
            async(Dispatchers.Default) {
                val log = SessionLogger(Files.createTempDirectory("wb").toFile(), "GenesisBK2")
                val session = ElmSession(scope, log)
                val t = car()
                session.connect(t, Vehicles.GenesisBK2)
                val m = WheelMonitor(scope, session, log, Vehicles.GenesisBK2, 2.0, windowMs = 300)
                m.start()
                until("frames") { m.frames() > 40 }
                t.trouble(6, seed)
                delay(15_000)
                assertTrue("seed $seed: still recording after ${t.troubles} troubles: ${m.state.value.error}", m.isRunning)
                m.stop()
                m.join()
                val r = m.state.value.report!!
                println("seed $seed: ${t.troubles} troubles, ${r.verdict()}; ${r.frames} frames in ${r.durationS} s, ${r.missedS} s missed, max ${r.maxKmh}")
                assertTrue(t.troubles > 3)
                assertEquals("$seed: ${r.verdict()}", 0, r.faults.size + r.stalls.sum() + r.deviations)
                assertEquals(110.0, r.maxKmh, 11.0)
                session.disconnect()
            }
        }.awaitAll()
        Unit
    }

    @Test fun theConnectionComesBack() = runBlocking {
        val first = car()
        connect(first)
        var tries = 0
        val m = monitor(reconnect = { if (++tries < 2) false else { connect(car()); true } })
        m.start()
        until("frames") { m.frames() > 40 }
        first.drop()
        until("it says so") { "connecting again" in m.state.value.status }
        assertNull(m.state.value.speeds)
        val before = m.frames()
        m.goesOn()
        assertTrue("the same drive goes on", m.frames() > before)
        val r = m.end()
        assertNull(r.endedBy)
        assertTrue("missed ${r.missedS} s", r.missedS > 2)
        assertTrue("distance only while recording: ${r.fastKm} km in ${r.recordedS} s", r.fastKm > 0 && r.fastKm < 125 / 3600.0 * (r.recordedS + 1))
    }

    @Test fun aConnectionThatIsGoneEndsIt() = runBlocking {
        val t = car()
        connect(t)
        val m = monitor()
        m.start()
        until("frames") { m.frames() > 40 }
        t.drop()
        until("the end") { !m.isRunning }
        assertNotNull(m.state.value.error)
        assertNull(m.state.value.speeds)
        assertEquals(m.state.value.error, m.state.value.report!!.endedBy)
        assertTrue(csv().contains("REPORT,4B1,Ended by itself,"))
    }

    @Test fun theUserDisconnects() = runBlocking {
        connect(car())
        var tries = 0
        val m = monitor(reconnect = { tries++; false })
        m.start()
        until("frames") { m.frames() > 40 }
        session.disconnect()
        until("the end") { !m.isRunning }
        assertEquals("nobody wants it back", 0, tries)
    }

    /**
     * With the pauses of a real adapter (0.1 to 0.2 s between two windows), the counters begin again in each of them at
     * 110 km/h. Neither do the numbers on the screen blink, nor do they jump.
     */
    @Test fun highwaySpeedsAreSteady() = runBlocking {
        connect(DemoTransport(responseDelayMs = 150, speedKmh = 110.0))
        val m = WheelMonitor(scope, session, log, Vehicles.GenesisBK2, 2.0) // windows as long as in the car
        m.start()
        until("speeds") { m.state.value.speeds != null }
        repeat(800) {
            assertEquals(110.0, m.state.value.speeds!![RL], 3.0)
            delay(10)
        }
        val r = m.end()
        assertTrue("the case was there: ${r.gaps} times", r.gaps > 3)
        assertEquals("the pauses count: ${r.fastKm} km in ${r.durationS} s", 110 / 3600.0 * r.durationS, r.fastKm, 110 / 3600.0 * 1.0)
    }

    /** The state right after the start is the new run's: a guided test must not take the last run's fault for a new one. */
    @Test fun aNewRunBeginsEmpty() = runBlocking {
        connect(car())
        val m = monitor()
        m.start()
        until("frames") { m.frames() > 40 }
        m.end()
        m.start()
        assertTrue(m.state.value.running)
        assertTrue("${m.frames()} frames", m.frames() < 5)
        m.end()
        Unit
    }
}
