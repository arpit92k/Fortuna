package io.github.arpit92k.fortuna.core.recording

import io.github.arpit92k.fortuna.core.domain.CategoryId
import io.github.arpit92k.fortuna.core.domain.Dataset
import io.github.arpit92k.fortuna.core.domain.SourceId
import io.github.arpit92k.fortuna.core.insights.history
import io.github.arpit92k.fortuna.core.money.Currency
import io.github.arpit92k.fortuna.core.money.Money
import kotlinx.datetime.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

/** Step 33: tags on snapshots and the user's own tag list. */
class TagsTest {
    private val pounds = Currency.forCode("GBP")!!
    private val jan = LocalDate(2026, 1, 15)
    private val feb = LocalDate(2026, 2, 15)
    private val mar = LocalDate(2026, 3, 15)
    private val today = LocalDate(2026, 6, 1)

    private fun RecordingResult.dataset(): Dataset = assertIs<RecordingResult.Success>(this).dataset
    private fun RecordingResult.error(): RecordingError = assertIs<RecordingResult.Failure>(this).error
    private fun gbp(pence: Long) = Money(pence, pounds)

    private fun withAccount(): Dataset = Dataset.new()
        .chooseBaseCurrency(pounds).dataset()
        .addSource("Current", CategoryId(1), jan, gbp(100_000), today).dataset()

    @Test
    fun managesTheUsersTagListWithoutDuplicatesOrBlanks() {
        val data = withAccount()
            .addTag("  Bonus  ").dataset()
            .addTag("House sale").dataset()
        assertEquals(listOf("Bonus", "House sale"), data.tags)

        assertEquals(RecordingError.EmptyName, data.addTag("   ").error())
        assertEquals(RecordingError.NameInUse("bonus"), data.addTag("bonus").error())

        val removed = data.removeTag("BONUS").dataset()
        assertEquals(listOf("House sale"), removed.tags)
    }

    @Test
    fun taggingASnapshotSavesItsTagsAndAddsNewOnesToTheUsersList() {
        val data = withAccount()
            .addTag("Bonus").dataset()
            .addSnapshot(SourceId(6), mar, gbp(500_000), gbp(350_000), today, note = "Annual bonus", tags = listOf("bonus", "Tax refund", "  ", "tax refund")).dataset()

        // Existing spelling ("Bonus") is kept; new tag ("Tax refund") is added to Dataset.tags; duplicates/blanks dropped.
        assertEquals(listOf("Bonus", "Tax refund"), data.tags)
        val snapshot = data.source(SourceId(6))!!.snapshots.on(mar)!!
        assertEquals(listOf("Bonus", "Tax refund"), snapshot.tags)

        // Insights history carries the tags too.
        val entry = data.history(SourceId(6)).entries.last()
        assertEquals(listOf("Bonus", "Tax refund"), entry.tags)
        assertEquals("Annual bonus", entry.note)
    }

    @Test
    fun editingAndInsertingPreserveAndUpdateTags() {
        val data = withAccount()
            .addSnapshot(SourceId(6), mar, gbp(500_000), gbp(350_000), today, tags = listOf("Bonus")).dataset()
            .insertSnapshot(SourceId(6), feb, gbp(200_000), gbp(100_000), today, tags = listOf("Gift")).dataset()
            .editSnapshot(SourceId(6), mar, gbp(500_000), gbp(250_000), note = "Adjusted", tags = listOf("Bonus", "Promotion")).dataset()

        assertEquals(listOf("Bonus", "Gift", "Promotion"), data.tags)
        assertEquals(listOf("Gift"), data.source(SourceId(6))!!.snapshots.on(feb)!!.tags)
        assertEquals(listOf("Bonus", "Promotion"), data.source(SourceId(6))!!.snapshots.on(mar)!!.tags)
    }
}
