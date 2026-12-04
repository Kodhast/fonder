package se.kodhast.fonder.domain.model

/**
 * Rader i en importfil som inte blev transaktioner (IMP-7, IMP-10): per transaktionstyp i filens
 * egen benämning ("Insättning", "Utdelning" …) och de köp eller sälj som inte gick att läsa (t.ex.
 * utan ISIN eller kurs). Visas för användaren i stället för att tystas ner.
 *
 * @param countsByType antal överhoppade rader per typ, i den ordning typen först förekom i filen.
 * @param otherCurrencyByType köp och sälj i annan valuta än kronor, per typ – appen räknar i kronor.
 */
data class ImportSkippedRows(
    val fileName: String,
    val countsByType: Map<String, Int>,
    val unreadable: Int,
    val otherCurrencyByType: Map<String, Int> = emptyMap()
) {
    val isEmpty: Boolean get() = countsByType.isEmpty() && unreadable == 0 && otherCurrencyByType.isEmpty()
}
