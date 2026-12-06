package com.zaneschepke.wireguardautotunnel.root

import com.wgtunnel.backend.root.RootRules
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RootRulesTest {
    // Shaped like netd's rules for netId 23456 (0x5ba0) on wgtun3, plus Wi-Fi on netId 100.
    private val rules =
        listOf(
            "0:\tfrom all lookup local",
            "10000:\tfrom all fwmark 0xc0000/0xd0000 lookup legacy_system",
            "12998:\tfrom all fwmark 0x20000/0x20000 iif lo uidrange 10308-10308 lookup 31950",
            "12999:\tfrom all fwmark 0x0/0x20000 iif lo uidrange 10308-10308 lookup wgtun3",
            "13000:\tfrom all fwmark 0xc5ba0/0xcffff lookup wgtun3",
            "16000:\tfrom all fwmark 0x15ba0/0x1ffff iif lo uidrange 0-0 lookup wgtun3",
            "17000:\tfrom all iif lo oif wgtun3 uidrange 10308-10308 lookup wgtun3",
            "19000:\tfrom all fwmark 0x64/0x1ffff iif lo lookup wlan0",
            "32000:\tfrom all unreachable",
        )

    @Test
    fun netIdIsTheLow16BitsOfEveryFwmark() =
        assertEquals(setOf(0, 0x5ba0, 100), RootRules.netIdsInUse(rules))

    @Test
    fun netIdWithoutMaskIsRead() =
        assertEquals(
            setOf(0x5ba0),
            RootRules.netIdsInUse(listOf("13000:\tfrom all fwmark 0x5ba0 lookup wgtun3")),
        )

    @Test
    fun linesWithoutFwmarkOrWithBadHexAreIgnored() =
        assertEquals(
            emptySet<Int>(),
            RootRules.netIdsInUse(
                listOf(
                    "0:\tfrom all lookup local",
                    "13000:\tfrom all fwmark 0x/0xffff lookup wgtun3",
                    "13000:\tfrom all fwmark 0x123456789abcdef01 lookup wgtun3",
                    "",
                ),
            ),
        )

    @Test
    fun ownedWhenARuleMarksTheNetIdAndLooksUpTheInterface() =
        assertTrue(RootRules.routesThrough(rules, 0x5ba0, "wgtun3"))

    @Test
    fun ownershipNeedsTheExactInterfaceName() {
        assertFalse(RootRules.routesThrough(rules, 0x5ba0, "wgtun"))
        assertFalse(RootRules.routesThrough(rules, 0x5ba0, "wgtun31"))
    }

    @Test
    fun ownershipNeedsTheNetIdOnTheSameRule() {
        assertFalse(RootRules.routesThrough(rules, 0x5ba1, "wgtun3"))
        assertFalse(RootRules.routesThrough(rules, 100, "wgtun3"))
    }

    @Test
    fun netIdsRoutingThroughAnInterface() {
        // 0 comes from our own priority rule, which has no netId in its mark.
        assertEquals(setOf(0, 0x5ba0), RootRules.netIdsRoutingThrough(rules, "wgtun3"))
        assertEquals(setOf(100), RootRules.netIdsRoutingThrough(rules, "wlan0"))
        assertEquals(emptySet<Int>(), RootRules.netIdsRoutingThrough(rules, "wgtun4"))
    }
}
