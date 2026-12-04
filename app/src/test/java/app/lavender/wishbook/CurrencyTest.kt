package app.lavender.wishbook

import app.lavender.wishbook.data.*
import app.lavender.wishbook.ui.formatMoney
import app.lavender.wishbook.ui.moneyInput
import app.lavender.wishbook.ui.parseMoney
import org.junit.Assert.assertEquals
import org.junit.Test

class CurrencyTest {
    private val s = Settings(jpyPerCny = 24.1, jpyPerUsd = 160.8)

    @Test fun convert() {
        assertEquals(16080L, s.convert(10000, Currency.USD, Currency.JPY))   // $100 → ¥16,080
        assertEquals(2410L, s.convert(10000, Currency.CNY, Currency.JPY))    // 100 元 → ¥2,410
        assertEquals(66722L, s.convert(10000, Currency.USD, Currency.CNY))   // $100 → 667.22 元
        assertEquals(10000L, s.convert(16080, Currency.JPY, Currency.USD))
    }

    @Test fun parseAndFormat() {
        assertEquals(1999L, parseMoney("19.99", Currency.USD))
        assertEquals(1950L, parseMoney("19.5", Currency.USD))
        assertEquals(128000L, parseMoney("128000", Currency.JPY))
        assertEquals(null, parseMoney("", Currency.JPY))
        assertEquals("$19.99", formatMoney(1999, Currency.USD, Currency.USD))
        assertEquals("US$20", formatMoney(2000, Currency.USD, Currency.JPY))
        assertEquals("-¥1,200", formatMoney(-1200, Currency.JPY, Currency.JPY))
        assertEquals("CN¥3,000.50", formatMoney(300050, Currency.CNY, Currency.JPY))
        assertEquals("19.99", moneyInput(1999, Currency.USD))
        assertEquals("20", moneyInput(2000, Currency.USD))
    }

    @Test fun usdItemInJpyLedger() {
        var (d, id) = AppData(settings = s).upsertItem(Item(0, "Kindle", 15999, currency = Currency.USD))
        d = d.plan(id, 202612, 2)
        assertEquals(25726L, d.allocsOf(id).sumOf { it.amount })           // $159.99 ≈ ¥25,726
        d = d.purchase(id, 202612, 13999)                                     // 实付 $139.99
        assertEquals(22510L, d.stats(202612).spent)
        assertEquals(13999L, d.item(id)!!.paidPrice)
    }

    @Test fun switchLedgerCurrency() {
        var (d, id) = AppData(settings = s.copy(defaultBudget = 24100)).upsertItem(Item(0, "x", 4820))
        d = d.plan(id, 202612, 1).setBudget(202612, 48200).switchCurrency(Currency.CNY)
        assertEquals(Currency.CNY, d.settings.currency)
        assertEquals(100000L, d.settings.defaultBudget)                     // 1000 元
        assertEquals(200000L, d.stats(202612).budget)
        assertEquals(20000L, d.stats(202612).planned)                       // ¥4,820 = 200 元
        assertEquals(20000L, d.remainingToPlan(id))
    }
}
