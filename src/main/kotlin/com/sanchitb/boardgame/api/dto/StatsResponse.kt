package com.sanchitb.boardgame.api.dto

import com.fasterxml.jackson.annotation.JsonFormat
import com.fasterxml.jackson.annotation.JsonProperty
import java.time.LocalDate
import java.util.UUID

/** Body of `GET /api/stats`. The counting rules live on [com.sanchitb.boardgame.service.StatsCalculator]. */
data class StatsResponse(
    val totalPlays: Int,
    /** Most played first. */
    val games: List<GameStats>,
    /** Most plays first, then highest win rate. */
    val players: List<PlayerStats>,
    /** One entry per pair that has met as opponents, most games first. */
    val headToHead: List<HeadToHeadStats>,
)

data class GameStats(
    val game: String,
    val plays: Int,
    @JsonFormat(shape = JsonFormat.Shape.STRING, pattern = "yyyy-MM-dd")
    val lastPlayed: LocalDate,
)

data class PlayerStats(
    /** Stable id within one response; what [HeadToHeadStats] refers to. */
    val key: String,
    /** Null only for players known by name alone (old records). */
    val savedPlayerId: UUID?,
    val name: String,
    @JsonProperty("is_self") val isSelf: Boolean,
    val plays: Int,
    val wins: Int,
    /** wins / plays, from 0 to 1. */
    val winRate: Double,
)

data class HeadToHeadStats(
    /** [PlayerStats.key] of each side. A comes before B in `players`. */
    val playerA: String,
    val playerB: String,
    /** Games in which the two were opponents. */
    val gamesTogether: Int,
    val winsA: Int,
    val winsB: Int,
)
