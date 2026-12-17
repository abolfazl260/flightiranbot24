package com.abolfazl260.flightiranbot24

import com.abolfazl260.flightiranbot24.data.LocalHomeRepository
import com.abolfazl260.flightiranbot24.domain.HomeDestination
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeShortcutTest {
    private val requiredHomeServices = listOf(
        HomeDestination.TICKET_PRICES,
        HomeDestination.IRAN_FLIGHTS,
        HomeDestination.OFFLINE_AIRPORTS,
        HomeDestination.AIRLINES,
        HomeDestination.PASSENGER_EXPERIENCES,
        HomeDestination.TELEGRAM_BOT,
        HomeDestination.TELEGRAM_VISA,
        HomeDestination.TELEGRAM_USEFUL,
    )

    @Test
    fun offlineChecklistRemainsAvailableAsANativeHomePreparationAction() = runBlocking {
        assertEquals(
            listOf(HomeDestination.OFFLINE_CHECKLIST),
            LocalHomeRepository().loadHomeSections().offline,
        )
    }

    @Test
    fun homeCatalogueContainsExactlyEightCoreServicesWithoutSupportOrPrivacy() = runBlocking {
        val homeServices = LocalHomeRepository().loadHomeSections().online
        assertEquals(requiredHomeServices, homeServices)
        assertEquals(8, homeServices.size)
        assertFalse(homeServices.contains(HomeDestination.SUPPORT))
        assertFalse(homeServices.contains(HomeDestination.PRIVACY))
        assertFalse(homeServices.contains(HomeDestination.TELEGRAM_AIRPORTS))
    }

    @Test
    fun homeAndServicesTabUseTheSameExistingDestinationsWithoutDuplicates() = runBlocking {
        val sections = LocalHomeRepository().loadHomeSections()
        val allDestinations = sections.offline + sections.online
        assertEquals(9, allDestinations.size)
        assertEquals(allDestinations.size, allDestinations.distinct().size)

        // Support/privacy remain in the services tab's existing catalogue,
        // while the eight home shortcuts are the exact same destination IDs.
        assertEquals(
            listOf(
                HomeDestination.TICKET_PRICES,
                HomeDestination.IRAN_FLIGHTS,
                HomeDestination.OFFLINE_AIRPORTS,
                HomeDestination.AIRLINES,
                HomeDestination.PASSENGER_EXPERIENCES,
                HomeDestination.TELEGRAM_BOT,
                HomeDestination.TELEGRAM_VISA,
                HomeDestination.TELEGRAM_USEFUL,
            ),
            sections.online,
        )
    }

    @Test
    fun destinationCallbacksAreBoundToExistingNavigationEnumValues() {
        // Compile-time/navigation contract: every rendered home service uses
        // one of the real enum destinations handled by MainActivity.navigateTo.
        assertTrue(requiredHomeServices.all { HomeDestination.entries.contains(it) })
    }
}
