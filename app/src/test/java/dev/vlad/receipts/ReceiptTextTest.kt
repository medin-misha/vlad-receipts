package dev.vlad.receipts

import org.junit.Assert.*
import org.junit.Test

class ReceiptTextTest {
    private fun ticket(time: String = "12:45", amount: String = "2,40", id: String = "3051") =
        requireNotNull(ReceiptText.signature(listOf("Shop", "Bon Nr. $id", "14.12.2026 $time", "Bread $amount", "TOTAL $amount")))

    @Test fun comparesRecognizedContentWhenPaperMovesOrIsReplaced() {
        assertTrue(ticket().sameAs(ticket(amount = "2.40")))
        assertFalse(ticket().sameAs(ticket(time = "12:46")))
        assertFalse(ticket().sameAs(ticket(id = "3052")))
        assertFalse(ticket().sameAs(ticket(amount = "14,80")))
        val original = requireNotNull(ReceiptText.signature(listOf("Shop", "Bread 1,20", "Milk 3,50", "Total 4,70")))
        val moved = requireNotNull(ReceiptText.signature(listOf("Shop", "Milk 3.50", "TOTAL 4.70")))
        val other = requireNotNull(ReceiptText.signature(listOf("Shop", "Bread 2,20", "Milk 3,50", "Total 5,70")))
        assertTrue(original.sameAs(moved))
        assertFalse(original.sameAs(other))
    }

    @Test fun recognizesAmountsAndDatesWithoutNeedingCyrillicWords() {
        assertTrue(ReceiptText.matches(listOf("14.12.2026", "13:15", "84,00")))
        assertTrue(ReceiptText.matches(listOf("Bread 2,40", "Total", "2,40 EUR")))
        assertTrue(ReceiptText.matches(listOf("Kasse", "SUMME", "12.45")))
        assertTrue(ReceiptText.matches(listOf("4,50", "2,50", "8,90", "15,90")))
    }

    @Test fun emptyPagesDatesAndOrdinaryDocumentsAreNotReceipts() {
        assertFalse(ReceiptText.matches(emptyList()))
        assertFalse(ReceiptText.matches(listOf("18.11.2026", "19.11.2026", "20.11.2026")))
        assertFalse(ReceiptText.matches(listOf("Shopping list", "Tea and milk", "Some apples")))
        assertFalse(ReceiptText.matches(listOf("1.00")))
    }
}
