package com.mog30.prismcamera.core.gl.lut

import java.io.BufferedReader
import java.io.InputStream
import java.io.InputStreamReader
import java.io.StringReader

/**
 * Parser for standard Adobe / Iridas `.cube` 3D LUT files (`LUT_3D_SIZE`, `DOMAIN_MIN`,
 * `DOMAIN_MAX`, `TITLE`).
 */
object CubeLutParser {

    fun parse(content: String): Lut3dTable = parse(BufferedReader(StringReader(content)))

    fun parse(inputStream: InputStream): Lut3dTable =
        BufferedReader(InputStreamReader(inputStream, Charsets.UTF_8)).use { reader ->
            parse(reader)
        }

    private fun parse(reader: BufferedReader): Lut3dTable {
        var title = ""
        var lutSize = -1
        var domainMin = floatArrayOf(0f, 0f, 0f)
        var domainMax = floatArrayOf(1f, 1f, 1f)
        var data: FloatArray? = null
        var writePtr = 0

        reader.forEachLine { rawLine ->
            val commentIndex = rawLine.indexOf('#')
            val line = (if (commentIndex >= 0) rawLine.substring(0, commentIndex) else rawLine).trim()
            if (line.isEmpty()) return@forEachLine

            val firstChar = line[0]
            if (firstChar.isLetter()) {
                val tokens = splitWhitespace(line)
                when (tokens[0].uppercase()) {
                    "TITLE" -> {
                        title = line.substringAfter(' ', "").trim().trim('"')
                    }

                    "LUT_1D_SIZE" -> {
                        throw IllegalArgumentException("1D .cube LUTs are not supported; expected LUT_3D_SIZE")
                    }

                    "LUT_3D_SIZE" -> {
                        require(tokens.size >= 2) { "Missing size after LUT_3D_SIZE" }
                        val parsed = tokens[1].toIntOrNull()
                            ?: throw IllegalArgumentException("Invalid LUT_3D_SIZE: ${tokens[1]}")
                        require(parsed in Lut3dTable.MIN_LUT_SIZE..Lut3dTable.MAX_LUT_SIZE) {
                            "Unsupported LUT_3D_SIZE: $parsed"
                        }
                        lutSize = parsed
                        data = FloatArray(parsed * parsed * parsed * Lut3dTable.CHANNELS)
                    }

                    "DOMAIN_MIN" -> {
                        require(tokens.size >= 4) { "Invalid DOMAIN_MIN line: $line" }
                        domainMin = floatArrayOf(
                            parseFiniteFloat(tokens[1], "DOMAIN_MIN.r"),
                            parseFiniteFloat(tokens[2], "DOMAIN_MIN.g"),
                            parseFiniteFloat(tokens[3], "DOMAIN_MIN.b"),
                        )
                    }

                    "DOMAIN_MAX" -> {
                        require(tokens.size >= 4) { "Invalid DOMAIN_MAX line: $line" }
                        domainMax = floatArrayOf(
                            parseFiniteFloat(tokens[1], "DOMAIN_MAX.r"),
                            parseFiniteFloat(tokens[2], "DOMAIN_MAX.g"),
                            parseFiniteFloat(tokens[3], "DOMAIN_MAX.b"),
                        )
                    }
                }
            } else {
                val target = data
                    ?: throw IllegalArgumentException("RGB data encountered before LUT_3D_SIZE header")
                val tokens = splitWhitespace(line)
                require(tokens.size >= 3) { "Expected 3 RGB values per row, got: $line" }
                require(writePtr + 3 <= target.size) {
                    "Too many RGB entries for LUT_3D_SIZE=$lutSize"
                }
                target[writePtr++] = parseFiniteFloat(tokens[0], "r").coerceIn(0f, 1f)
                target[writePtr++] = parseFiniteFloat(tokens[1], "g").coerceIn(0f, 1f)
                target[writePtr++] = parseFiniteFloat(tokens[2], "b").coerceIn(0f, 1f)
            }
        }

        val finalData = data ?: throw IllegalArgumentException("Missing LUT_3D_SIZE header in .cube file")
        require(writePtr == finalData.size) {
            "Incomplete .cube LUT: expected ${finalData.size / 3} triples, found ${writePtr / 3}"
        }

        return Lut3dTable(
            size = lutSize,
            rgbData = finalData,
            domainMin = domainMin,
            domainMax = domainMax,
            title = title,
        )
    }

    private fun parseFiniteFloat(token: String, field: String): Float {
        val value = token.toFloatOrNull()
            ?: throw IllegalArgumentException("Invalid float for $field: $token")
        require(value.isFinite()) { "Non-finite float for $field: $token" }
        return value
    }

    private fun splitWhitespace(line: String): List<String> {
        val result = ArrayList<String>(4)
        var start = -1
        for (i in line.indices) {
            val isSpace = line[i].isWhitespace()
            if (!isSpace && start == -1) {
                start = i
            } else if (isSpace && start != -1) {
                result.add(line.substring(start, i))
                start = -1
            }
        }
        if (start != -1) {
            result.add(line.substring(start))
        }
        return result
    }
}
