package com.sanchitb.boardgame.api

import com.sanchitb.boardgame.api.dto.StatsResponse
import com.sanchitb.boardgame.auth.userId
import com.sanchitb.boardgame.service.StatsService
import jakarta.servlet.http.HttpServletRequest
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController

@RestController
@RequestMapping("/api/stats")
class StatsController(
    private val stats: StatsService,
) {

    /** Stats over all of the caller's records, or only those of one [game] slug. */
    @GetMapping
    fun get(
        request: HttpServletRequest,
        @RequestParam(required = false) game: String?,
    ): StatsResponse = stats.stats(request.userId(), game)
}
