package app.vela.ui

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test

/** A toll is in the currency its road bills, and names it when it is not the reader's own dollar. */
class FormatTollTest {
    private val before = AppLocale.language.value

    @After fun back() { AppLocale.language.value = before }

    private fun toll(cents: Int, currency: String, us: Boolean) = formatToll(cents, currency, us).replace('\u00a0', ' ').replace('\u202f', ' ')

    @Test
    fun aCanadianPhoneNamesTheUsDollar() {
        AppLocale.language.value = "en"
        assertEquals("US$7.25", toll(725, "USD", us = false))
        assertEquals("US$1,234.50", toll(123450, "USD", us = false))
        assertEquals("$4.40", toll(440, "CAD", us = false))
        AppLocale.language.value = "fr"
        assertEquals("7,25 $ US", toll(725, "USD", us = false))
        assertEquals("4,40 $", toll(440, "CAD", us = false))
    }

    @Test
    fun aUsPhoneNamesTheCanadianDollar() {
        AppLocale.language.value = "en"
        assertEquals("$7.25", toll(725, "USD", us = true))
        assertEquals("CA$4.40", toll(440, "CAD", us = true))
        AppLocale.language.value = "fr"
        assertEquals("4,40 $ CA", toll(440, "CAD", us = true))
        assertEquals("7,25 $", toll(725, "USD", us = true))
    }
}
