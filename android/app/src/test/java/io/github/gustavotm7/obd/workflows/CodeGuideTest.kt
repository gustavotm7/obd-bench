package io.github.gustavotm7.obd.workflows

import io.github.gustavotm7.obd.obd.FreezeFrame
import io.github.gustavotm7.obd.obd.PidValue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CodeGuideTest {
    private fun frame(code: String, vararg v: Pair<Int, Double>) = FreezeFrame(code, v.map { PidValue(it.first, "", it.second, "", emptyList()) })

    /** The real one, read on 28 December: P0420 at 109 km/h, and the mixture was lean. */
    private val real = frame("P0420", 0x0C to 2622.0, 0x0D to 109.0, 0x05 to 90.0, 0x04 to 19.2, 0x06 to 0.0, 0x07 to 11.7, 0x42 to 13.76)

    @Test fun theRealP0420() {
        val f = CodeGuide.of("P0420", real)!!
        assertEquals("Set while driving: 109 km/h, 2622 rpm, coolant 90 °C", f.detail)
        assertEquals(Fact("Fuel trim, total", "+11.7 %", "±10 %", false), f.facts[0])
        assertEquals(true, f.facts[1].ok)
        assertEquals("the lean mixture first, the expensive part last", listOf("Mixture was lean", "Exhaust leak up to the rear O2 sensor", "Rear O2 sensor", "Catalyst worn"), f.causes.map { it.name })
        // The owner knows that there is none: nobody is sent after it, but the mixture still counts.
        val none = CodeGuide.of("P0420", real, noCatalyst = true)!!
        assertEquals("Expected: no catalyst fitted", none.title)
        assertEquals(listOf("Mixture was lean"), none.causes.map { it.name })
        assertEquals("", none.verify)
        assertEquals("another code is not touched by it", "Ignition coil #3", CodeGuide.of("P0303", null, noCatalyst = true)!!.causes.first().name)
    }

    @Test fun conditions() {
        fun at(vararg v: Pair<Int, Double>) = CodeGuide.of("P0301", frame("P0301", *v))!!.detail
        assertEquals("Set with a cold engine: 0 km/h, 1200 rpm, coolant 12 °C", at(0x0C to 1200.0, 0x0D to 0.0, 0x05 to 12.0))
        assertEquals("Set at idle: 0 km/h, 750 rpm, coolant 90 °C", at(0x0C to 750.0, 0x0D to 0.0, 0x05 to 90.0))
        assertTrue(at(0x0C to 4000.0, 0x0D to 80.0, 0x05 to 90.0, 0x04 to 95.0).startsWith("Set under load:"))
        assertTrue(at(0x0C to 0.0, 0x0D to 0.0).startsWith("Set with the engine off:"))
        assertEquals("no frame, no conditions", "", CodeGuide.of("P0301", null)!!.detail)
        // The battery voltage is judged only while the engine runs.
        assertTrue(CodeGuide.of("P0301", frame("P0301", 0x0C to 0.0, 0x42 to 12.4))!!.facts.isEmpty())
    }

    @Test fun everyCauseHasATestAndIsShort() {
        assertNull("nothing to say about an unknown one", CodeGuide.of("P1234", null))
        for (c in listOf("P0420", "P0430", "P0171", "P0172", "P0300", "P0301", "P0310", "P0128", "P0299", "P0135", "P0455", "P050B")) {
            val f = CodeGuide.of(c, null)!!
            assertTrue(c, f.causes.isNotEmpty() && f.verify.isNotEmpty() && f.causes.all { it.test.length in 1..125 && it.repair.length in 1..80 })
        }
        assertEquals("Ignition coil #10", CodeGuide.of("P0310", null)!!.causes.first().name)
    }
}
