package com.sanchitb.boardgame.service

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.node.ArrayNode
import com.fasterxml.jackson.databind.node.ObjectNode
import com.sanchitb.boardgame.api.dto.AchievementSpec
import org.slf4j.LoggerFactory

private val log = LoggerFactory.getLogger("com.sanchitb.boardgame.service.GamePresentation")

/**
 * How clients show a game, read from the optional `x-` keys of its base schema
 * (docs/SCHEMA.md in board-game-record). Every key has a fallback, so a game
 * needs no entry anywhere in this repo.
 *
 * Reading is lenient: board-game-record's own checks reject malformed keys, and
 * a mistake that slips through should cost one label, not the server's startup.
 */
internal data class GamePresentation(
    val displayName: String,
    val yearPublished: Int?,
    val supportsTeams: Boolean,
    val supportsElimination: Boolean,
    val isCooperative: Boolean,
    val requiredVariantCount: Int?,
    val achievements: List<AchievementSpec>,
    private val labels: Map<String, String>,
    /** end_state key to group name. */
    private val groups: Map<String, String>,
) {
    fun label(key: String): String =
        labels[key] ?: achievements.firstOrNull { it.slug == key }?.name ?: labelFromKey(key)

    fun group(key: String): String? = groups[key]

    companion object {
        fun from(slug: String, schema: JsonNode): GamePresentation {
            val playerProps = schema.at("/properties/players/items/properties")
            return GamePresentation(
                displayName = schema.path("x-display-name").text()
                    ?: schema.path("title").text()?.substringBefore(" — ")?.trim()?.ifEmpty { null }
                    ?: slug.split('-').joinToString(" ") { it.capitalised() },
                yearPublished = schema.path("x-year-published").int(),
                supportsTeams = schema.path("x-teams").asBoolean(false) || playerProps.has("team"),
                supportsElimination = schema.path("x-elimination").asBoolean(false) || playerProps.has("eliminated"),
                isCooperative = schema.path("x-cooperative").asBoolean(false),
                requiredVariantCount = schema.path("x-required-variant-count").int(),
                achievements = schema.path("x-achievements").mapNotNull { achievement(slug, it) },
                labels = schema.path("x-field-labels").fields().asSequence()
                    .mapNotNull { (key, label) -> label.text()?.let { key to it } }
                    .toMap(),
                groups = schema.path("x-field-groups").fields().asSequence()
                    .flatMap { (name, keys) -> keys.map { it.asText() to name } }
                    .toMap(),
            )
        }

        @Suppress("UNCHECKED_CAST")
        private fun achievement(game: String, node: JsonNode): AchievementSpec? {
            val slug = node.path("slug").text()
            val name = node.path("name").text()
            val condition = node.path("condition")
            if (slug == null || name == null || !condition.isObject) {
                log.warn("Ignoring a malformed achievement of {}: {}", game, node)
                return null
            }
            return AchievementSpec(
                slug = slug,
                name = name,
                description = node.path("description").text().orEmpty(),
                condition = plainValue(condition) as Map<String, Any?>,
            )
        }
    }
}

/** "fief_vp" becomes "Fief VP". */
internal fun labelFromKey(key: String): String =
    key.split('_').joinToString(" ") { if (it == "vp") "VP" else it.capitalised() }

private fun String.capitalised(): String = replaceFirstChar { it.uppercase() }

private fun JsonNode.text(): String? = if (isTextual) textValue().trim().ifEmpty { null } else null

private fun JsonNode.int(): Int? = if (isInt) intValue() else null

/**
 * The node as plain maps, lists and scalars. Schemas are read with Jackson 2 but
 * HTTP bodies are written with Jackson 3, which can't serialise a Jackson 2 tree.
 */
private fun plainValue(node: JsonNode): Any? = when {
    node is ObjectNode -> node.fields().asSequence().associate { (key, value) -> key to plainValue(value) }
    node is ArrayNode -> node.map { plainValue(it) }
    node.isBoolean -> node.booleanValue()
    node.isNumber -> node.numberValue()
    node.isNull -> null
    else -> node.asText()
}
