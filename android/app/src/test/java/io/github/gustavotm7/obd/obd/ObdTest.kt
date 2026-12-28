package io.github.gustavotm7.obd.obd

import io.github.gustavotm7.obd.elm.ElmSession
import io.github.gustavotm7.obd.log.SessionLogger
import io.github.gustavotm7.obd.transport.DemoCar
import io.github.gustavotm7.obd.transport.DemoTransport
import io.github.gustavotm7.obd.vehicles.Vehicles
import io.github.gustavotm7.obd.wheels.WheelMonitor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

class ObdTest {
    @Test fun decoders() {
        assertEquals(800.0, Pids.decode(0x0C, listOf(0x0C, 0x80))!!.value, 0.0)
        assertEquals(50.0, Pids.decode(0x05, listOf(0x5A))!!.value, 0.0)
        assertEquals(10.0, Pids.decode(0x0E, listOf(0x94))!!.value, 0.0)
        assertEquals(1.5625, Pids.decode(0x07, listOf(0x82))!!.value, 1e-9)
        assertEquals(1.0, Pids.decode(0x24, listOf(0x80, 0x00, 0x66, 0x66))!!.value, 1e-9)
        assertEquals(12.4, Pids.decode(0x42, listOf(0x30, 0x70))!!.value, 1e-9)
        assertEquals(500.0, Pids.decode(0x3C, listOf(0x15, 0x18))!!.value, 1e-9)
        assertNull(Pids.decode(0x99, listOf(1)))
    }

    /** The real car: the adapter says 11.2 V, the engine computer 11.93 V. */
    @Test fun voltageIsCorrectedByTheEngineComputer() = runBlocking {
        val car = DemoTransport(responseDelayMs = 2).apply { demoVolts = 11.93; demoAdapterHigh = -0.73 }
        val s = ElmSession(CoroutineScope(SupervisorJob() + Dispatchers.Default), SessionLogger(Files.createTempDirectory("v").toFile(), "x"))
        s.connect(car, Vehicles.GenesisBK2)
        val obd = ObdService(s, SessionLogger(Files.createTempDirectory("v").toFile(), "x"), Vehicles.GenesisBK2)
        assertEquals("before the comparison", 11.2, obd.voltage()!!, 0.001)
        assertEquals(11.93, obd.checkSupply()!!.volts, 0.001)
        assertEquals(11.93, obd.voltage()!!, 0.001)
        car.demoVolts = 14.2
        assertEquals("and at another voltage", 14.2, obd.voltage()!!, 0.1)

        // More than the engine computer sees is no proof that the adapter is wrong.
        car.demoAdapterHigh = 0.6
        val high = obd.checkSupply()!!
        assertEquals(14.8, high.volts, 0.001)
        assertEquals(0.0, high.lacking, 0.0)

        // Agreement within what the adapter can show.
        car.demoAdapterHigh = -0.1
        assertEquals(0.0, obd.checkSupply()!!.lacking, 0.0)

        // Another connection may be another adapter.
        car.demoAdapterHigh = -0.73
        obd.checkSupply()
        s.connect(DemoTransport(responseDelayMs = 2).apply { demoVolts = 12.6 }, Vehicles.GenesisBK2)
        assertEquals(12.6, obd.voltage()!!, 0.001)
        s.disconnect()
    }

    @Test fun supportedBitmap() {
        val s = Pids.supported(0, listOf(0xBE, 0x3F, 0xA8, 0x13))
        assertEquals(setOf(1, 3, 4, 5, 6, 7, 0x0B, 0x0C, 0x0D, 0x0E, 0x0F, 0x10, 0x11, 0x13, 0x15, 0x1C, 0x1F, 0x20), s)
    }

    @Test fun multiPidSplit() {
        val parts = Pids.split(listOf(0x0C, 0x0C, 0x80, 0x0D, 0x24, 0x05, 0x5A))!!
        assertEquals(listOf(0x0C, 0x0D, 0x05), parts.keys.toList())
        assertEquals(listOf(0x24), parts[0x0D])
    }

    @Test fun readinessDecode() {
        val r = Readiness.decode(listOf(0x81, 0x07, 0x65, 0x04))!!
        assertTrue(r.milOn)
        assertEquals(1, r.dtcCount)
        assertTrue(r.spark)
        assertEquals(listOf("Evaporative system"), r.incomplete)
        assertEquals(listOf("Misfire", "Fuel system", "Components", "Catalyst", "Evaporative system", "O2 sensor", "O2 sensor heater"), r.monitors.map { it.name })
    }

    @Test fun codeParsing() {
        assertEquals(listOf("P0301", "P0420"), ObdService.parseCodes(listOf(0x02, 0x03, 0x01, 0x04, 0x20)).map { it.code })
        assertEquals(emptyList<String>(), ObdService.parseCodes(listOf(0x00)).map { it.code })
    }

    @Test fun vinHelpers() {
        assertEquals(2014, ObdService.modelYear("KMHHT6KD4EU100000"))
        assertEquals("Hyundai (Korea)", ObdService.maker("KMHHT6KD4EU100000"))
    }

