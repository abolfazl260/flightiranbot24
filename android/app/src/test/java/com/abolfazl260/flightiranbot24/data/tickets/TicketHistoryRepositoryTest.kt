package com.abolfazl260.flightiranbot24.data.tickets

import com.abolfazl260.flightiranbot24.domain.network.NetworkResult
import com.abolfazl260.flightiranbot24.domain.network.PublicJsonRepository
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.net.URLEncoder
import java.time.Instant
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class TicketHistoryRepositoryTest {
    private fun fixture() = javaClass.getResourceAsStream("/ticket-history-v1.json")!!
        .bufferedReader().use { JsonParser.parseReader(it).asJsonObject }

    private val now = Instant.parse("2026-01-02T13:00:00Z")

    private fun api(result: NetworkResult<JsonObject>) =
        object : PublicJsonRepository<JsonObject> {
            override suspend fun fetch(relativePath: String): NetworkResult<JsonObject> = result
        }

    @Test
    fun sharedFixturePreservesDaysMinimaCountsAndNonInterpolatedGaps() {
        val history = TicketHistoryRepository(null).parse(fixture(), now)!!
        assertEquals(100L, history.minimum)
        assertEquals(300L, history.maximum)
        assertEquals(10, history.samples)
        assertEquals(4, history.points.size)
        assertEquals(2, history.segments.size)
        assertEquals("2025-12-13", history.start.toString())
        assertFalse(history.stale)
        assertEquals(
            20L,
            history.points.last().day.toEpochDay() - history.points.first().day.toEpochDay(),
        )
    }

    @Test
    fun emptySingleFlatAndInvalidDataAreHandledWithoutFabrication() {
        val repository = TicketHistoryRepository(null)
        val empty = fixture().apply {
            add("points", JsonArray())
            add("observed_at", com.google.gson.JsonNull.INSTANCE)
        }
        assertTrue(repository.parse(empty, now)!!.points.isEmpty())
        assertNull(repository.parse(empty, now)!!.minimum)

        val single = fixture().apply {
            val point = getAsJsonArray("points").last()
            add("points", JsonArray().apply { add(point) })
        }
        assertEquals(1, repository.parse(single, now)!!.points.size)
        assertTrue(repository.parse(single, now)!!.segments.isEmpty())

        val flat = fixture().apply {
            getAsJsonArray("points").forEach {
                it.asJsonObject.addProperty("price_toman", 100)
            }
        }
        assertEquals(repository.parse(flat, now)!!.minimum, repository.parse(flat, now)!!.maximum)

        for (key in listOf("price_toman", "sample_count")) {
            val invalid = fixture().apply {
                getAsJsonArray("points")[0].asJsonObject.addProperty(key, 0)
            }
            assertNull(repository.parse(invalid, now))
        }
        assertTrue(repository.parse(fixture(), now.plusSeconds(10801))!!.stale)
    }

    @Test
    fun persianOriginAndDestinationAreUtf8EncodedAndMatchedToResponse() = runBlocking {
        val origin = "تهران"
        val destination = "ارومیه"
        val payload = fixture().apply {
            addProperty("origin", origin)
            addProperty("destination", destination)
        }
        val calls = mutableListOf<String>()
        val repository = TicketHistoryRepository(object : PublicJsonRepository<JsonObject> {
            override suspend fun fetch(relativePath: String): NetworkResult<JsonObject> {
                calls += relativePath
                return NetworkResult.Success(payload)
            }
        })

        val result = repository.load(origin, destination)
        assertEquals(origin, result.origin)
        assertEquals(destination, result.destination)
        assertEquals(
            "api/v1/tickets/history?origin=${URLEncoder.encode(origin, "UTF-8")}" +
                "&destination=${URLEncoder.encode(destination, "UTF-8")}",
            calls.single(),
        )
    }

    @Test
    fun historyHttpStatusesMapToSpecificUserSafeErrors() = runBlocking {
        val cases = listOf(
            403 to "دسترسی به تاریخچه مجاز نیست.",
            404 to "برای این مسیر تاریخچه‌ای ثبت نشده است.",
            422 to "اطلاعات مسیر معتبر نیست.",
            503 to "سرور تاریخچه موقتاً در دسترس نیست. دوباره تلاش کنید.",
        )
        cases.forEach { (status, expected) ->
            val failure = runCatching {
                TicketHistoryRepository(api(NetworkResult.HttpFailure(status))).load("تهران", "ارومیه")
            }.exceptionOrNull() as? TicketHistoryException
            assertNotNull("status=$status", failure)
            assertEquals(expected, failure?.message)
            assertEquals(status == 503, failure?.retryable)
        }
    }

    @Test
    fun timeoutConnectionAndInvalidEndpointRemainDistinguishable() = runBlocking {
        val failures = listOf(
            NetworkResult.Timeout to "زمان دریافت تاریخچه به پایان رسید.",
            NetworkResult.ConnectionFailure to "اتصال به سرور برقرار نشد.",
            NetworkResult.InvalidEndpoint to "درخواست تاریخچه از نظر فنی معتبر نیست.",
            NetworkResult.InvalidResponse to "پاسخ سرور قابل خواندن نیست.",
        )
        failures.forEach { (result, messagePrefix) ->
            val failure = runCatching {
                TicketHistoryRepository(api(result)).load("A", "B")
            }.exceptionOrNull() as? TicketHistoryException
            assertNotNull(failure)
            assertTrue(failure?.message.orEmpty().startsWith(messagePrefix))
        }
    }

    @Test
    fun routesUseBoundedOffsetAndRejectInvalidApiPayloads() = runBlocking {
        val payload = JsonObject().apply {
            add("routes", JsonArray().apply {
                add(JsonObject().apply {
                    addProperty("origin", "تهران")
                    addProperty("destination", "ارومیه")
                })
            })
            addProperty("next_offset", 100)
        }
        val calls = mutableListOf<String>()
        val repository = TicketHistoryRepository(object : PublicJsonRepository<JsonObject> {
            override suspend fun fetch(relativePath: String): NetworkResult<JsonObject> {
                calls += relativePath
                return NetworkResult.Success(payload)
            }
        })
        val page = repository.routes(0)
        assertEquals(listOf("api/v1/tickets/history/routes?offset=0"), calls)
        assertEquals(listOf("تهران" to "ارومیه"), page.routes)
        assertEquals(100, page.next)

        val invalid = TicketHistoryRepository(api(NetworkResult.Success(JsonObject())))
        assertTrue(runCatching { invalid.routes() }.exceptionOrNull() is TicketHistoryException)
        assertTrue(runCatching { repository.routes(10001) }.isFailure)
    }

    @Test
    fun missingApiAndMismatchedRouteFailClosed() = runBlocking {
        val missing = runCatching {
            TicketHistoryRepository(null).load("A", "B")
        }.exceptionOrNull() as? TicketHistoryException
        assertNotNull(missing)
        assertFalse(missing!!.retryable)

        val mismatch = runCatching {
            TicketHistoryRepository(api(NetworkResult.Success(fixture()))).load("X", "Y")
        }.exceptionOrNull() as? TicketHistoryException
        assertNotNull(mismatch)
        assertFalse(mismatch!!.retryable)
    }
}
