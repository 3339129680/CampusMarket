package edu.campus.market

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProfileGoodsTest {
    private val active = Good(1, "seller", "物理", "教材", 3000, "自用", "在售")

    @Test fun completedGoodsStayOnProfileOnly() {
        assertTrue(active.visibleOnProfile())
        assertFalse(active.archived())
        assertFalse(active.copy(offMarket = 1).visibleOnProfile())
        for (item in listOf(active.copy(sold = 1, offMarket = 1), active.copy(status = "已售"))) {
            assertTrue(item.archived())
            assertTrue(item.visibleOnProfile())
            assertFalse(item.available())
            assertFalse(item.copy(hidden = 1).visibleOnProfile())
            assertFalse(item.copy(blocked = 1).visibleOnProfile())
            assertFalse(item.copy(ownerDisabled = 1).visibleOnProfile())
        }
    }
}
