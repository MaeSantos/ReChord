package com.music.bitchord.playback

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.intOrNull
import kotlin.math.abs

/** Maximum parametric bands supported per PEQ profile (zero-alloc fixed pool in EqualizerProcessor). */
const val MAX_PARAMETRIC_BANDS = 20

private const val PEQ_MIN_HZ = 20f
private const val PEQ_MAX_HZ = 20_000f
private const val PEQ_MAX_GAIN_DB = 24f
private const val PEQ_MIN_Q = 0.1f
private const val PEQ_MAX_Q = 20f
private const val PEQ_DEFAULT_Q = 0.707f

/** One parametric filter band imported from Equalizer APO / AutoEQ / squig.link / Poweramp. */
data class ParametricBand(
    val kind: FilterKind,
    val frequencyHz: Float,
    val gainDb: Float,
    val q: Float,
)

/** A named parametric equalizer profile with preamp and up to [MAX_PARAMETRIC_BANDS] filters. */
data class PeqProfile(
    val id: String,
    val name: String,
    val preampDb: Float,
    val bands: List<ParametricBand>,
)

sealed class PeqParseResult {
    data class Success(val profiles: List<PeqProfile>) : PeqParseResult()
    data class Failure(val reason: String) : PeqParseResult()
}

/**
 * Pure KMP parser for:
 * - Equalizer APO / AutoEQ / squig.link `.txt` files (`Preamp:` and `Filter N: ON <PK|PEQ|LS|LSC|LSH|HS|HSC|HSH> Fc <freq> <Hz|kHz> Gain <dB> Q <q>`)
 * - Poweramp Equalizer `.json` presets (single preset object or JSON array of presets)
 */
object PeqProfileParser {

    private val lenientJson = Json { ignoreUnknownKeys = true; isLenient = true }

    private val preampRegex = Regex(
        """^\s*Preamp\s*:\s*([+-]?\d+(?:[.,]\d+)?)\s*(?:dB)?\b""",
        RegexOption.IGNORE_CASE,
    )

    private val filterRegex = Regex(
        """^\s*Filter(?:\s+\d+)?\s*:\s*(ON|OFF)\s+([A-Za-z0-9_]+)\s+Fc\s+([+-]?\d+(?:[.,]\d+)?)\s*(kHz|Hz)?\s+Gain\s+([+-]?\d+(?:[.,]\d+)?)\s*(?:dB)?(?:\s+Q\s+([+-]?\d+(?:[.,]\d+)?))?""",
        RegexOption.IGNORE_CASE,
    )

    fun parse(
        rawText: String,
        fallbackName: String = "Imported PEQ",
        idGenerator: (String, Int) -> String = ::defaultProfileId,
    ): PeqParseResult {
        val cleaned = rawText.removePrefix("\uFEFF").trim()
        if (cleaned.isEmpty()) return PeqParseResult.Failure("Empty file")
        val safeName = fallbackName.trim().ifEmpty { "Imported PEQ" }
        return if (cleaned.startsWith("{") || cleaned.startsWith("[")) {
            parsePowerampJson(cleaned, safeName, idGenerator)
        } else {
            parseEqualizerApoTxt(cleaned, safeName, idGenerator)
        }
    }

