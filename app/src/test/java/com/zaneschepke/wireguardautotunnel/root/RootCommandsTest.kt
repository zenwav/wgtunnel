package com.zaneschepke.wireguardautotunnel.root

import com.wgtunnel.backend.root.NetworkSetup
import com.wgtunnel.backend.root.RootArgs
import com.wgtunnel.backend.root.RootCommands
import com.wgtunnel.backend.root.RootSession
import com.wgtunnel.backend.root.UidRange
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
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
        val enable = cmds.indexOf("ndc interface ipv6 'wgtun3' enable")
        val route = cmds.indexOf("ndc network route add 23456 'wgtun3' '::/0'")
        assertTrue(enable >= 0)
        assertTrue(route >= 0)
        assertTrue(enable < route)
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
        val s = RootSession(23456, "wgtun3", 10414, "boot", id = ID)
        val lines = RootCommands.cleanupScript(s, "/d/session.json", "/d/cleanup.sh").lines()
        assertEquals("#!/system/bin/sh", lines.first())
        assertEquals(
            "if grep -qF '\"id\":\"$ID\"' '/d/session.json' 2>/dev/null; " +
                "then rm -f '/d/session.json'; fi",
            lines[lines.size - 3],
        )
        // Last, so a script file that is gone means a script that finished.
        assertEquals("rm -f '/d/cleanup.sh'", lines[lines.size - 2])
        assertEquals("", lines.last())
    }

    // --- fix round 1: argument safety edge cases ---

    private fun net(raw: String) = RootArgs.canonicalNetwork(raw)!!

    private val enableIpv6 = "ndc interface ipv6 'wgtun3' enable"

    private fun session(
        netId: Int = 23456,
        ranges: List<UidRange> = listOf(UidRange(10308, 10308)),
        capture: List<UidRange> = emptyList(),
        dnsTable: Int? = null,
    ) = RootSession(netId, "wgtun3", 10414, "boot", ranges, capture, dnsTable, ID)

    @Test
    fun simpleBuilderFormats() {
        assertEquals("ndc network protect allow 10414", RootCommands.protectAllow(10414))
        assertEquals("ndc network create 23456 vpn 1", RootCommands.networkCreate(23456))
        assertEquals(
            "ip link set dev 'wgtun3' mtu 1420 up",
            RootCommands.linkUp("wgtun3", 1420),
        )
        assertEquals(
            "ndc network interface add 23456 'wgtun3'",
            RootCommands.interfaceAdd(23456, "wgtun3"),
        )
        assertEquals(
            "'/data/h' tun 'wgtun3' 'wgtunnel.root.x' 'abc' " +
                RootArgs.quote(RootCommands.watchdogCommand("wgtun3", "/d/c.sh")),
            RootCommands.helperTun("/data/h", "wgtun3", "wgtunnel.root.x", "abc", "/d/c.sh"),
        )
    }

    @Test
    fun invalidInterfaceNamesAreRejectedByEveryBuilder() {
        for (bad in listOf("a b", "a'b", "", "wgtun1234567890a", "wgtun3\n", "x;reboot")) {
            assertThrows(IllegalArgumentException::class.java) { RootCommands.linkUp(bad, 1420) }
            assertThrows(IllegalArgumentException::class.java) {
                RootCommands.interfaceAdd(23456, bad)
            }
            assertThrows(IllegalArgumentException::class.java) {
                RootCommands.networkSetup(setup().copy(ifName = bad))
            }
            assertThrows(IllegalArgumentException::class.java) {
                RootCommands.helperTun("/data/h", bad, "sock", "tok", "/d/c.sh")
            }
        }
    }

    @Test
    fun netIdBoundsAreEnforced() {
        for (bad in listOf(RootCommands.NET_ID_MIN - 1, RootCommands.NET_ID_MAX + 1, 0, 100, -1)) {
            assertThrows(IllegalArgumentException::class.java) { RootCommands.networkCreate(bad) }
            assertThrows(IllegalArgumentException::class.java) {
                RootCommands.interfaceAdd(bad, "wgtun3")
            }
            assertThrows(IllegalArgumentException::class.java) {
                RootCommands.networkSetup(setup().copy(netId = bad))
            }
            assertThrows(IllegalArgumentException::class.java) {
                RootCommands.teardown(session(netId = bad))
            }
            assertThrows(IllegalArgumentException::class.java) {
                RootCommands.cleanupScript(session(netId = bad), "/d/s.json", "/d/c.sh")
            }
        }
        assertEquals("ndc network create 4096 vpn 1", RootCommands.networkCreate(4096))
        assertEquals("ndc network create 64511 vpn 1", RootCommands.networkCreate(64511))
        assertEquals(
            "ndc network destroy 4096",
            RootCommands.teardown(session(netId = 4096)).last(),
        )
        assertEquals(
            "ndc network destroy 64511",
            RootCommands.teardown(session(netId = 64511)).last(),
        )
    }

    @Test
    fun teardownFlushesOnlyTheDnsTableConstant() {
        val t = RootCommands.teardown(session(dnsTable = 254))
        assertTrue("ip route flush table 31950" in t)
        assertTrue("ip -6 route flush table 31950" in t)
        assertTrue(t.none { "254" in it })
    }

    @Test
    fun teardownWithoutDnsTableDoesNotFlush() {
        val t = RootCommands.teardown(session(dnsTable = null))
        assertEquals(
            listOf(
                "while ip rule del pref 12999 fwmark 0x0/0x20000 iif lo uidrange 10308-10308 2>/dev/null; do :; done",
                "while ip -6 rule del pref 12999 fwmark 0x0/0x20000 iif lo uidrange 10308-10308 2>/dev/null; do :; done",
                "ndc network destroy 23456",
            ),
            t,
        )
    }

    @Test
    fun teardownWithoutAnyRangesStillDestroys() =
        assertEquals(
            listOf("ndc network destroy 23456"),
            RootCommands.teardown(session(ranges = emptyList())),
        )

    @Test
    fun cleanupScriptExactAndQuotesPaths() {
        val ours = "grep -qF '\"id\":\"$ID\"' '/d/session.json' 2>/dev/null"
        assertEquals(
            "#!/system/bin/sh\n" +
                "[ ! -e '/d/session.json' ] || $ours || exit 0\n" +
                "ndc network destroy 23456\n" +
                "if $ours; then rm -f '/d/session.json'; fi\n" +
                "rm -f '/d/cleanup.sh'\n",
            RootCommands.cleanupScript(
                session(ranges = emptyList()),
                "/d/session.json",
                "/d/cleanup.sh",
            ),
        )
        val quoted =
            RootCommands.cleanupScript(
                session(ranges = emptyList()),
                "/d/it's/session.json",
                "/d/a b/cleanup.sh",
            )
        assertTrue(
            quoted.startsWith(
                "#!/system/bin/sh\n[ ! -e '/d/it'\\''s/session.json' ] || " +
                    "grep -qF '\"id\":\"$ID\"' '/d/it'\\''s/session.json' 2>/dev/null || exit 0\n",
            ),
        )
        assertTrue(quoted.contains("then rm -f '/d/it'\\''s/session.json'; fi\n"))
        assertTrue(quoted.endsWith("\nrm -f '/d/a b/cleanup.sh'\n"))
    }

    // --- open connections: newer Android versions leave them open ---

    @Test
    fun closesConnectionsFromTheTunnelsAddresses() =
        assertEquals(
            listOf(
                "ss -K -t -n src '10.2.0.2' >/dev/null 2>&1",
                "ss -K -t -n src '[fd00::2]' >/dev/null 2>&1",
            ),
            RootCommands.closeConnections(
                session().copy(addresses = listOf("10.2.0.2", "fd00::2")),
            ),
        )

    @Test
    fun closesNothingForAnAddressThatIsNotOne() =
        assertEquals(
            emptyList<String>(),
            RootCommands.closeConnections(
                session().copy(addresses = listOf("", "x; reboot", "a.b")),
            ),
        )

    @Test
    fun cleanupScriptClosesConnectionsOnceTheNetworkIsGone() {
        val lines =
            RootCommands.cleanupScript(
                    session().copy(addresses = listOf("10.2.0.2")),
                    "/d/session.json",
                    "/d/cleanup.sh",
                )
                .lines()
        val destroy = lines.indexOf("ndc network destroy 23456")
        assertTrue(destroy > 0)
        assertEquals("ss -K -t -n src '10.2.0.2' >/dev/null 2>&1", lines[destroy + 1])
    }

    @Test
    fun sessionFilesFromBeforeAddressesStillLoad() =
        assertEquals(
            emptyList<String>(),
            Json.decodeFromString<RootSession>(
                    """{"netId":23456,"ifName":"wgtun3","uid":10414,"bootId":"b"}""",
                )
                .addresses,
        )

    // --- per-session cleanup script (R16) ---

    @Test
    fun cleanupScriptGuardIsTheFirstCommand() {
        val lines =
            RootCommands.cleanupScript(session(), "/d/session.json", "/d/cleanup.sh").lines()
        // A missing session file means the app's storage was wiped (uninstall, cleared storage):
        // clean up. Only another session's id means a newer session owns the network.
        assertEquals(
            "[ ! -e '/d/session.json' ] || " +
                "grep -qF '\"id\":\"$ID\"' '/d/session.json' 2>/dev/null || exit 0",
            lines[1],
        )
        assertTrue(lines[2].startsWith("while ip rule del"))
    }

    // --- watchdog command: works even when the app's files are deleted as it is killed ---

    @Test
    fun watchdogHandsOverToTheSessionScriptWhileItExists() =
        assertEquals(
            "if [ -r '/d/a b/c.sh' ]; then exec /system/bin/sh '/d/a b/c.sh'; fi",
            RootCommands.watchdogCommand("wgtun3", "/d/a b/c.sh").lines().first(),
        )

    @Test
    fun watchdogFallbackDoesNotWaitWhenTheLinkIsGone() =
        assertEquals(
            "i=0; while [ \$i -lt 5 ] && ip link show dev 'wgtun3' >/dev/null 2>&1; do " +
                "sleep 0.2; i=\$((i+1)); done",
            RootCommands.watchdogCommand("wgtun3", "/d/c.sh").lines()[1],
        )

    @Test
    fun watchdogFallbackSkipsWhenANewerSessionOwnsTheInterface() =
        assertEquals(
            "ip link show dev 'wgtun3' >/dev/null 2>&1 && exit 0",
            RootCommands.watchdogCommand("wgtun3", "/d/c.sh").lines()[2],
        )

    @Test
    fun watchdogFallbackSweepsOurPrioritiesAndTable() =
        assertTrue(
            RootCommands.watchdogCommand("wgtun3", "/d/c.sh")
                .lines()
                .containsAll(RootCommands.orphanSweep()),
        )

    @Test
    fun watchdogFallbackDestroysOnlyOurNetworksOnThatInterface() =
        assertEquals(
            "for v in $( (ip rule; ip -6 rule) | sed -n " +
                "'s/.*fwmark 0x\\([0-9a-f]*\\)\\/0x[0-9a-f]* lookup wg\\.t3 *$/\\1/p' " +
                "| sort -u); do n=$((0x\$v & 0xffff)); " +
                "[ \$n -ge 4096 ] && [ \$n -le 64511 ] && ndc network destroy \$n; done",
            RootCommands.watchdogCommand("wg.t3", "/d/c.sh").lines().last { it.isNotEmpty() },
        )

    @Test
    fun watchdogCommandRejectsBadInterfaceNames() {
        for (bad in listOf("a b", "a'b", "", "x;reboot", "wgtun3\n")) {
            assertThrows(IllegalArgumentException::class.java) {
                RootCommands.watchdogCommand(bad, "/d/c.sh")
            }
        }
    }

    @Test
    fun cleanupScriptNeedsASessionId() {
        for (bad in listOf("", "x", "$ID'; reboot; '", ID.uppercase(), "$ID-0")) {
            assertThrows(IllegalArgumentException::class.java) {
                RootCommands.cleanupScript(
                    session().copy(id = bad),
                    "/d/session.json",
                    "/d/cleanup.sh",
                )
            }
        }
    }

    @Test
    fun sessionMarkerMatchesTheSessionFile() {
        // RootSessionStore's settings: the guard greps the file it writes.
        val json = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }
        val written = json.encodeToString(RootSession.serializer(), session())
        assertTrue(RootCommands.sessionMarker(ID) in written)
        assertFalse(RootCommands.sessionMarker(OTHER_ID) in written)
    }

    @Test
    fun sessionFileWithoutIdStillLoads() {
        val json = Json { ignoreUnknownKeys = true }
        val old = json.decodeFromString(RootSession.serializer(), OLD_SESSION_JSON)
        assertEquals("", old.id)
        assertEquals(23456, old.netId)
    }

    @Test
    fun networkDestroyIsBoundsChecked() {
        assertEquals("ndc network destroy 23456", RootCommands.networkDestroy(23456))
        assertThrows(IllegalArgumentException::class.java) { RootCommands.networkDestroy(100) }
        assertThrows(IllegalArgumentException::class.java) { RootCommands.networkDestroy(64512) }
    }

    @Test
    fun orphanSweepClearsOurPrioritiesAndTheDnsTable() =
        assertEquals(
            listOf(
                "while ip rule del pref 12999 2>/dev/null; do :; done",
                "while ip -6 rule del pref 12999 2>/dev/null; do :; done",
                "while ip rule del pref 12998 2>/dev/null; do :; done",
                "while ip -6 rule del pref 12998 2>/dev/null; do :; done",
                "ip route flush table 31950",
                "ip -6 route flush table 31950",
            ),
            RootCommands.orphanSweep(),
        )

    @Test
    fun invalidSearchDomainsAreDroppedFromHelperDns() {
        val cmds =
            RootCommands.networkSetup(
                setup()
                    .copy(searchDomains = listOf("corp.example", "x'; reboot; '", "a b", "b.org")),
            )
        assertTrue("'/data/h' dns 23456 '198.18.0.2' 'corp.example,b.org'" in cmds)
        assertTrue(cmds.none { "reboot" in it })
    }

    @Test
    fun allInvalidSearchDomainsBecomeEmptyArgument() {
        val cmds =
            RootCommands.networkSetup(setup().copy(searchDomains = listOf("x'; reboot; '", "")))
        assertTrue("'/data/h' dns 23456 '198.18.0.2' ''" in cmds)
    }

    @Test
    fun dnsServersAreQuotedAndCommaJoined() {
        val cmds =
            RootCommands.networkSetup(setup().copy(dnsServers = listOf("198.18.0.2", "fd00::53")))
        assertTrue("'/data/h' dns 23456 '198.18.0.2,fd00::53' ''" in cmds)
    }

    @Test
    fun noHelperDnsWithoutServers() =
        assertTrue(
            RootCommands.networkSetup(setup().copy(dnsServers = emptyList())).none {
                " dns " in it
            },
        )

    @Test
    fun secondIpv4AddressUsesIpAddrAdd() {
        val cmds =
            RootCommands.networkSetup(setup().copy(addresses = listOf(v4, net("10.3.0.2/24"))))
        assertEquals(1, cmds.count { it.startsWith("ndc interface setcfg") })
        assertTrue("ndc interface setcfg 'wgtun3' '10.2.0.2' 32" in cmds)
        assertTrue("ip addr add '10.3.0.2/24' dev 'wgtun3'" in cmds)
    }

    @Test
    fun ipv6AddressUsesIpDash6AddrAdd() {
        val cmds = RootCommands.networkSetup(setup().copy(addresses = listOf(v4, net("fd00::2"))))
        assertTrue("ip -6 addr add 'fd00::2/128' dev 'wgtun3'" in cmds)
        assertEquals(1, cmds.count { it.startsWith("ndc interface setcfg") })
    }

    @Test
    fun blockIpv4AddsUnreachableDefaultRoute() {
        val cmds = RootCommands.networkSetup(setup().copy(blockIpv4 = true))
        assertTrue("ndc network route add 23456 'wgtun3' '0.0.0.0/0' unreachable" in cmds)
        assertTrue(cmds.none { it.endsWith("'::/0' unreachable") })
    }

    @Test
    fun blockIpv6AddsUnreachableDefaultRouteAndEnablesIpv6() {
        val cmds =
            RootCommands.networkSetup(
                setup(capture = emptyList(), routes = listOf("0.0.0.0/0")).copy(blockIpv6 = true),
            )
        val enable = cmds.indexOf(enableIpv6)
        val block = cmds.indexOf("ndc network route add 23456 'wgtun3' '::/0' unreachable")
        assertTrue(enable >= 0)
        assertTrue(block >= 0)
        assertTrue(enable < block)
        assertTrue(cmds.none { it.endsWith("'0.0.0.0/0' unreachable") })
    }

    @Test
    fun noUnreachableRoutesByDefault() =
        assertTrue(RootCommands.networkSetup(setup()).none { it.endsWith(" unreachable") })

    @Test
    fun ipv6RouteAloneEnablesIpv6BeforeIt() {
        val cmds = RootCommands.networkSetup(setup(capture = emptyList()))
        val enable = cmds.indexOf(enableIpv6)
        val route = cmds.indexOf("ndc network route add 23456 'wgtun3' '::/0'")
        assertTrue(enable >= 0)
        assertTrue(route >= 0)
        assertTrue(enable < route)
    }

    @Test
    fun ipv6AddressAloneEnablesIpv6BeforeIt() {
        val cmds =
            RootCommands.networkSetup(
                setup(capture = emptyList(), routes = listOf("0.0.0.0/0"))
                    .copy(addresses = listOf(v4, net("fd00::2"))),
            )
        val enable = cmds.indexOf(enableIpv6)
        val address = cmds.indexOf("ip -6 addr add 'fd00::2/128' dev 'wgtun3'")
        assertTrue(enable >= 0)
        assertTrue(address >= 0)
        assertTrue(enable < address)
    }

    @Test
    fun ipv6NotEnabledWithoutAnyIpv6Need() {
        val cmds =
            RootCommands.networkSetup(setup(capture = emptyList(), routes = listOf("0.0.0.0/0")))
        assertTrue(cmds.none { "ipv6" in it })
    }

    @Test
    fun noRoutingRangesMeansNoRulesAndNoUsers() {
        val cmds = RootCommands.networkSetup(setup().copy(routingRanges = emptyList()))
        assertTrue(cmds.none { "pref 12999" in it || it.startsWith("ndc network users add") })
    }

    // --- ndc exits 0 whatever happens; only its reply line tells success from failure ---

    @Test
    fun ndcSuccessReplies() {
        assertTrue(RootCommands.isNdcOk(listOf("200 0 success")))
        assertTrue(RootCommands.isNdcOk(listOf("200 0 Interface configuration set")))
    }

    @Test
    fun ndcFailureReplies() {
        assertFalse(
            RootCommands.isNdcOk(listOf("400 0 createVirtualNetwork() failed (File exists)")),
        )
        assertFalse(RootCommands.isNdcOk(listOf("500 0 Command not recognized")))
    }

    @Test
    fun ndcWithoutOutputFailed() {
        assertFalse(RootCommands.isNdcOk(emptyList()))
        assertFalse(RootCommands.isNdcOk(listOf("", "  ")))
    }

    @Test
    fun ndcTrailingBlankLineIsIgnored() =
        assertTrue(RootCommands.isNdcOk(listOf("200 0 success", "")))

    @Test
    fun ndcOnlyTheLastReplyCounts() {
        assertFalse(RootCommands.isNdcOk(listOf("200 0 success", "400 0 failed")))
        assertFalse(RootCommands.isNdcOk(listOf("2000 0 success")))
    }

    // Seen on Android 16 when a restarted app and the dead session's cleanup script race
    private val gone = listOf("400 0 destroyNetwork() failed (Machine is not on the network)")

    @Test
    fun destroyingAGoneNetworkSucceeded() =
        assertTrue(RootCommands.isAlreadyDestroyed(RootCommands.networkDestroy(7822), gone))

    @Test
    fun goneReplyCountsOnlyForDestroy() {
        assertFalse(RootCommands.isAlreadyDestroyed(RootCommands.networkCreate(7822), gone))
        assertFalse(
            RootCommands.isAlreadyDestroyed(
                RootCommands.networkDestroy(7822),
                listOf("400 0 destroyNetwork() failed (Device or resource busy)"),
            ),
        )
    }

    @Test
    fun usersBatchBoundaryAt18() {
        fun users(count: Int) =
            RootCommands.networkSetup(
                    setup().copy(routingRanges = (0 until count).map { UidRange(it * 2, it * 2) }),
                )
                .count { it.startsWith("ndc network users add") }
        assertEquals(1, users(18))
        assertEquals(2, users(19))
    }

    private companion object {
        const val ID = "0b8e7c52-3f4a-4d1e-9a6b-2c5d8e1f7a90"
        const val OTHER_ID = "f3a1c9d2-7b6e-4f85-a0c4-9d2e1b3a6c57"
        const val OLD_SESSION_JSON =
            """{"netId":23456,"ifName":"wgtun3","uid":10414,"bootId":"boot","uidRanges":[],""" +
                """"dnsCaptureRanges":[],"dnsTable":null}"""
    }
}
