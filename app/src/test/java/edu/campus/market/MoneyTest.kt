package edu.campus.market

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MoneyTest {
    @Test fun formatsCentsAsYuan() {
        assertEquals("0", money(0))
        assertEquals("0.01", money(1))
        assertEquals("30", money(3000))
        assertEquals("30.5", money(3050))
        assertEquals("1234.56", money(123456))
    }

    @Test fun parsesYuanIntoExactCents() {
        assertEquals(3000, parsePrice("30"))
        assertEquals(3050, parsePrice("30.5"))
        assertEquals(3050, parsePrice("30.50"))
        assertEquals(1, parsePrice("0.01"))
        assertEquals(0, parsePrice("0"))
    }

    @Test fun rejectsInvalidOrOutOfRangePrices() {
        assertNull(parsePrice(""))
        assertNull(parsePrice("  "))
        assertNull(parsePrice("abc"))
        assertNull(parsePrice("-1"))
        assertNull(parsePrice("0.001"))
        assertNull(parsePrice("1000000"))
        assertNull(parsePrice("99999999999999999999"))
    }

    @Test fun priceTextRoundTrips() {
        for (cents in listOf(0, 1, 99, 100, 3050, 3000, 99999999)) {
            assertEquals(cents, parsePrice(money(cents)))
        }
    }
}
