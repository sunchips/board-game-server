package com.sanchitb.boardgame.repo

import com.sanchitb.boardgame.domain.GameRecordEntity
import org.springframework.data.repository.Repository
import java.util.UUID

/** Unpaged, per-user reads for stats. Everything else goes through [GameRecordRepository]. */
interface StatsRepository : Repository<GameRecordEntity, UUID> {
    fun findAllByUserIdOrderByDateDescCreatedAtDesc(userId: UUID): List<GameRecordEntity>
    fun findAllByUserIdAndGameOrderByDateDescCreatedAtDesc(userId: UUID, game: String): List<GameRecordEntity>
}
