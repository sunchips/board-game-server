package com.sanchitb.boardgame.api.dto

import com.fasterxml.jackson.annotation.JsonProperty

data class GameSummary(
    val slug: String,
    val displayName: String,
    val yearPublished: Int?,
    val identityOptions: List<String>,
    val endStateFields: List<EndStateFieldSpec>,
    val supportsTeams: Boolean,
    val supportsElimination: Boolean,
    /**
     * Fully cooperative game (e.g. Hanabi, Pandemic). When true, `winners` on a
     * record is conventionally all-or-nothing: either every player index is
     * listed (team win) or the array is empty (team loss). Clients should
     * surface a single team-won toggle rather than a per-player picker.
     */
    @JsonProperty("is_cooperative") val isCooperative: Boolean,
    val variants: List<String>,
    /**
     * end_state key to multiplier; a player's total is the sum of value times
     * multiplier, with a true boolean counting as 1. Null when the game's total
     * isn't derived (it records a score directly, or has none).
     */
    val scoreFormula: Map<String, Int>?,
    /** Exactly this many [variants] make up a session. Null when any number is fine. */
    val requiredVariantCount: Int?,
    /** Always present, so clients can tell "none" from a server that predates this field. */
    val achievements: List<AchievementSpec>,
)

data class EndStateFieldSpec(
    val key: String,
    val type: String,
    val min: Int?,
    val max: Int?,
    val label: String,
    /** Heading to show the field under. Null when it stands on its own. */
    val group: String?,
)

data class AchievementSpec(
    /** Also the boolean end_state key that stores the result. */
    val slug: String,
    val name: String,
    val description: String,
    /**
     * Passed through from the schema's `x-achievements`, so a new condition type
     * needs no server change. Clients skip achievements with a type they don't know.
     */
    val condition: Map<String, Any?>,
)
