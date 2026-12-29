package com.sanchitb.boardgame.service

import com.sanchitb.boardgame.api.dto.StatsResponse
import com.sanchitb.boardgame.domain.GameRecordEntity
import com.sanchitb.boardgame.repo.PlayerRepository
import com.sanchitb.boardgame.repo.StatsRepository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Instant
import java.util.UUID

/** Loads the caller's records and roster and hands them to [StatsCalculator]. */
@Service
class StatsService(
    private val records: StatsRepository,
    private val players: PlayerRepository,
    private val catalog: GameCatalogService,
) {

    @Transactional(readOnly = true)
    fun stats(userId: UUID, game: String?): StatsResponse {
        val rows = if (game.isNullOrBlank()) {
            records.findAllByUserIdOrderByDateDescCreatedAtDesc(userId)
        } else {
            records.findAllByUserIdAndGameOrderByDateDescCreatedAtDesc(userId, game)
        }
        val cooperativeGames = catalog.allGames().filter { it.isCooperative }.map { it.slug }.toSet()
        val roster = players.findAllByUserIdOrderByNameAsc(userId)
            .sortedBy { it.createdAt ?: Instant.EPOCH }
            .map { StatsCalculator.RosterPlayer(id = it.id, name = it.name, isSelf = it.isSelf) }
        return StatsCalculator.calculate(
            plays = rows.map { it.toPlay(cooperative = it.game in cooperativeGames) },
            roster = roster,
        )
    }

    private fun GameRecordEntity.toPlay(cooperative: Boolean) = StatsCalculator.Play(
        game = game,
        date = date,
        cooperative = cooperative,
        winners = winners,
        seats = players.map { player ->
            StatsCalculator.Seat(
                name = player["name"] as String,
                savedPlayerId = (player["saved_player_id"] as? String)
                    ?.let { runCatching { UUID.fromString(it) }.getOrNull() },
                team = (player["team"] as? Number)?.toInt(),
            )
        },
    )
}
