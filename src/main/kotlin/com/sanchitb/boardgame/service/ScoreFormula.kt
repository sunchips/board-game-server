package com.sanchitb.boardgame.service

import com.fasterxml.jackson.databind.JsonNode
import org.slf4j.LoggerFactory

private val log = LoggerFactory.getLogger("com.sanchitb.boardgame.service.ScoreFormula")

/**
 * Union the `x-score-formula` maps of [schemas] (label to schema). Same rules as
 * `merge_variant_schemas` in board-game-record's tools/validate.py: the first
 * multiplier for a key is kept, and a different one later is a conflict.
 */
internal fun mergeScoreFormulas(
    schemas: List<Pair<String, JsonNode>>,
): Pair<Map<String, Int>, List<String>> {
    val merged = linkedMapOf<String, Int>()
    val owner = mutableMapOf<String, String>()
    val conflicts = mutableListOf<String>()
    for ((label, schema) in schemas) {
        val formula = schema.path("x-score-formula")
        for (key in formula.fieldNames()) {
            val multiplier = formula.path(key).asInt()
            val existing = merged[key]
            if (existing != null && existing != multiplier) {
                conflicts.add("x-score-formula.$key: ${owner[key]}=$existing vs $label=$multiplier")
            } else {
                merged[key] = multiplier
                owner[key] = label
            }
        }
    }
    return merged to conflicts
}

/**
 * The one formula a game summary exposes: base plus every variant. A record
 * never holds keys of a variant it didn't play, and missing keys count as 0, so
 * this gives the same total as merging only the variants that were played.
 *
 * Null (no derived total) when the base schema has no formula, or when schemas
 * disagree on a multiplier, since a single map can't then be right for all.
 */
internal fun gameScoreFormula(
    slug: String,
    base: JsonNode,
    variants: Map<String, JsonNode>,
): Map<String, Int>? {
    if (base.path("x-score-formula").isEmpty) return null
    val (merged, conflicts) = mergeScoreFormulas(listOf(slug to base) + variants.toSortedMap().toList())
    if (conflicts.isNotEmpty()) {
        log.warn("No score formula exposed for {}: {}", slug, conflicts)
        return null
    }
    return merged
}
