package com.sanchitb.boardgame.service

import java.nio.ByteBuffer
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.Base64
import java.util.UUID

/**
 * Position in a record list ordered by created_at DESC, id DESC: a page holds the
 * rows strictly after it. Encoded as base64url(epoch microseconds, record id).
 * Microseconds are exactly what Postgres stores, so rows created within the same
 * millisecond are neither skipped nor repeated.
 *
 * It carries no user id because it grants nothing: queries always filter by the
 * authenticated user, so someone else's cursor only picks a position in your own list.
 */
data class RecordCursor(val createdAt: Instant, val id: UUID) {

    fun encode(): String {
        val bytes = ByteBuffer.allocate(BYTE_LENGTH)
            .putLong(ChronoUnit.MICROS.between(Instant.EPOCH, createdAt))
            .putLong(id.mostSignificantBits)
            .putLong(id.leastSignificantBits)
            .array()
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    }

    companion object {
        private const val BYTE_LENGTH = 3 * Long.SIZE_BYTES

        /** Sorts before every real record, so paging from here yields the first page. */
        val START = RecordCursor(Instant.parse("9999-12-31T00:00:00Z"), UUID(-1L, -1L))

        /** Throws [IllegalArgumentException] (mapped to a 400) when [raw] isn't a cursor we issued. */
        fun decode(raw: String): RecordCursor {
            val bytes = try {
                Base64.getUrlDecoder().decode(raw)
            } catch (ex: IllegalArgumentException) {
                throw IllegalArgumentException(MALFORMED, ex)
            }
            require(bytes.size == BYTE_LENGTH) { MALFORMED }
            val buffer = ByteBuffer.wrap(bytes)
            val createdAt = Instant.EPOCH.plus(buffer.getLong(), ChronoUnit.MICROS)
            // Outside this range Postgres may reject the timestamp, which would be a 500.
            require(createdAt >= Instant.EPOCH && createdAt <= START.createdAt) { MALFORMED }
            return RecordCursor(createdAt, UUID(buffer.getLong(), buffer.getLong()))
        }

        private const val MALFORMED = "Malformed cursor"
    }
}
