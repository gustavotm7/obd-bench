package io.github.gustavotm7.obd.diag

import io.github.gustavotm7.obd.diag.CodeLog.Seen
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CodeLogTest {
    /** As on 28 December: P050B was not there at 17:47, and was at 17:52. */
    @Test fun setInBetween() {
        val l = CodeLog().with("ENGINE", setOf("P0420"), 1747).with("ENGINE", setOf("P0420", "P050B"), 1752).with("7D1", setOf("C1207"), 1753)
        assertEquals(Seen(1752, 1747), l.of("ENGINE", "P050B"))
        assertEquals("there at the first reading: since when, nobody knows", Seen(1747, null), l.of("ENGINE", "P0420"))
        assertEquals(Seen(1753, null), l.of("7D1", "C1207"))
        assertEquals(l, CodeLog.decode(l.encode()))
        assertEquals("the same reading twice", l, l.with("ENGINE", emptySet(), 1752))
        // Gone, and back.
        val back = l.with("ENGINE", setOf("P0420"), 1800).also { assertNull(it.of("ENGINE", "P050B")) }.with("ENGINE", setOf("P0420", "P050B"), 1900)
        assertEquals(Seen(1900, 1800), back.of("ENGINE", "P050B"))
        assertEquals("the ABS was not touched", Seen(1753, null), back.of("7D1", "C1207"))
        assertEquals(CodeLog(), CodeLog.decode(null))
    }
}
