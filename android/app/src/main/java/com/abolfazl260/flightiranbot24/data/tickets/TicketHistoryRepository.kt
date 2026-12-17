package com.abolfazl260.flightiranbot24.data.tickets

import com.abolfazl260.flightiranbot24.domain.network.NetworkResult
import com.abolfazl260.flightiranbot24.domain.network.PublicJsonRepository
import com.google.gson.JsonObject
import java.net.URLEncoder
import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneOffset

internal data class HistoryPoint(val day: LocalDate, val price: Long, val samples: Int, val observed: Instant)
internal data class TicketHistory(val origin: String, val destination: String, val asOf: LocalDate,
    val points: List<HistoryPoint>, val observed: Instant?, val stale: Boolean) {
    val minimum get() = points.minOfOrNull { it.price }
    val maximum get() = points.maxOfOrNull { it.price }
    val samples get() = points.sumOf { it.samples }
    val start get() = asOf.minusDays(20)
    val segments get() = points.zipWithNext().filter { (a,b) -> a.day.plusDays(1) == b.day }
}
internal data class HistoryRoutes(val routes: List<Pair<String,String>>, val next: Int?)

internal class TicketHistoryException(
    message: String,
    val retryable: Boolean,
) : Exception(message)

internal class TicketHistoryRepository(private val api: PublicJsonRepository<JsonObject>?) {
    suspend fun load(origin: String, destination: String): TicketHistory {
        if (origin.isBlank() || destination.isBlank() || origin.length > 128 || destination.length > 128) {
            throw TicketHistoryException("مبدأ یا مقصد مسیر معتبر نیست.", false)
        }
        val path = "api/v1/tickets/history?origin=${encode(origin)}&destination=${encode(destination)}"
        val json = fetch(path, historyRequest = true)
        val value = parse(json) ?: run {
            LOGGER.warning("ticket_history_invalid_payload")
            throw TicketHistoryException("پاسخ تاریخچه معتبر نیست؛ بعداً دوباره تلاش کنید.", true)
        }
        if (value.origin != origin || value.destination != destination) {
            LOGGER.warning("ticket_history_route_mismatch")
            throw TicketHistoryException("پاسخ سرور با مسیر انتخاب‌شده مطابقت ندارد.", false)
        }
        return value
    }

    suspend fun routes(offset: Int = 0): HistoryRoutes {
        require(offset in 0..10000)
        val json = fetch("api/v1/tickets/history/routes?offset=$offset", historyRequest = false)
        return try {
            val routes = json.getAsJsonArray("routes")
            require(routes.size() <= 100)
            val rows = routes.map { it.asJsonObject.let { row ->
                row.get("origin").asString to row.get("destination").asString
            } }
            require(rows.all { it.first.length in 1..128 && it.second.length in 1..128 })
            val next = json.get("next_offset")?.takeUnless { it.isJsonNull }?.asInt
            require(next == null || next in (offset + 1)..10000)
            HistoryRoutes(rows, next)
        } catch (_: Exception) {
            LOGGER.warning("ticket_history_routes_invalid_payload")
            throw TicketHistoryException("فهرست مسیرهای دارای تاریخچه معتبر نیست.", true)
        }
    }

