package com.abolfazl260.flightiranbot24.data.network

import com.abolfazl260.flightiranbot24.domain.network.NetworkResult
import com.abolfazl260.flightiranbot24.domain.network.PublicJsonRepository
import com.google.gson.JsonObject
import com.google.gson.JsonParseException
import com.google.gson.stream.MalformedJsonException
import java.io.IOException
import java.io.InterruptedIOException
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import kotlinx.coroutines.CancellationException

/**
 * The @Url Retrofit method is a security boundary: only documented first-party
 * API routes and their exact query contracts may pass through it.
 */
internal object PublicApiEndpointPolicy {
    private val target = Regex("""(?:airport:[A-Z]{3}|airline:[a-z0-9-]{2,80}|country:[A-Z]{2}|route:[A-Z]{3}-[A-Z]{3}|flight:[A-Z0-9-]{2,16})""")
    private val fidsPath = Regex("""api/v1/iran/fids/[A-Z]{3}/(?:arrivals|departures)""")

    fun accepts(relativePath: String): Boolean = runCatching {
        if (relativePath.isEmpty() || relativePath.length > 2048 ||
            relativePath.any { it.code < 0x20 || it.code == 0x7f || it == '\\' || it == '#' } ||
            relativePath.startsWith('/') || relativePath.contains("://") ||
            relativePath.startsWith("//")
        ) return false

        val queryAt = relativePath.indexOf('?')
        val path = if (queryAt < 0) relativePath else relativePath.substring(0, queryAt)
        val rawQuery = if (queryAt < 0) null else relativePath.substring(queryAt + 1)
        if (!Regex("""api/v1/(?:[A-Za-z0-9_-]+/)*[A-Za-z0-9_-]+""").matches(path) ||
            path.split('/').any { it == "." || it == ".." } ||
            path.contains('%') || path.endsWith('/')
        ) return false

        when (path) {
            "api/v1/public-health", "api/v1/airports", "api/v1/tickets/prices" ->
                rawQuery == null
            "api/v1/tickets/history" -> {
                val params = parseQuery(rawQuery) ?: return false
                params.keys == setOf("origin", "destination") &&
                    validText(params.getValue("origin"), 128) &&
                    validText(params.getValue("destination"), 128)
            }
            "api/v1/tickets/history/routes" -> {
                val params = parseQuery(rawQuery) ?: return false
                params.keys == setOf("offset") && validOffset(params.getValue("offset"))
            }
            "api/v1/experiences" -> {
                val params = parseQuery(rawQuery) ?: return false
                if (params.keys != setOf("target", "q", "sort", "offset")) return false
                val selectedTarget = params.getValue("target")
                val search = params.getValue("q")
                selectedTarget.isEmpty() || target.matches(selectedTarget)
                    .also { if (!it) return false }
                search.length <= 100 && search.none { it.code < 0x20 || it.code == 0x7f } &&
                    params.getValue("sort") in setOf("newest", "helpful", "rating") &&
                    validOffset(params.getValue("offset"))
            }
            "api/v1/visa/list" -> {
                val params = parseQuery(rawQuery) ?: return false
                params.keys == setOf("passport") && Regex("[A-Z]{2}").matches(params.getValue("passport"))
            }
            "api/v1/visa/rule" -> {
                val params = parseQuery(rawQuery) ?: return false
                params.keys == setOf("passport", "destination") &&
                    Regex("[A-Z]{2}").matches(params.getValue("passport")) &&
                    Regex("[A-Z]{2}").matches(params.getValue("destination"))
            }
            else -> fidsPath.matches(path) && rawQuery == null
        }
    }.getOrDefault(false)

    private fun parseQuery(raw: String?): Map<String, String>? {
        if (raw.isNullOrEmpty() || raw.length > 1800) return null
        val result = linkedMapOf<String, String>()
        for (part in raw.split('&')) {
            if (part.isEmpty()) return null
            val separator = part.indexOf('=')
            if (separator <= 0 || separator != part.lastIndexOf('=')) return null
            val rawKey = part.substring(0, separator)
            val rawValue = part.substring(separator + 1)
            if (!Regex("[a-z_]+").matches(rawKey) || rawValue.isEmpty()) return null
            if (result.containsKey(rawKey)) return null
            if (rawValue.any { !(it in 'A'..'Z' || it in 'a'..'z' || it in '0'..'9' ||
                    it in "-._~+" || it == '%' ) }) return null
            val decoded = decodeComponent(rawValue) ?: return null
            result[rawKey] = decoded
        }
        return result
    }

    /** Strict percent/UTF-8 decoding; malformed or overlong encodings fail closed. */
    private fun decodeComponent(value: String): String? = runCatching {
        val bytes = java.io.ByteArrayOutputStream(value.length)
        var index = 0
        while (index < value.length) {
            val char = value[index]
            when {
                char == '%' -> {
                    require(index + 2 < value.length)
                    val high = value[index + 1].digitToIntOrNull(16) ?: error("bad escape")
                    val low = value[index + 2].digitToIntOrNull(16) ?: error("bad escape")
                    bytes.write((high shl 4) or low)
                    index += 3
                }
                char == '+' -> {
                    bytes.write(0x20)
                    index++
                }
                char.code < 0x80 -> {
                    bytes.write(char.code)
                    index++
                }
                else -> {
                    val codePoint = value.codePointAt(index)
                    bytes.write(String(Character.toChars(codePoint)).toByteArray(StandardCharsets.UTF_8))
                    index += Character.charCount(codePoint)
                }
            }
        }
        StandardCharsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes.toByteArray())).toString()
    }.getOrNull()

    private fun validText(value: String, maxLength: Int): Boolean =
        value.isNotBlank() && value.length <= maxLength &&
            value.none { it.code < 0x20 || it.code == 0x7f }

    private fun validOffset(value: String): Boolean =
        Regex("""(?:0|[1-9][0-9]{0,4})""").matches(value) &&
            value.toIntOrNull()?.let { it in 0..10_000 } == true
}

internal class RetrofitPublicJsonRepository(
    private val service: PublicJsonService,
) : PublicJsonRepository<JsonObject> {
    override suspend fun fetch(relativePath: String): NetworkResult<JsonObject> {
        if (!PublicApiEndpointPolicy.accepts(relativePath)) {
            return NetworkResult.InvalidEndpoint
        }
        return try {
            val response = service.getJson(relativePath)
            if (!response.isSuccessful) {
                NetworkResult.HttpFailure(response.code())
            } else {
                val payload = response.body()
                if (payload == null) NetworkResult.InvalidResponse
                else NetworkResult.Success(payload)
            }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: SocketTimeoutException) {
            NetworkResult.Timeout
        } catch (_: InterruptedIOException) {
            NetworkResult.Timeout
        } catch (_: JsonParseException) {
            NetworkResult.InvalidResponse
        } catch (_: MalformedJsonException) {
            NetworkResult.InvalidResponse
        } catch (_: IOException) {
            NetworkResult.ConnectionFailure
        }
    }
}
