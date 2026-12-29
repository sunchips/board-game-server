package com.sanchitb.boardgame.repo

import com.sanchitb.boardgame.domain.UserEntity
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import java.util.Optional
import java.util.UUID

interface UserRepository : JpaRepository<UserEntity, UUID> {
    fun findByAppleSub(appleSub: String): Optional<UserEntity>

    /**
     * Single DELETE; the database cascades it to every table that references
     * `users`. Returns 0 instead of throwing when the row is already gone, so
     * two overlapping account deletions both succeed.
     */
    @Modifying
    @Query("DELETE FROM UserEntity u WHERE u.id = :id")
    fun deleteAccount(id: UUID): Int
}