    private suspend fun fetch(path: String, historyRequest: Boolean): JsonObject {
        val result = api?.fetch(path)
        return when (result) {
            is NetworkResult.Success -> result.value
            is NetworkResult.HttpFailure -> {
                LOGGER.warning("ticket_history_http_failure status=${result.statusCode}")
                when (result.statusCode) {
                    403 -> throw TicketHistoryException("دسترسی به تاریخچه مجاز نیست.", false)
                    404 -> if (historyRequest) {
                        throw TicketHistoryException("برای این مسیر تاریخچه‌ای ثبت نشده است.", false)
                    } else {
                        throw TicketHistoryException("فهرست تاریخچه پیدا نشد.", false)
                    }
                    422 -> throw TicketHistoryException("اطلاعات مسیر معتبر نیست.", false)
                    503 -> throw TicketHistoryException("سرور تاریخچه موقتاً در دسترس نیست. دوباره تلاش کنید.", true)
                    in 500..599 -> throw TicketHistoryException("خطای موقت سرور هنگام دریافت تاریخچه. دوباره تلاش کنید.", true)
                    else -> throw TicketHistoryException("دریافت تاریخچه با خطای HTTP ${result.statusCode} مواجه شد.", false)
                }
            }
            NetworkResult.Timeout -> {
                LOGGER.warning("ticket_history_timeout")
                throw TicketHistoryException("زمان دریافت تاریخچه به پایان رسید. اتصال را بررسی و دوباره تلاش کنید.", true)
            }
            NetworkResult.ConnectionFailure -> {
                LOGGER.warning("ticket_history_connection_failure")
                throw TicketHistoryException("اتصال به سرور برقرار نشد. اینترنت را بررسی و دوباره تلاش کنید.", true)
            }
            NetworkResult.InvalidEndpoint -> {
                LOGGER.warning("ticket_history_endpoint_rejected")
                throw TicketHistoryException("درخواست تاریخچه از نظر فنی معتبر نیست.", false)
            }
            NetworkResult.InvalidResponse -> {
                LOGGER.warning("ticket_history_invalid_http_response")
                throw TicketHistoryException("پاسخ سرور قابل خواندن نیست. دوباره تلاش کنید.", true)
            }
            null -> {
                LOGGER.warning("ticket_history_api_unconfigured")
                throw TicketHistoryException("سرویس تاریخچه در این نسخه پیکربندی نشده است.", false)
            }
        }
    }

    private fun encode(value: String): String = URLEncoder.encode(value, "UTF-8")

    fun parse(raw: JsonObject, now: Instant = Instant.now()): TicketHistory? = runCatching {
        require(raw.get("currency").asString == "TOMAN")
        require(raw.get("metric").asString == "daily_minimum")
        require(raw.get("days").asInt == 21)
        val origin = raw.get("origin").asString
        val destination = raw.get("destination").asString
        require(origin.isNotBlank() && origin.length <= 128)
        require(destination.isNotBlank() && destination.length <= 128)
        val end = LocalDate.parse(raw.get("as_of").asString)
        require(!end.isAfter(now.atOffset(ZoneOffset.UTC).toLocalDate()))
        val values = raw.getAsJsonArray("points")
        require(values.size() <= 21)

        fun integer(row: JsonObject, key: String, max: Double, allowZero: Boolean = false): Long {
            val value = row.get(key)
            require(value != null && value.isJsonPrimitive && value.asJsonPrimitive.isNumber)
            val number = value.asDouble
            require(number.isFinite() && number <= max && number % 1.0 == 0.0)
            require(if (allowZero) number >= 0 else number > 0)
            return number.toLong()
        }

        val points = values.map { element ->
            val row = element.asJsonObject
            val day = LocalDate.parse(row.get("day").asString)
            val observed = OffsetDateTime.parse(row.get("last_observed_at").asString).toInstant()
            require(day >= end.minusDays(20) && day <= end)
            require(observed <= now.plusSeconds(300))
            require(observed.atOffset(ZoneOffset.UTC).toLocalDate() == day)
            HistoryPoint(
                day,
                integer(row, "price_toman", 1e12),
                integer(row, "sample_count", 100000.0).toInt(),
                observed,
            )
        }
        require(points.zipWithNext().all { (a,b) -> a.day < b.day })
        val observed = points.maxOfOrNull { it.observed }
        val published = raw.get("observed_at")?.takeUnless { it.isJsonNull }
            ?.asString?.let { OffsetDateTime.parse(it).toInstant() }
        require(published == observed)
        val staleValue = raw.get("stale")
        require(staleValue == null || staleValue.isJsonNull ||
            (staleValue.isJsonPrimitive && staleValue.asJsonPrimitive.isBoolean))
        TicketHistory(
            origin, destination, end, points, observed,
            raw.get("stale")?.takeUnless { it.isJsonNull }?.asBoolean != false ||
                observed == null || observed < now.minusSeconds(10800),
        )
    }.getOrNull()

    private companion object {
        val LOGGER: java.util.logging.Logger = java.util.logging.Logger.getLogger("TicketHistory")
    }
}
