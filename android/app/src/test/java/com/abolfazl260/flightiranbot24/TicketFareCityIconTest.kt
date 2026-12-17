package com.abolfazl260.flightiranbot24

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TicketFareCityIconTest {
    @Test
    fun existingCityAssetsAreReusedForCommonDestinations() {
        assertEquals("price_city_tabriz", fareCityIconName("تبریز"))
        assertEquals("price_city_urmia", fareCityIconName("ارومیه"))
        assertEquals("price_city_mashhad", fareCityIconName("مشهد"))
    }

    @Test
    fun arabicVariantsAndWhitespaceResolveToExistingAssets() {
        assertEquals("price_city_urmia", fareCityIconName("  ارومیه "))
        assertEquals("price_city_tabriz", fareCityIconName("تبریز"))
    }

    @Test
    fun unknownCityDoesNotResolveToAnInvalidDrawableName() {
        assertNull(fareCityIconName("شهر ناشناخته"))
    }
}
