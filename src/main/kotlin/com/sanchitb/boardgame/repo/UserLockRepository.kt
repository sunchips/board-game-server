package com.sanchitb.boardgame.repo

import com.sanchitb.boardgame.domain.UserEntity
import jakarta.persistence.LockModeType
import org.springframework.data.jpa.repository.Lock
import org.springframework.data.repository.Repository
import java.util.Optional
import java.util.UUID

interface UserLockRepository : Repository<UserEntity, UUID> {

    /**
     * Holds the user's row until the surrounding transaction ends, so work that
     * must not overlap for one user runs one at a time.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    fun findWithLockById(id: UUID): Optional<UserEntity>
}