    private fun connected(): Triple<ElmSession, SessionLogger, CoroutineScope> = runBlocking {
        val log = SessionLogger(Files.createTempDirectory("o").toFile(), "GenesisBK2")
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val s = ElmSession(scope, log)
        s.connect(DemoTransport(responseDelayMs = 5), Vehicles.GenesisBK2)
        Triple(s, log, scope)
    }

    @Test fun engineOnTheDemoEcu() = runBlocking {
        val (s, log, _) = connected()
        val obd = ObdService(s, log, Vehicles.GenesisBK2)
        assertEquals("KMHHT6KD4EU100000", obd.vin())
        val sup = obd.supportedPids()
        assertTrue(sup.containsAll(listOf(0x0C, 0x0D, 0x24, 0x33, 0x42, 0x5C)))
        val live = obd.readLive(Pids.LIVE.filter { it in sup })
        assertEquals(800.0, live[0x0C]!!.value, 0.0)
        assertEquals(1.0, live[0x24]!!.value, 1e-9)
        assertEquals(40.0, live[0x0B]!!.value, 0.0)
        val codes = obd.codes()
        assertTrue(codes.stored.isEmpty() && codes.pending.isEmpty() && codes.permanent.isEmpty())
        val r = obd.readiness()!!
        assertFalse(r.milOn)
        assertEquals(listOf("Evaporative system"), r.incomplete)
        assertNull(obd.freezeFrame().cause)
        assertTrue(obd.clearCodes())
        s.disconnect()
    }

    /** The real car did not clear with the engine running: the app says what to do, not only that it did not work. */
    @Test fun clearingWithTheEngineRunning() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val log = SessionLogger(Files.createTempDirectory("clr").toFile(), "GenesisBK2")
        val s = ElmSession(scope, log)
        s.connect(DemoTransport(responseDelayMs = 1, startMonitoring = false, unanswered = setOf("04")), Vehicles.GenesisBK2)
        val obd = ObdService(s, log, Vehicles.GenesisBK2)
        assertEquals("the engine is running. Switch it off, leave the ignition on, and clear again", obd.clear())
        assertFalse(obd.clearCodes())
        assertEquals("the adapter is in order afterwards", 800.0, obd.readLive(listOf(0x0C))[0x0C]!!.value, 0.0)
        s.disconnect()
    }

    @Test fun engineRequestsWorkWhileTheWheelMonitorRuns() = runBlocking {
        val (s, log, scope) = connected()
        val mon = WheelMonitor(scope, s, log, Vehicles.GenesisBK2, 2.0, windowMs = 700)
        mon.start()
        delay(1500)
        val obd = ObdService(s, log, Vehicles.GenesisBK2)
        assertEquals("KMHHT6KD4EU100000", obd.vin()) // needs CAF1 and no ATCRA4B1 filter
        delay(1500)
        assertTrue("monitor still receiving: ${mon.state.value.status}", mon.state.value.framesPerS > 20)
        mon.stop()
        while (mon.isRunning) delay(50)
        assertEquals(0, mon.state.value.report!!.faults.size)
        s.disconnect()
    }

    /** What a demo car says it has, it also answers: a value that can be chosen but stays empty looks broken. */
    @Test fun demoCarsAnswerWhatTheyClaim() = runBlocking {
        for (car in DemoCar.entries) {
            val log = SessionLogger(Files.createTempDirectory("claims").toFile(), "AnyCar")
            val s = ElmSession(CoroutineScope(SupervisorJob() + Dispatchers.Default), log)
            s.connect(DemoTransport(responseDelayMs = 1, startMonitoring = false, car = car), Vehicles.AnyCar)
            val obd = ObdService(s, log, Vehicles.AnyCar)
            val claimed = obd.supportedPids().filter { it in Pids.ALL }.toSet()
            assertTrue("$car: $claimed", claimed.size > 15)
            assertEquals("$car", claimed, obd.readLive(claimed.toList()).keys)
            s.disconnect()
        }
    }

    /** Boost, power and torque are offered only where the car gives what they are calculated from. */
    @Test fun calculatedValuesNeedTheirInputs() {
        fun has(id: Int, litres: Double?, vararg pids: Int) = Virtual.possible(id, pids.toSet(), litres)
        assertTrue(has(Virtual.BOOST, null, 0x0B, 0x33))
        assertFalse("no barometric pressure", has(Virtual.BOOST, null, 0x0B))
        for (id in listOf(Virtual.POWER, Virtual.TORQUE)) {
            assertTrue("air flow", has(id, null, 0x0C, 0x10))
            assertFalse("engine size not known", has(id, null, 0x0C, 0x0B, 0x0F, 0x43))
            assertTrue("pressure and temperature", has(id, 2.0, 0x0C, 0x0B, 0x0F))
            assertTrue("absolute load", has(id, 2.0, 0x0C, 0x43))
            assertFalse("pressure alone", has(id, 2.0, 0x0C, 0x0B))
            assertFalse("no engine speed", has(id, 2.0, 0x10))
        }
        assertTrue(has(0x05, null, 0x05))
        assertFalse(has(0x05, 2.0, 0x0C))
    }
}