    private fun parseEqualizerApoTxt(
        text: String,
        fallbackName: String,
        idGenerator: (String, Int) -> String,
    ): PeqParseResult {
        var preampDb = 0f
        val bands = mutableListOf<ParametricBand>()
        var detectedName: String? = null

        for (rawLine in text.lineSequence()) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue
            if (line.startsWith("#")) {
                if (detectedName == null) {
                    val comment = line.removePrefix("#").trim()
                    if (comment.startsWith("Name:", ignoreCase = true)) {
                        detectedName = comment.substringAfter(":").trim().takeIf { it.isNotEmpty() }
                    }
                }
                continue
            }

            preampRegex.find(line)?.let { match ->
                parseDecimal(match.groupValues[1])?.let { parsed ->
                    preampDb = sanitize(parsed, -PEQ_MAX_GAIN_DB, PEQ_MAX_GAIN_DB, 0f)
                }
                continue
            }

            filterRegex.find(line)?.let { match ->
                val state = match.groupValues[1]
                if (!state.equals("ON", ignoreCase = true)) continue
                val kind = mapApoFilterType(match.groupValues[2]) ?: continue
                val freqRaw = parseDecimal(match.groupValues[3]) ?: continue
                val unit = match.groupValues[4]
                val freqHz = if (unit.equals("kHz", ignoreCase = true)) freqRaw * 1_000f else freqRaw
                val gainRaw = parseDecimal(match.groupValues[5]) ?: continue
                val qRaw = match.groupValues[6].takeIf { it.isNotBlank() }?.let(::parseDecimal) ?: PEQ_DEFAULT_Q

                if (bands.size < MAX_PARAMETRIC_BANDS) {
                    bands.add(
                        ParametricBand(
                            kind = kind,
                            frequencyHz = sanitize(freqHz, PEQ_MIN_HZ, PEQ_MAX_HZ, 1_000f),
                            gainDb = sanitize(gainRaw, -PEQ_MAX_GAIN_DB, PEQ_MAX_GAIN_DB, 0f),
                            q = sanitize(qRaw, PEQ_MIN_Q, PEQ_MAX_Q, PEQ_DEFAULT_Q),
                        ),
                    )
                }
            }
        }

        if (bands.isEmpty() && abs(preampDb) < 0.01f) {
            return PeqParseResult.Failure("No valid PEQ bands found")
        }

