package com.elvyn.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NavigationTest {
    /** AUD-016: Back used to close the app from every screen. */
    @Test
    fun backLeadsToTheChatAndOnlyThereOutOfTheApp() {
        for (route in ElvynRoute.entries - ElvynRoute.CHAT) {
            assertEquals(route.name, if (route == ElvynRoute.LICENSES) ElvynRoute.SETTINGS else ElvynRoute.CHAT, route.back)
        }
        assertNull(ElvynRoute.CHAT.back)
    }
}
