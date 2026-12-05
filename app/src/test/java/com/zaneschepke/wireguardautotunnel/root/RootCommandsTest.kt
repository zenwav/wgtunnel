package com.zaneschepke.wireguardautotunnel.root

import com.wgtunnel.backend.root.NetworkSetup
import com.wgtunnel.backend.root.RootArgs
import com.wgtunnel.backend.root.RootCommands
import com.wgtunnel.backend.root.RootSession
import com.wgtunnel.backend.root.UidRange
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RootCommandsTest {
    private val v4 = RootArgs.canonicalNetwork("10.2.0.2/32")!!

    private fun setup(
        capture: List<UidRange> = listOf(UidRange(10308, 10308)),
        routes: List<String> = listOf("0.0.0.0/0", "::/0"),
    ) =
        NetworkSetup(
            23456,
            "wgtun3",
            listOf(v4),
            routes.map { RootArgs.canonicalNetwork(it)!! },
            blockIpv4 = false,
            blockIpv6 = false,
            dnsServers = listOf("198.18.0.2"),
            searchDomains = emptyList(),
            helperPath = "/data/h",
            routingRanges = listOf(UidRange(10308, 10308)),
            dnsCaptureRanges = capture,
        )

    @Test
    fun ipv6EnabledBeforeIpv6Routes() {
        val cmds = RootCommands.networkSetup(setup())
        assertTrue(
            cmds.indexOf("ndc interface ipv6 'wgtun3' enable") <
                cmds.indexOf("ndc network route add 23456 'wgtun3' '::/0'"),
        )
    }

    @Test
    fun ipv6EnabledForDnsCaptureEvenWithoutIpv6Routes() =
        assertTrue(
            "ndc interface ipv6 'wgtun3' enable" in
                RootCommands.networkSetup(setup(routes = listOf("0.0.0.0/0"))),
        )

    @Test
    fun rulesAndDnsBeforeUsers() {
        val cmds = RootCommands.networkSetup(setup())
        val users = cmds.indexOf("ndc network users add 23456 10308-10308")
        assertTrue(cmds.indexOf("'/data/h' dns 23456 '198.18.0.2' ''") in 0 until users)
        assertTrue(
            cmds.indexOf(
                "ip rule add pref 12999 fwmark 0x0/0x20000 iif lo uidrange 10308-10308 lookup 'wgtun3'",
            ) in 0 until users,
        )
        assertTrue(
            cmds.indexOf(
                "ip -6 rule add pref 12998 fwmark 0x20000/0x20000 iif lo uidrange 10308-10308 lookup 31950",
            ) in 0 until users,
        )
        assertTrue(
            cmds.indexOf("ip -6 route add default dev 'wgtun3' table 31950") in 0 until users,
        )
    }

    @Test
    fun noDnsTableWithoutCapture() =
        assertTrue(
            RootCommands.networkSetup(setup(capture = emptyList())).none {
                "31950" in it || "pref 12998" in it
            },
        )

    @Test
    fun firstIpv4UsesSetcfg() =
        assertTrue(
            "ndc interface setcfg 'wgtun3' '10.2.0.2' 32" in RootCommands.networkSetup(setup()),
        )

    @Test
    fun usersBatchedBy18() {
        val ranges = (0 until 20).map { UidRange(10100 + it * 2, 10100 + it * 2) }
        val users =
            RootCommands.networkSetup(setup().copy(routingRanges = ranges)).filter {
                it.startsWith("ndc network users add")
            }
        assertEquals(2, users.size)
        assertEquals(18, users[0].split(' ').size - 5)
    }

    @Test
    fun teardownLoopsDeletesAndDestroys() {
        val s =
            RootSession(
                23456,
                "wgtun3",
                10414,
                "boot",
                listOf(UidRange(10308, 10308)),
                listOf(UidRange(10308, 10308)),
                31950,
            )
        val t = RootCommands.teardown(s)
        assertTrue(
            "while ip rule del pref 12999 fwmark 0x0/0x20000 iif lo uidrange 10308-10308 2>/dev/null; do :; done" in
                t,
        )
        assertTrue(
            "while ip -6 rule del pref 12998 fwmark 0x20000/0x20000 iif lo uidrange 10308-10308 2>/dev/null; do :; done" in
                t,
        )
        assertTrue("ip -6 route flush table 31950" in t)
        assertEquals("ndc network destroy 23456", t.last())
    }

    @Test
    fun cleanupScriptRemovesItsFiles() {
        val s = RootSession(23456, "wgtun3", 10414, "boot")
        val script = RootCommands.cleanupScript(s, "/d/session.json", "/d/cleanup.sh")
        assertTrue(script.startsWith("#!/system/bin/sh\n"))
        assertTrue(script.trimEnd().endsWith("rm -f '/d/session.json' '/d/cleanup.sh'"))
    }
}