        val name = detectedName ?: fallbackName
        return PeqParseResult.Success(
            listOf(
                PeqProfile(
                    id = idGenerator(name, 0),
                    name = name,
                    preampDb = preampDb,
                    bands = bands,
                ),
            ),
        )
    }

    private fun parsePowerampJson(
        text: String,
        fallbackName: String,
        idGenerator: (String, Int) -> String,
    ): PeqParseResult {
        val root = runCatching { lenientJson.parseToJsonElement(text) }.getOrElse {
            return PeqParseResult.Failure("Invalid JSON")
        }
        val objects: List<JsonObject> = when (root) {
            is JsonObject -> listOf(root)
            is JsonArray -> root.mapNotNull { it as? JsonObject }
            else -> emptyList()
        }
        if (objects.isEmpty()) return PeqParseResult.Failure("No presets found in JSON")

        val profiles = mutableListOf<PeqProfile>()
        objects.forEachIndexed { index, obj ->
            val rawName = obj["name"].asStringOrNull()?.trim()?.takeIf { it.isNotEmpty() }
                ?: if (objects.size == 1) fallbackName else "$fallbackName ${index + 1}"
            val preamp = sanitize(
                obj["preamp"].asFloatOrNull() ?: obj["preampDb"].asFloatOrNull() ?: 0f,
                -PEQ_MAX_GAIN_DB,
                PEQ_MAX_GAIN_DB,
                0f,
            )
            val bandsElement = obj["bands"] as? JsonArray ?: return@forEachIndexed
            val bands = mutableListOf<ParametricBand>()
            for (bandEl in bandsElement) {
                val bandObj = bandEl as? JsonObject ?: continue
                // Skip explicitly disabled bands if present
                if (bandObj["enabled"].asBooleanOrNull() == false) continue
                val kind = mapPowerampType(bandObj["type"]) ?: continue
                val freq = bandObj["frequency"].asFloatOrNull()
                    ?: bandObj["freq"].asFloatOrNull()
                    ?: bandObj["frequencyHz"].asFloatOrNull()
                    ?: continue
                val gain = bandObj["gain"].asFloatOrNull()
                    ?: bandObj["gainDb"].asFloatOrNull()
                    ?: 0f
                val q = bandObj["q"].asFloatOrNull() ?: PEQ_DEFAULT_Q
                if (bands.size < MAX_PARAMETRIC_BANDS) {
                    bands.add(
                        ParametricBand(
                            kind = kind,
                            frequencyHz = sanitize(freq, PEQ_MIN_HZ, PEQ_MAX_HZ, 1_000f),
                            gainDb = sanitize(gain, -PEQ_MAX_GAIN_DB, PEQ_MAX_GAIN_DB, 0f),
                            q = sanitize(q, PEQ_MIN_Q, PEQ_MAX_Q, PEQ_DEFAULT_Q),
                        ),
                    )
                }
            }
            if (bands.isNotEmpty() || abs(preamp) >= 0.01f) {
                profiles.add(
                    PeqProfile(
                        id = idGenerator(rawName, index),
                        name = rawName,
                        preampDb = preamp,
                        bands = bands,
                    ),
                )
            }
        }

        if (profiles.isEmpty()) {
            return PeqParseResult.Failure("No valid PEQ bands found in JSON")
        }
        return PeqParseResult.Success(profiles)
    }

    private fun mapApoFilterType(token: String): FilterKind? = when (token.uppercase()) {
        "PK", "PEQ", "PEAKING" -> FilterKind.BELL
        "LS", "LSC", "LSH", "LSQ", "LOW_SHELF", "LOWSHELF" -> FilterKind.LOW_SHELF
        "HS", "HSC", "HSH", "HSQ", "HIGH_SHELF", "HIGHSHELF" -> FilterKind.HIGH_SHELF
        else -> null
    }

    /**
     * Poweramp EQ numeric band types:
     * 0 = Low Pass (unsupported), 1 = High Pass (unsupported), 2 = Band Pass (unsupported),
     * 3 = Peaking, 4 = Low Shelf, 5 = High Shelf.
     * Also accepts string names ("peaking", "low_shelf", "high_shelf", "PK", "LSC", "HSC", etc.).
     */
    private fun mapPowerampType(element: JsonElement?): FilterKind? {
        val primitive = element as? JsonPrimitive ?: return null
        primitive.intOrNull?.let { code ->
            return when (code) {
                3 -> FilterKind.BELL
                4 -> FilterKind.LOW_SHELF
                5 -> FilterKind.HIGH_SHELF
                else -> null
            }
        }
        val text = primitive.contentOrNull?.trim() ?: return null
        return mapApoFilterType(text) ?: when (text.lowercase()) {
            "bell", "peak", "peaking" -> FilterKind.BELL
            "lowshelf", "low_shelf", "low shelf", "ls" -> FilterKind.LOW_SHELF
            "highshelf", "high_shelf", "high shelf", "hs" -> FilterKind.HIGH_SHELF
            else -> null
        }
    }

    private fun parseDecimal(token: String): Float? =
        token.trim().replace(',', '.').toFloatOrNull()?.takeIf { it.isFinite() }

    private fun sanitize(value: Float, min: Float, max: Float, fallback: Float): Float =
        if (!value.isFinite()) fallback else value.coerceIn(min, max)

    private fun JsonElement?.asStringOrNull(): String? = (this as? JsonPrimitive)?.contentOrNull

    private fun JsonElement?.asFloatOrNull(): Float? =
        (this as? JsonPrimitive)?.let { it.floatOrNull ?: it.contentOrNull?.let(::parseDecimal) }

    private fun JsonElement?.asBooleanOrNull(): Boolean? = (this as? JsonPrimitive)?.booleanOrNull

    private fun defaultProfileId(name: String, index: Int): String {
        val slug = name.lowercase().replace(Regex("[^a-z0-9]+"), "_").trim('_').take(24).ifEmpty { "peq" }
        val hash = (name.hashCode().toUInt() xor (index.toUInt() * 2654435761u)).toString(36)
        return "peq_${slug}_$hash"
    }
}
