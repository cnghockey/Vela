package app.vela.ui

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test

/** A toll in US dollars names its currency, since it can stand beside one in Canadian dollars. */
class FormatUsdTest {
    private val before = AppLocale.language.value

    @After fun back() { AppLocale.language.value = before }

    @Test
    fun usDollarsAreWrittenAsACanadianReadsThem() {
        AppLocale.language.value = "en"
        assertEquals("US$7.25", formatUsd(725))
        assertEquals("US$1,234.50", formatUsd(123450))
        AppLocale.language.value = "fr"
        assertEquals("7,25 $ US", formatUsd(725).replace('\u00a0', ' '))
        assertEquals("24,00 $ US", formatUsd(2400).replace('\u00a0', ' '))
    }
}
