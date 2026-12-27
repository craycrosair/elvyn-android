package com.elvyn.core.agent

import com.elvyn.core.common.ElvynError
import com.elvyn.core.common.ElvynResult
import com.elvyn.core.common.ToolDefinition
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull

/**
 * Pure Kotlin safe recursive-descent arithmetic evaluator (no scripting engine, no shell).
 */
object SafeCalculator {
    fun evaluate(expression: String): ElvynResult<Double> {
        val clean = expression.replace(",", "").trim()
        if (clean.isEmpty() || clean.length > 200) {
            return ElvynResult.Err(ElvynError.Validation("Expression must be 1..200 characters.", "expression"))
        }
        return try {
            val parser = Parser(clean)
            val result = parser.parseExpression()
            parser.skipWs()
            if (!parser.eof()) {
                return ElvynResult.Err(ElvynError.Validation("Unexpected token at position ${parser.pos}.", "expression"))
            }
            if (result.isNaN() || result.isInfinite()) {
                return ElvynResult.Err(ElvynError.Validation("Arithmetic result is undefined (e.g. division by zero).", "expression"))
            }
            ElvynResult.Ok(result)
        } catch (e: IllegalArgumentException) {
            ElvynResult.Err(ElvynError.Validation(e.message ?: "Invalid arithmetic expression.", "expression"))
        }
    }

    private class Parser(private val s: String) {
        var pos = 0
        fun eof() = pos >= s.length
        fun skipWs() { while (!eof() && s[pos].isWhitespace()) pos++ }

        fun parseExpression(): Double {
            var v = parseTerm()
            while (true) {
                skipWs()
                if (eof()) break
                v = when (s[pos]) {
                    '+' -> { pos++; v + parseTerm() }
                    '-' -> { pos++; v - parseTerm() }
                    else -> break
                }
            }
            return v
        }

        private fun parseTerm(): Double {
            var v = parsePower()
            while (true) {
                skipWs()
                if (eof()) break
                v = when (s[pos]) {
                    '*' -> { pos++; v * parsePower() }
                    '/' -> { pos++; v / parsePower() }
                    '%' -> { pos++; v % parsePower() }
                    else -> break
                }
            }
            return v
        }

        private fun parsePower(): Double {
            val base = parseFactor()
            skipWs()
            return if (!eof() && s[pos] == '^') {
                pos++
                Math.pow(base, parsePower())
            } else base
        }

        private fun parseFactor(): Double {
            skipWs()
            require(!eof()) { "Unexpected end of expression." }
            return when (s[pos]) {
                '+' -> { pos++; parseFactor() }
                '-' -> { pos++; -parseFactor() }
                '(' -> {
                    pos++
                    val inner = parseExpression()
                    skipWs()
                    require(!eof() && s[pos] == ')') { "Missing closing parenthesis." }
                    pos++
                    inner
                }
                else -> parseNumber()
            }
        }

        private fun parseNumber(): Double {
            val start = pos
            var hasDot = false
            while (!eof()) {
                val c = s[pos]
                if (c.isDigit()) pos++
                else if (c == '.' && !hasDot) { hasDot = true; pos++ }
                else break
            }
            require(pos > start) { "Expected number at position $pos." }
            return s.substring(start, pos).toDouble()
        }
    }
}

/**
 * Strict schema validator for LLM-proposed tool arguments.
 * Rejects unknown keys, missing required fields, wrong types, out-of-range values, and oversized strings.
 */
object ToolArgumentValidator {
    private val json = Json { ignoreUnknownKeys = false }

    fun validate(definition: ToolDefinition, argumentsJson: String): ElvynResult<JsonObject> {
        val obj = try {
            json.parseToJsonElement(argumentsJson.ifBlank { "{}" }).jsonObject
        } catch (e: Exception) {
            return ElvynResult.Err(ElvynError.Validation("Arguments must be a valid JSON object: ${e.message}"))
        }
        val specsByName = definition.parameters.associateBy { it.name }

        for (key in obj.keys) {
            if (key !in specsByName) {
                return ElvynResult.Err(ElvynError.Validation("Unknown argument '$key' for tool '${definition.name}'.", key))
            }
        }

        for (spec in definition.parameters) {
            val el = obj[spec.name]
            if (el == null) {
                if (spec.required) {
                    return ElvynResult.Err(ElvynError.Validation("Missing required argument '${spec.name}'.", spec.name))
                }
                continue
            }
            val prim = el as? JsonPrimitive
                ?: return ElvynResult.Err(ElvynError.Validation("Argument '${spec.name}' must be a scalar ${spec.type}.", spec.name))

            when (spec.type) {
                "string" -> {
                    if (!prim.isString) return ElvynResult.Err(ElvynError.Validation("Argument '${spec.name}' must be a string.", spec.name))
                    val str = prim.content
                    if (str.length > spec.maxLength) {
                        return ElvynResult.Err(ElvynError.Validation("Argument '${spec.name}' exceeds max length ${spec.maxLength}.", spec.name))
                    }
                    if (spec.enumValues.isNotEmpty() && str !in spec.enumValues) {
                        return ElvynResult.Err(ElvynError.Validation("Argument '${spec.name}' must be one of ${spec.enumValues}.", spec.name))
                    }
                }
                "integer" -> {
                    val v = prim.longOrNull
                        ?: return ElvynResult.Err(ElvynError.Validation("Argument '${spec.name}' must be an integer.", spec.name))
                    if (spec.minNumber != null && v < spec.minNumber!!) {
                        return ElvynResult.Err(ElvynError.Validation("Argument '${spec.name}' below minimum ${spec.minNumber}.", spec.name))
                    }
                    if (spec.maxNumber != null && v > spec.maxNumber!!) {
                        return ElvynResult.Err(ElvynError.Validation("Argument '${spec.name}' above maximum ${spec.maxNumber}.", spec.name))
                    }
                }
                "number" -> {
                    val v = prim.doubleOrNull
                        ?: return ElvynResult.Err(ElvynError.Validation("Argument '${spec.name}' must be a number.", spec.name))
                    if (spec.minNumber != null && v < spec.minNumber!!) {
                        return ElvynResult.Err(ElvynError.Validation("Argument '${spec.name}' below minimum ${spec.minNumber}.", spec.name))
                    }
                    if (spec.maxNumber != null && v > spec.maxNumber!!) {
                        return ElvynResult.Err(ElvynError.Validation("Argument '${spec.name}' above maximum ${spec.maxNumber}.", spec.name))
                    }
                }
                "boolean" -> {
                    if (prim.booleanOrNull == null) {
                        return ElvynResult.Err(ElvynError.Validation("Argument '${spec.name}' must be a boolean.", spec.name))
                    }
                }
            }
        }
        return ElvynResult.Ok(obj)
    }
}
