package dev.vlad.receipts

/** ML Kit reads lines, not document types. Never require a particular shop or alphabet. */
internal object ReceiptText {
    val date = Regex("""\b(?:\d{1,2}[./-]\d{1,2}[./-]\d{2,4}|\d{4}[./-]\d{1,2}[./-]\d{1,2})\b""")
    private val time = Regex("""\b\d{1,2}:\d{2}(?::\d{2})?\b""")
    val amount = Regex("""(?<![\d.,])\d{1,7}[.,]\s?\d{2}(?!\d)""")
    val total = Regex(
        """\b(total|summe|gesamt|betrag|suma|sous-total|totale|amount|итого|сумма|разом|сума|всього|к оплате)\b""",
        RegexOption.IGNORE_CASE
    )
    private val payment = Regex(
        """(?:[$€£₴₽]|\b(?:eur|usd|gbp|uah|rub|pln|грн|руб|visa|mastercard|cash|card|barzahlung|mwst|vat|tax|чек)\b)""",
        RegexOption.IGNORE_CASE
    )

    private val receiptNumber = Regex(
        """(?:receipt|bon|beleg|чек|чека|ticket)\s*(?:nr|no|number)?[\s.:№#-]*(\d{3,})""",
        RegexOption.IGNORE_CASE
    )
    private val word = Regex("""\p{L}{3,}""")

    /** Kept only for the previous successful automatic shot, never written to disk. */
    data class Signature(
        val date: String?, val minute: String?, val number: String?,
        val prices: List<String>, val words: Set<String>
    ) {
        fun sameAs(other: Signature): Boolean {
            if (this == other) return true
            fun differs(a: String?, b: String?) = a != null && b != null && a != b
            if (differs(number, other.number) || differs(date, other.date) ||
                differs(minute, other.minute)) return false
            // Tolerate a missed OCR line, but do not merge two different sets of prices.
            val sameNumber = number != null && number == other.number
            if (prices.isEmpty() || other.prices.isEmpty()) return sameNumber
            val shorter = if (prices.size <= other.prices.size) prices else other.prices
            val longer = if (prices.size <= other.prices.size) other.prices else prices
            if (longer.size - shorter.size > 1) return false
            if (shorter != longer) {
                if (shorter.size == longer.size) return false
                val mismatch = shorter.indices.firstOrNull { shorter[it] != longer[it] } ?: shorter.size
                if ((mismatch until shorter.size).any { shorter[it] != longer[it + 1] }) return false
            }
            if (sameNumber) return true
            val common = words.intersect(other.words)
            val matchingText = common.size * 2 >= maxOf(1, words.size, other.words.size)
            if (matchingText) return true
            // Two different merchants can sell items at identical prices in the same minute.
            // Reserve the numeric fallback for sparse recognition or overlapping names.
            fun Set<String>.names() = filterNot { total.matches(it) || payment.matches(it) }
            if (words.names().size >= 2 && other.words.names().size >= 2 && common.names().isEmpty())
                return false
            return (minute != null && minute == other.minute) || (shorter.size >= 3 && shorter == longer)
        }
    }

    fun signature(lines: List<String>): Signature? {
        if (!matches(lines)) return null
        val text = lines.joinToString("\n").lowercase()
        return Signature(
            date.find(text)?.value?.filter(Char::isDigit),
            time.find(text)?.value?.split(':')?.take(2)?.joinToString(":"),
            receiptNumber.find(text)?.groupValues?.get(1),
            amount.findAll(date.replace(text, " ")).map { it.value.filter(Char::isDigit) }.sorted().toList(),
            word.findAll(text).map { it.value }.toSet()
        )
    }

    fun matches(lines: List<String>): Boolean {
        val useful = lines.filter { line -> line.count { it.isLetterOrDigit() } >= 2 }
        if (useful.size < 3) return false
        val text = useful.joinToString("\n")
        val prices = amount.findAll(date.replace(text, " ")).count()
        val hasDate = date.containsMatchIn(text)
        val hasTotal = total.containsMatchIn(text)
        val hasPayment = payment.containsMatchIn(text)
        val names = useful.count { line -> line.count { it.isLetter() } >= 3 }
        return when {
            prices >= 2 -> hasDate || hasTotal || hasPayment || names >= 2 || prices >= 4
            prices == 1 -> hasTotal || hasPayment || (hasDate && (time.containsMatchIn(text) || names >= 1))
            else -> hasTotal && (hasPayment || hasDate) && useful.any { it.any(Char::isDigit) && !date.containsMatchIn(it) }
        }
    }
}
