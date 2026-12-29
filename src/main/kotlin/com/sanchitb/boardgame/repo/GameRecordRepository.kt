package com.sanchitb.boardgame.repo

import com.sanchitb.boardgame.domain.GameRecordEntity
import org.springframework.data.domain.Pageable
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query
import java.time.Instant
import java.util.Optional
import java.util.UUID

interface GameRecordRepository : JpaRepository<GameRecordEntity, UUID> {

    /**
     * Keyset page: rows strictly after (beforeCreatedAt, beforeId) in list order.
     * The `<=` bound looks redundant but lets Postgres seek straight to the
     * position in the paging index instead of filtering every newer row.
     */
    @Query(
        "SELECT r FROM GameRecordEntity r WHERE r.userId = :userId " +
            "AND r.createdAt <= :beforeCreatedAt AND (r.createdAt < :beforeCreatedAt OR r.id < :beforeId) " +
            "ORDER BY r.createdAt DESC, r.id DESC",
    )
    fun findPageForUser(
        userId: UUID,
        beforeCreatedAt: Instant,
        beforeId: UUID,
        pageable: Pageable,
    ): List<GameRecordEntity>

    /** Same as [findPageForUser], restricted to one game. */
    @Query(
        "SELECT r FROM GameRecordEntity r WHERE r.userId = :userId AND r.game = :game " +
            "AND r.createdAt <= :beforeCreatedAt AND (r.createdAt < :beforeCreatedAt OR r.id < :beforeId) " +
            "ORDER BY r.createdAt DESC, r.id DESC",
    )
    fun findPageForUserAndGame(
        userId: UUID,
        game: String,
        beforeCreatedAt: Instant,
        beforeId: UUID,
        pageable: Pageable,
    ): List<GameRecordEntity>

    fun findByIdAndUserId(id: UUID, userId: UUID): Optional<GameRecordEntity>

    fun findByUserIdAndIdempotencyKey(userId: UUID, idempotencyKey: UUID): Optional<GameRecordEntity>

    /**
     * Per-user delete that doubles as the ownership check — returns 0 when the
     * row doesn't exist OR belongs to another user. Service layer turns that
     * into a 404 so foreign-user deletes leak no information.
     */
    fun deleteByIdAndUserId(id: UUID, userId: UUID): Long
}
