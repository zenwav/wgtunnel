package com.zaneschepke.wireguardautotunnel.root

import com.wgtunnel.backend.root.AppSelection
import com.wgtunnel.backend.root.UidRange
import com.wgtunnel.backend.root.UidRanges
import org.junit.Assert.assertEquals
import org.junit.Test

class UidRangesTest {
    private fun r(a: Int, b: Int = a) = UidRange(a, b)

    @Test
    fun includeAddsSandboxAndOwnUid() =
        assertEquals(
            listOf(r(10308), r(10414), r(10489), r(20308), r(20414), r(20489)),
            UidRanges.tunnelRanges(0, AppSelection.INCLUDE, setOf(10308, 10489), 10414, true, true),
        )

    @Test
    fun includeWithoutOwnUid() =
        assertEquals(
            listOf(r(10308), r(10489), r(20308), r(20489)),
            UidRanges.tunnelRanges(
                0,
                AppSelection.INCLUDE,
                setOf(10308, 10489),
                10414,
                false,
                true,
            ),
        )

    @Test
    fun excludeRemovesAppsAndSandbox() =
        assertEquals(
            listOf(r(0, 10307), r(10309, 20307), r(20309, 99999)),
            UidRanges.tunnelRanges(0, AppSelection.EXCLUDE, setOf(10308, 10414), 10414, true, true),
        )

    @Test
    fun excludeCanRemoveOwnUid() =
        assertEquals(
            listOf(
                r(0, 10307),
                r(10309, 10413),
                r(10415, 20307),
                r(20309, 20413),
                r(20415, 99999),
            ),
            UidRanges.tunnelRanges(
                0,
                AppSelection.EXCLUDE,
                setOf(10308, 10414),
                10414,
                false,
                true,
            ),
        )

    @Test
    fun allCoversUserRange() =
        assertEquals(
            listOf(r(0, 99999)),
            UidRanges.tunnelRanges(0, AppSelection.ALL, emptySet(), 10414, true, true),
        )

    @Test
    fun workProfileUserOffset() =
        assertEquals(
            listOf(r(1010308), r(1010414), r(1020308), r(1020414)),
            UidRanges.tunnelRanges(10, AppSelection.INCLUDE, setOf(1010308), 1010414, true, true),
        )

    @Test
    fun adjacentUidsMerge() =
        assertEquals(
            listOf(r(10515, 10516)),
            UidRanges.tunnelRanges(
                0,
                AppSelection.INCLUDE,
                setOf(10515, 10516),
                10414,
                false,
                false,
            ),
        )

    @Test
    fun dnsCaptureKeepsOnlyAppsMinusExcluded() =
        assertEquals(
            listOf(
                r(10000, 10318),
                r(10320, 10413),
                r(10415, 20318),
                r(20320, 20413),
                r(20415, 29999),
            ),
            UidRanges.dnsCaptureRanges(listOf(r(0, 99999)), 0, setOf(10414, 10319), true),
        )

    @Test
    fun dnsCaptureFromIncludeDropsOwnUid() =
        assertEquals(
            listOf(r(10308), r(20308)),
            UidRanges.dnsCaptureRanges(
                listOf(r(10308), r(10414), r(20308), r(20414)),
                0,
                setOf(10414),
                true,
            ),
        )

    @Test
    fun dnsCaptureWithoutSandbox() =
        assertEquals(
            listOf(r(10000, 10413), r(10415, 19999)),
            UidRanges.dnsCaptureRanges(listOf(r(0, 99999)), 0, setOf(10414), false),
        )

    @Test
    fun uidsForSkipsUnknownPackages() =
        assertEquals(setOf(10001), UidRanges.uidsFor(listOf("a", "b"), mapOf("a" to 10001)::get))

    @Test fun toArgFormat() = assertEquals("10308-10308", r(10308).toArg())
}
