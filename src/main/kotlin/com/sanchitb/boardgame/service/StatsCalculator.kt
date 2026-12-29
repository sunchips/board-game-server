package com.sanchitb.boardgame.service

import com.sanchitb.boardgame.api.dto.GameStats
import com.sanchitb.boardgame.api.dto.HeadToHeadStats
import com.sanchitb.boardgame.api.dto.PlayerStats
import com.sanchitb.boardgame.api.dto.StatsResponse
import java.time.LocalDate
import java.util.UUID

/**
 * Turns one user's records into plays, win rates and head-to-head results.
 *
 * Rules:
 *  - A player is identified by `saved_player_id`. Seats without one (old rows)
 *    are matched by trimmed, case-insensitive name: to the oldest roster entry
 *    with that name, or else to other such seats with the same name.
 *  - The name shown is the roster's current name. If the roster entry is gone,
 *    it is the name used in the most recent record.
 *  - Everyone listed in `winners` gets a win, so a tie is a win for each winner.
 *  - Win rate is wins / plays. Cooperative games count towards both.
 *  - Head-to-head covers opponents only: cooperative games are left out, and so
 *    are games in which the two shared a team. A game neither of them won still
 *    counts as a game together.
 *  - A player who occupies several seats in one record is counted once for that
 *    record, and won it if any of those seats won.
 */
object StatsCalculator {

    data class Play(
        val game: String,
        val date: LocalDate,
        val cooperative: Boolean,
        val winners: List<Int>,
        val seats: List<Seat>,
    )

    data class Seat(val name: String, val savedPlayerId: UUID?, val team: Int?)

    data class RosterPlayer(val id: UUID, val name: String, val isSelf: Boolean)

    private class Participant(var won: Boolean = false, val teams: MutableSet<Int> = mutableSetOf())

    private class PlayerTally(val savedPlayerId: UUID?, val name: String, val isSelf: Boolean) {
        var plays = 0
        var wins = 0
    }

    private class PairTally {
        var games = 0
        var winsFirst = 0
        var winsSecond = 0
    }

    /**
     * @param plays newest first, which is what decides the name of a player who
     *   is no longer in the roster.
     * @param roster oldest first, which is what decides between roster entries
     *   that share a name.
     */
    fun calculate(plays: List<Play>, roster: List<RosterPlayer>): StatsResponse {
        val rosterById = roster.associateBy { it.id }
        val rosterByName = roster.groupBy { normalize(it.name) }.mapValues { it.value.first() }

        val players = LinkedHashMap<String, PlayerTally>()
        // Keyed by the two player keys in string order.
        val pairs = HashMap<Pair<String, String>, PairTally>()

        for (play in plays) {
            val participants = LinkedHashMap<String, Participant>()
            play.seats.forEachIndexed { index, seat ->
                val id = seat.savedPlayerId ?: rosterByName[normalize(seat.name)]?.id
                val key = id?.toString() ?: "name:${normalize(seat.name)}"
                players.getOrPut(key) {
                    val saved = id?.let { rosterById[it] }
                    PlayerTally(id, saved?.name ?: seat.name.trim(), saved?.isSelf ?: false)
                }
                val participant = participants.getOrPut(key) { Participant() }
                if (index in play.winners) participant.won = true
                seat.team?.let { participant.teams.add(it) }
            }

            for ((key, participant) in participants) {
                val tally = players.getValue(key)
                tally.plays++
                if (participant.won) tally.wins++
            }

            if (!play.cooperative) countPairs(participants, pairs)
        }

        val playerStats = players
            .map { (key, tally) ->
                PlayerStats(
                    key = key,
                    savedPlayerId = tally.savedPlayerId,
                    name = tally.name,
                    isSelf = tally.isSelf,
                    plays = tally.plays,
                    wins = tally.wins,
                    winRate = tally.wins.toDouble() / tally.plays,
                )
            }
            .sortedWith(
                compareByDescending<PlayerStats> { it.plays }
                    .thenByDescending { it.winRate }
                    .thenBy { normalize(it.name) }
                    .thenBy { it.key },
            )

        return StatsResponse(
            totalPlays = plays.size,
            games = gameStats(plays),
            players = playerStats,
            headToHead = headToHeadStats(pairs, playerStats),
        )
    }

    private fun countPairs(
        participants: Map<String, Participant>,
        pairs: MutableMap<Pair<String, String>, PairTally>,
    ) {
        val sorted = participants.entries.sortedBy { it.key }
        for (i in sorted.indices) {
            for (j in i + 1 until sorted.size) {
                val (firstKey, first) = sorted[i]
                val (secondKey, second) = sorted[j]
                if (first.teams.any { it in second.teams }) continue
                val tally = pairs.getOrPut(firstKey to secondKey) { PairTally() }
                tally.games++
                if (first.won) tally.winsFirst++
                if (second.won) tally.winsSecond++
            }
        }
    }

    private fun gameStats(plays: List<Play>): List<GameStats> =
        plays.groupBy { it.game }
            .map { (game, group) ->
                GameStats(game = game, plays = group.size, lastPlayed = group.maxOf { it.date })
            }
            .sortedWith(compareByDescending<GameStats> { it.plays }.thenBy { it.game })

    private fun headToHeadStats(
        pairs: Map<Pair<String, String>, PairTally>,
        players: List<PlayerStats>,
    ): List<HeadToHeadStats> {
        val rank = players.withIndex().associate { (index, player) -> player.key to index }
        return pairs
            .map { (keys, tally) ->
                val (first, second) = keys
                if (rank.getValue(first) < rank.getValue(second)) {
                    HeadToHeadStats(first, second, tally.games, tally.winsFirst, tally.winsSecond)
                } else {
                    HeadToHeadStats(second, first, tally.games, tally.winsSecond, tally.winsFirst)
                }
            }
            .sortedWith(
                compareByDescending<HeadToHeadStats> { it.gamesTogether }
                    .thenBy { rank.getValue(it.playerA) }
                    .thenBy { rank.getValue(it.playerB) },
            )
    }

    private fun normalize(name: String): String = name.trim().lowercase()
}
