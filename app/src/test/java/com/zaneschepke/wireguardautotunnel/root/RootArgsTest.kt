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
}
