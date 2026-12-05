package com.zaneschepke.wireguardautotunnel.root

import com.wgtunnel.backend.root.RootArgs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RootArgsTest {
    @Test
    fun quotesPlainAndEscapesSingleQuote() {
        assertEquals("'wgtun3'", RootArgs.quote("wgtun3"))
        assertEquals("'a'\\''b'", RootArgs.quote("a'b"))
    }

    @Test
    fun searchDomains() {
        assertTrue(RootArgs.isValidSearchDomain("corp.example"))
        assertTrue(RootArgs.isValidSearchDomain("example.org."))
        assertTrue(RootArgs.isValidSearchDomain("a".repeat(63) + ".org"))
        assertFalse(RootArgs.isValidSearchDomain("a".repeat(64) + ".org"))
        assertFalse(RootArgs.isValidSearchDomain("x'; reboot; '"))
        assertFalse(RootArgs.isValidSearchDomain("a b"))
        assertFalse(RootArgs.isValidSearchDomain(""))
    }

    @Test
    fun interfaceNames() {
        assertTrue(RootArgs.isValidInterfaceName("wgtun12"))
        assertFalse(RootArgs.isValidInterfaceName("wgtun1234567890a"))
        assertFalse(RootArgs.isValidInterfaceName("a b"))
    }

    @Test
    fun canonicalNetworks() {
        assertEquals("10.2.0.2", RootArgs.canonicalNetwork("10.2.0.2/32")!!.hostAddress)
        assertEquals(128, RootArgs.canonicalNetwork("fd00::2")!!.prefixLength)
        assertNull(RootArgs.canonicalNetwork("1.2.3.4; rm -rf /"))
        assertNull(RootArgs.canonicalNetwork("example.com"))
    }

    // --- fix round 1: argument safety edge cases ---

    @Test
    fun quoteEdgeCases() {
        assertEquals("''", RootArgs.quote(""))
        assertEquals("''\\'''", RootArgs.quote("'"))
        assertEquals("'a\nb'", RootArgs.quote("a\nb"))
        assertEquals("''\\''; reboot; '\\'''", RootArgs.quote("'; reboot; '"))
    }

    @Test
    fun trailingNewlineIsNotValid() {
        assertFalse(RootArgs.isValidInterfaceName("wgtun3\n"))
        assertFalse(RootArgs.isValidSearchDomain("corp.example\n"))
        assertFalse(RootArgs.isValidSearchDomain("\ncorp.example"))
    }

    @Test
    fun interfaceNameLengthAndEmpty() {
        assertTrue(RootArgs.isValidInterfaceName("a".repeat(15)))
        assertFalse(RootArgs.isValidInterfaceName("a".repeat(16)))
        assertFalse(RootArgs.isValidInterfaceName(""))
        assertFalse(RootArgs.isValidInterfaceName("a;b"))
        assertFalse(RootArgs.isValidInterfaceName("a'b"))
    }

    @Test
    fun malformedSearchDomains() {
        assertFalse(RootArgs.isValidSearchDomain("."))
        assertFalse(RootArgs.isValidSearchDomain("a..b"))
        assertFalse(RootArgs.isValidSearchDomain(".example"))
        assertFalse(RootArgs.isValidSearchDomain("a_b.example"))
        assertFalse(RootArgs.isValidSearchDomain("a,b"))
        assertFalse(RootArgs.isValidSearchDomain("$(reboot)"))
    }

    @Test
    fun canonicalNetworkRejectsEmptyBlankAndZoneIds() {
        assertNull(RootArgs.canonicalNetwork(""))
        assertNull(RootArgs.canonicalNetwork("   "))
        assertNull(RootArgs.canonicalNetwork("fe80::1%eth0"))
        assertNull(RootArgs.canonicalNetwork("1.2.3.4/33"))
        assertNull(RootArgs.canonicalNetwork("::1/129"))
    }

    @Test
    fun canonicalNetworkNormalisesAddresses() {
        val v4 = RootArgs.canonicalNetwork("10.2.0.2")!!
        assertEquals("10.2.0.2", v4.hostAddress)
        assertEquals(32, v4.prefixLength)
        val v6 = RootArgs.canonicalNetwork("FD00:0:0:0:0:0:0:2/64")!!
        assertEquals("fd00::2", v6.hostAddress)
        assertEquals(64, v6.prefixLength)
        assertEquals(0, RootArgs.canonicalNetwork("0.0.0.0/0")!!.prefixLength)
    }
}
