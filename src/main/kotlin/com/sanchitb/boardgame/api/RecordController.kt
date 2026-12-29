package com.sanchitb.boardgame.api

import com.sanchitb.boardgame.api.dto.RecordResponse
import com.sanchitb.boardgame.auth.userId
import com.sanchitb.boardgame.service.RecordService
import jakarta.servlet.http.HttpServletRequest
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestHeader
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import java.util.UUID

@RestController
@RequestMapping("/api/records")
class RecordController(
    private val records: RecordService,
) {

    /**
     * Body accepted as raw JSON text and parsed with our Jackson 2 mapper — the
     * schema validator (networknt) speaks Jackson 2, and we don't want Spring Boot
     * 4's Jackson 3 converter in the critical path for creation.
     *
     * Clients that may retry send an `Idempotency-Key` header holding a UUID they
     * generated for this record. Repeating the key returns the original record,
     * whatever the repeated body says; to change it, PUT to the returned id.
     */
    @PostMapping(consumes = [MediaType.APPLICATION_JSON_VALUE])
    fun create(
        request: HttpServletRequest,
        @RequestHeader(name = IDEMPOTENCY_KEY_HEADER, required = false) idempotencyKey: UUID?,
        @RequestBody body: String,
    ): ResponseEntity<RecordResponse> =
        ResponseEntity.status(HttpStatus.CREATED).body(records.create(request.userId(), body, idempotencyKey))

    /**
     * The body stays a bare array for app versions that predate paging, so the
     * cursor for the next page travels in a header. No header means last page.
     */
    @GetMapping
    fun list(
        request: HttpServletRequest,
        @RequestParam(required = false) game: String?,
        @RequestParam(required = false, defaultValue = "100") limit: Int,
        @RequestParam(required = false) cursor: String?,
    ): ResponseEntity<List<RecordResponse>> {
        val page = records.list(request.userId(), game, limit, cursor)
        val response = ResponseEntity.ok()
        page.nextCursor?.let { response.header(NEXT_CURSOR_HEADER, it) }
        return response.body(page.records)
    }

    @GetMapping("/{id}")
    fun get(
        request: HttpServletRequest,
        @PathVariable id: UUID,
    ): RecordResponse = records.findById(request.userId(), id)

    @PutMapping("/{id}", consumes = [MediaType.APPLICATION_JSON_VALUE])
    fun update(
        request: HttpServletRequest,
        @PathVariable id: UUID,
        @RequestBody body: String,
    ): RecordResponse = records.update(request.userId(), id, body)

    @DeleteMapping("/{id}")
    fun delete(
        request: HttpServletRequest,
        @PathVariable id: UUID,
    ): ResponseEntity<Void> {
        records.delete(request.userId(), id)
        return ResponseEntity.noContent().build()
    }

    private companion object {
        const val NEXT_CURSOR_HEADER = "X-Next-Cursor"
        const val IDEMPOTENCY_KEY_HEADER = "Idempotency-Key"
    }
}
