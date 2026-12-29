package com.sanchitb.boardgame

import com.sanchitb.boardgame.api.dto.HeadToHeadStats
import com.sanchitb.boardgame.api.dto.PlayerStats
import com.sanchitb.boardgame.api.dto.StatsResponse
import com.sanchitb.boardgame.service.StatsCalculator
import com.sanchitb.boardgame.service.StatsCalculator.Play
import com.sanchitb.boardgame.service.StatsCalculator.RosterPlayer
import com.sanchitb.boardgame.service.StatsCalculator.Seat
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.LocalDate
import java.util.UUID

/** The counting rules documented on [StatsCalculator], without Spring or a database. */
class StatsCalculatorTest {

    private val alexId = UUID.fromString("00000000-0000-0000-0000-00000000000a")
    private val beaId = UUID.fromString("00000000-0000-0000-0000-00000000000b")
    private val camId = UUID.fromString("00000000-0000-0000-0000-00000000000c")
    private val roster = listOf(
        RosterPlayer(alexId, "Alex", isSelf = true),
        RosterPlayer(beaId, "Bea", isSelf = false),
        RosterPlayer(camId, "Cam", isSelf = false),
    )

    @Test
    fun `no records gives empty stats`() {
        assertEquals(StatsResponse(0, emptyList(), emptyList(), emptyList()), StatsCalculator.calculate(emptyList(), roster))
    }

    @Test
    fun `counts plays per game with the last played date`() {
        val stats = StatsCalculator.calculate(
            listOf(
                play("catan", "2026-03-01", listOf(0), alex(), bea()),
                play("calico", "2026-02-01", listOf(0), alex(), bea()),
                play("catan", "2026-01-01", listOf(1), alex(), bea()),
            ),
            roster,
        )
        assertEquals(3, stats.totalPlays)
        assertEquals(listOf("catan", "calico"), stats.games.map { it.game })
        assertEquals(listOf(2, 1), stats.games.map { it.plays })
        assertEquals(LocalDate.parse("2026-03-01"), stats.games[0].lastPlayed)
    }

    @Test
    fun `win rate is wins over plays`() {
        val stats = StatsCalculator.calculate(
            listOf(
                play("catan", "2026-01-04", listOf(0), alex(), bea()),
                play("catan", "2026-01-03", listOf(1), alex(), bea()),
                play("catan", "2026-01-02", listOf(0), alex(), bea()),
                play("catan", "2026-01-01", listOf(0), alex(), bea()),
            ),
            roster,
        )
        assertEquals(
            PlayerStats(alexId.toString(), alexId, "Alex", isSelf = true, plays = 4, wins = 3, winRate = 0.75),
            stats.players[0],
        )
        assertEquals(0.25, stats.player("Bea").winRate)
        assertEquals(listOf(HeadToHeadStats(alexId.toString(), beaId.toString(), 4, 3, 1)), stats.headToHead)
    }

    @Test
    fun `a tie is a win for each winner`() {
        val stats = StatsCalculator.calculate(
            listOf(play("catan", "2026-01-01", listOf(0, 1), alex(), bea(), cam())),
            roster,
        )
        assertEquals(listOf(1, 1, 0), listOf("Alex", "Bea", "Cam").map { stats.player(it).wins })
        assertEquals(Triple(1, 1, 1), stats.meeting(alexId, beaId))
        assertEquals(Triple(1, 1, 0), stats.meeting(alexId, camId))
    }

    @Test
    fun `cooperative games count for plays and win rate but not head-to-head`() {
        val stats = StatsCalculator.calculate(
            listOf(
                play("hanabi", "2026-01-02", listOf(0, 1), alex(), bea(), cooperative = true),
                play("hanabi", "2026-01-01", emptyList(), alex(), bea(), cooperative = true),
            ),
            roster,
        )
        assertEquals(2, stats.player("Alex").plays)
        assertEquals(0.5, stats.player("Alex").winRate)
        assertTrue(stats.headToHead.isEmpty())
    }

