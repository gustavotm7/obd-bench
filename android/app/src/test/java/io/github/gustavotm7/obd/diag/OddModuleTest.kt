package io.github.gustavotm7.obd.diag

import io.github.gustavotm7.obd.elm.ElmSession
import io.github.gustavotm7.obd.log.SessionLogger
import io.github.gustavotm7.obd.obd.ObdService
import io.github.gustavotm7.obd.support.CarRecord
import io.github.gustavotm7.obd.transport.DemoTransport
import io.github.gustavotm7.obd.util.hex
import io.github.gustavotm7.obd.vehicles.Vehicles
import io.github.gustavotm7.obd.vin.Brand
import java.nio.file.Files
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Modules that do not answer by the book. The first one is the climate unit of the 2014 Genesis Coupe, as the car gave it. */
class OddModuleTest {
    private fun ascii(s: String) = s.map { it.code }

    private class Bench(replies: Map<String, List<Int>>) {
        val log = SessionLogger(Files.createTempDirectory("odd").toFile(), "x")
        private val session = ElmSession(CoroutineScope(SupervisorJob() + Dispatchers.Default), log)
        private val profile = Vehicles.GenesisBK2
        val client = ModuleClient(session, log, profile)
        val scanner = ModuleScanner(session, log, profile)

        init {
            val text = "OBD Bench car record 1\nprotocol: 6 CAN\n" + replies.entries.joinToString("\n") { (q, a) -> "reply: 7B3 ${q.filterNot(Char::isWhitespace)} 7BB ${a.hex()}" }
            runBlocking { session.connect(DemoTransport(responseDelayMs = 1, record = CarRecord.decode(text)), profile) }
        }

        fun ident() = runBlocking { client.identify("7B3", "7BB") }.second.map { it.label to it.text }
        fun codes() = runBlocking { client.readCodes("7B3", "7BB", "module") }
        fun name() = scanner.nameFor(Address("7B3", "7BB"), runBlocking { client.identify("7B3", "7BB") }.second, Brand.OTHER).first
    }

    private val climate = listOf(0x5A) + ascii("BK FL FL 97250-2MFJ1CONTROL ASS'Y-FATC  MP-04-171")
    private val fourIds = listOf("1A 87", "1A 88", "1A 89", "1A 90")

    @Test fun oneTextForEveryQuestion() {
        val b = Bench(fourIds.associateWith { climate })
        assertEquals("its part number, once, and no VIN", listOf("Part number" to "97250-2MFJ1"), b.ident())
        assertEquals("Climate control", b.name())
    }

    /** The unit sends the question back. That is an answer, but not about its codes. */
    @Test fun theQuestionComesBack() {
        val b = Bench(mapOf("18 00 FF 00" to listOf(0x18, 0x00, 0xFF, 0x00), "19 02 FF" to listOf(0x19, 0x02, 0xFF)))
        val r = b.codes()
        assertFalse(r.ok)
        assertEquals("No valid reply. KWP: only repeats the question · UDS: only repeats the question", r.message)
        b.log.flush()
        assertEquals("asked once: it did answer", 1, b.log.file.readLines().count { ",18 00 FF 00," in it })
    }

    @Test fun byTheBook() {
        val b = Bench(
            mapOf(
                "1A 87" to listOf(0x5A, 0x87) + ascii("58920-2M300"), "1A 88" to listOf(0x5A, 0x88) + ascii("SW 1.04"),
                "1A 90" to listOf(0x5A, 0x90) + ascii("KMHHT6KD0EU000000"),
            ),
        )
        assertEquals(listOf("Part number" to "58920-2M300", "Software / calibration" to "SW 1.04", "VIN" to "KMHHT6KD0EU000000"), b.ident())
    }

    @Test fun noVinIsNoVin() {
        val b = Bench(mapOf("1A 87" to listOf(0x5A, 0x87) + ascii("58920-2M300"), "1A 90" to listOf(0x5A, 0x90) + ascii("NOT PROGRAMMED")))
        assertEquals(listOf("Part number" to "58920-2M300"), b.ident())
    }

    @Test fun aTextWithoutAPartNumber() {
        assertEquals(listOf("Identification" to "HEATER UNIT 3"), Bench(fourIds.associateWith { listOf(0x5A) + ascii("HEATER UNIT 3") }).ident())
    }

    /** The answer to another question than the one that was asked is no answer. */
    @Test fun anotherAnswer() {
        assertTrue(Bench(mapOf("1A 87" to listOf(0x5A, 0x90) + ascii("KMHHT6KD0EU000000"), "22 F1 87" to listOf(0x62, 0xF1, 0x90) + ascii("KMHHT6KD0EU000000"))).ident().isEmpty())
    }
}
