package com.elvyn.core.security

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

/** The app was called ELVYN until 2026-12-28. What it stored then must still open. */
class OldNameTest {
    @Test
    fun theKeyOfTheDatabaseIsStillFound() {
        assertEquals("elvyn_db_master_kek_v1", KeystoreKeyManager.KEY_ALIAS)
        assertEquals("elvyn_keystore_envelope", KeystoreKeyManager.PREFS_NAME)
        assertEquals("db_key_wrapped_v1", KeystoreKeyManager.ENTRY_WRAPPED_KEY)
        assertEquals("db_key_iv_v1", KeystoreKeyManager.ENTRY_IV)
    }

    @Test
    fun aBackupFromBeforeTheNewNameStillOpens() {
        val file = Base64.getDecoder().decode(OLD_BACKUP.filterNot { it.isWhitespace() })
        val text = String(ExportCrypto.decrypt(file, "correct horse battery".toCharArray()).getOrNull()!!)
        assertTrue(text, "The favourite tea is lapsang" in text)
    }

    private companion object {
        /** An encrypted export with one made-up memory, written by the last version called ELVYN. */
        const val OLD_BACKUP = """
            RUxWWAEAAMNQxxQZ7B0PYmsL5yLw2yI96NnypsS9taN1VxddYpZx+K9IM4wGmtfJ1pSw7s4UmmsyObKQn7FN89PGvqE8gpaqHdv6lNw+rj/iTZfev3lrDV76Q1JpNsvwC9aCtuuLIY+4
            mU0ny4buXanzZSXoQ14Xj5/pOaC57DfFMnRwdhD1xQ14iIyXiEKXqHXM99k/R/PypcKKaEJpvbGEF0e8ZcAmoumzjpJ+sr+F+SCK7PmROKs4CvncyhR5VjPv6up5bhxaokqAAMTmUAXn
            u9srbt+cH8BHLwqOFCEdhUucea6cIM0o2BL4kc4KkA+xwZJp/gkVhaaLwXMRoaAdi3kxUWwfKxOWtsASSE71j/TK8bragUprxee9DTXrpFrt4LBAZeJHzAQyzAMklK/6R6MxkRH2QO/E
            YrNPPZ9RCjF95LAWnch3+QrrFqLr85o5gtntz8OHOXJGKtPOMBgkf4R7Fb2FXh3R2UzaxMG4dl6Qd3hS6TDXE+2S56luGG9iPwpnj08Ct6PYTOUPsoffHNe9S9Ezp4xKQ8MASqtS2MWZ
            /QtAcBumf1XsbeHIPoMvanVDi+IZ7mI4GgC4UhH5eBgxIWkKVCa9iIXxnkQDaoS/5CX9vuCO1bibtOKJZz+fdp9Y9mpbF9kdaYZV+mImUiwCB6fDJLIBrAioWhp3WLKuv4RZFNXbPrgd
            vcWEH6sWuFoPaRRvN8+it4XCHD7guR6kAv/S5Vcc8rlSpKW/g8nwvgrfVEoxd6lssK5oa3jTnMATsBUVHnOTO83qffxf+M5xYcSnL2wQE8TnSmBwcbNMu+kP8fZoFPyGvVOOqat3qnC9
            aAAq0kiuX4gHNbhtj3F6/A4nAPe3Ihz4xjX4BP58qg8+Nljb7zldDrp9ss9nfB8c1dLlNIu0qGVPvyeyRu4xFmCd5ExuU1uaMuc58tuHVS1L+Nwbkm3M7G1bkoImPNrW7PmlZpFB+Ohd
            IogLAk+8ROArDKt37Zb0nQ==
        """
    }
}
