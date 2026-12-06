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

    // --- orphan sweep: our networks are the ones whose rules look up a wgtun* table ---

    // ip rule and ip -6 rule output mixed, as readRules() returns it.
    private val orphanRules =
        listOf(
            "13000:\tfrom all fwmark 0xc5ba0/0xcffff lookup wgtun3",
            "16000:\tfrom all fwmark 0x11001/0x1ffff iif lo uidrange 0-0 lookup wgtun12",
            "13000:\tfrom all fwmark 0xc1388/0xcffff lookup tun0",
            "13000:\tfrom all fwmark 0xc1389/0xcffff lookup 1045",
            "12999:\tfrom all fwmark 0x0/0x20000 iif lo uidrange 10308-10308 lookup wgtun3",
            "13000:\tfrom all fwmark 0xc0064/0xcffff lookup wgtun5",
            // ip -6 rule
            "0:\tfrom all lookup local",
            "16000:\tfrom all fwmark 0x1fbf0/0x1ffff iif lo uidrange 0-0 lookup wgtun7",
            "17000:\tfrom all iif lo oif wgtun9 uidrange 10308-10308 lookup wgtun9",
        )

    @Test
    fun netIdsOfWgtunTablesInOurRange() =
        assertEquals(
            setOf(0x5ba0, 0x1001, 0xfbf0),
            RootRules.netIdsRoutingThroughPrefix(orphanRules, "wgtun"),
        )

    @Test
    fun otherTablesAreNotOurs() {
        val found = RootRules.netIdsRoutingThroughPrefix(orphanRules, "wgtun")
        // tun0 (0x1388) and the numeric table 1045 (0x1389) belong to someone else.
        assertFalse(0x1388 in found)
        assertFalse(0x1389 in found)
    }

    @Test
    fun netIdsOutsideOurRangeAreSkipped() {
        val found = RootRules.netIdsRoutingThroughPrefix(orphanRules, "wgtun")
        // Our own priority rule marks no netId (0), and 100 is below the range.
        assertFalse(0 in found)
        assertFalse(100 in found)
    }

    @Test
    fun ipv6RulesAloneAreEnough() =
        assertEquals(
            setOf(0xfbf0),
            RootRules.netIdsRoutingThroughPrefix(
                listOf("16000:\tfrom all fwmark 0x1fbf0/0x1ffff iif lo uidrange 0-0 lookup wgtun7"),
                "wgtun",
            ),
        )
}
