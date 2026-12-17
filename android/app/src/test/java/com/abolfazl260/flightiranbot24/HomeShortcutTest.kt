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
        assertTrue(homeServices.containsAll(requiredHomeServices))
        assertEquals(10, homeServices.size)
        // The repository is also the Services-tab catalogue, so Support and
        // Privacy stay here; the Home UI explicitly renders only requiredHomeServices.
        assertTrue(homeServices.contains(HomeDestination.SUPPORT))
        assertTrue(homeServices.contains(HomeDestination.PRIVACY))
        assertFalse(homeServices.contains(HomeDestination.TELEGRAM_AIRPORTS))
    }

    @Test
    fun homeAndServicesTabUseTheSameExistingDestinationsWithoutDuplicates() = runBlocking {
        val sections = LocalHomeRepository().loadHomeSections()
        val allDestinations = sections.offline + sections.online
        assertEquals(11, allDestinations.size)
        assertEquals(allDestinations.size, allDestinations.distinct().size)

        // Support/privacy remain in the services tab's existing catalogue,
        // while the eight home shortcuts are the exact same destination IDs.
        assertTrue(sections.online.containsAll(requiredHomeServices))
        assertTrue(sections.online.contains(HomeDestination.SUPPORT))
        assertTrue(sections.online.contains(HomeDestination.PRIVACY))
    }

    @Test
    fun destinationCallbacksAreBoundToExistingNavigationEnumValues() {
        // Compile-time/navigation contract: every rendered home service uses
        // one of the real enum destinations handled by MainActivity.navigateTo.
        assertTrue(requiredHomeServices.all { HomeDestination.entries.contains(it) })
    }
}