    @Test
    fun `teammates are not opponents`() {
        val stats = StatsCalculator.calculate(
            listOf(play("codenames", "2026-01-01", listOf(0, 1), alex(team = 1), bea(team = 1), cam(team = 2))),
            roster,
        )
        assertNull(stats.meeting(alexId, beaId))
        assertEquals(Triple(1, 1, 0), stats.meeting(alexId, camId))
        assertEquals(Triple(1, 1, 0), stats.meeting(beaId, camId))
    }

    @Test
    fun `a renamed player keeps one entry under the roster name`() {
        val stats = StatsCalculator.calculate(
            listOf(
                play("catan", "2026-01-02", listOf(0), Seat("Al", alexId, null)),
                play("catan", "2026-01-01", listOf(0), Seat("Alexander", alexId, null)),
            ),
            roster,
        )
        assertEquals(listOf("Alex"), stats.players.map { it.name })
        assertEquals(2, stats.players[0].plays)
    }

    @Test
    fun `old seats without an id are matched by name ignoring case`() {
        val stats = StatsCalculator.calculate(
            listOf(
                play("catan", "2026-01-03", listOf(0), alex(), Seat("Zed", null, null)),
                play("catan", "2026-01-02", listOf(1), Seat(" ALEX ", null, null), Seat("zed", null, null)),
            ),
            roster,
        )
        assertEquals(2, stats.players.size)
        assertEquals(2, stats.player("Alex").plays)
        val zed = stats.player("Zed")
        assertEquals(2, zed.plays)
        assertEquals("name:zed", zed.key)
        assertNull(zed.savedPlayerId)
    }

    @Test
    fun `a player deleted from the roster keeps the most recent recorded name`() {
        val goneId = UUID.randomUUID()
        val stats = StatsCalculator.calculate(
            listOf(
                play("catan", "2026-01-02", listOf(0), Seat("New name", goneId, null)),
                play("catan", "2026-01-01", listOf(0), Seat("Old name", goneId, null)),
            ),
            roster,
        )
        assertEquals(listOf("New name"), stats.players.map { it.name })
        assertEquals(goneId, stats.players[0].savedPlayerId)
    }

    @Test
    fun `a player in two seats counts once and never meets themselves`() {
        val stats = StatsCalculator.calculate(
            listOf(play("catan", "2026-01-01", listOf(1), alex(), alex(), bea())),
            roster,
        )
        assertEquals(1, stats.player("Alex").plays)
        assertEquals(1, stats.player("Alex").wins)
        assertEquals(1, stats.headToHead.size)
        assertEquals(Triple(1, 1, 0), stats.meeting(alexId, beaId))
    }

    private fun alex(team: Int? = null) = Seat("Alex", alexId, team)
    private fun bea(team: Int? = null) = Seat("Bea", beaId, team)
    private fun cam(team: Int? = null) = Seat("Cam", camId, team)

    private fun play(
        game: String,
        date: String,
        winners: List<Int>,
        vararg seats: Seat,
        cooperative: Boolean = false,
    ) = Play(game, LocalDate.parse(date), cooperative, winners, seats.toList())

    private fun StatsResponse.player(name: String): PlayerStats = players.single { it.name == name }

    /** Games, wins for [a], wins for [b]; null when the two never met. */
    private fun StatsResponse.meeting(a: UUID, b: UUID): Triple<Int, Int, Int>? {
        val (first, second) = a.toString() to b.toString()
        headToHead.firstOrNull { it.playerA == first && it.playerB == second }
            ?.let { return Triple(it.gamesTogether, it.winsA, it.winsB) }
        return headToHead.firstOrNull { it.playerA == second && it.playerB == first }
            ?.let { Triple(it.gamesTogether, it.winsB, it.winsA) }
    }
}
