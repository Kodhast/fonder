package se.kodhast.fonder.domain.usecase

import kotlin.math.abs
import se.kodhast.fonder.domain.model.Transaction
import se.kodhast.fonder.domain.model.TransactionType

/**
 * Vilka importerade rader som redan finns bland de sparade transaktionerna (IMP-11): samma fond,
 * handelsdag, typ, antal andelar och kurs. Gemensam för orderimportens källor – avräkningsnotor
 * (PDF) och Avanzas transaktionsexport – så att samma fil importerad två gånger, eller ett köp
 * som redan skrivits in för hand, inte dubblar innehavet.
 *
 * Antal och kurs jämförs med tolerans för avrundning ([SHARES_TOLERANCE], [PRICE_TOLERANCE]): ett
 * köp inskrivet för hand med två decimaler ska känna igen exportens fyra.
 *
 * En rad som är lika med en rad ur en tidigare vald fil i samma import är också en dubblett, och varje
 * rad ur en tidigare fil förbrukas av högst en rad.
 *
 * Varje sparad transaktion förbrukas av högst en rad: två likadana köp samma dag i filen mot ett
 * sparat ger en dubblett, inte två – det andra köpet kan vara ett verkligt köp till.
 */
object ImportDuplicates {

    /** Halva den minsta enheten vid avrundning till två decimaler. */
    const val SHARES_TOLERANCE = 0.005

    /** Halva öret – en kurs avrundad till två decimaler. */
    const val PRICE_TOLERANCE = 0.005

    /** Lite marginal för flyttalsbrus kring gränsen. */
    private const val EPSILON = 1e-9

    /**
     * Index i [candidates] för de rader som redan finns i [existing]. En rad utan fond (null) kan
     * inte jämföras och är aldrig en dubblett. Raderna prövas i ordning; varje sparad transaktion
     * matchar högst en rad.
     */
    fun find(candidates: List<Transaction?>, existing: List<Transaction>): Set<Int> = find(candidates, existing, fileIndices = List(candidates.size) { 0 })

    /**
     * Som [find], och dessutom: en rad som är [same] som en rad ur en **tidigare vald fil** ([fileIndices],
     * samma ordning som [candidates]) är också en dubblett – samma avräkningsnota eller export vald två gånger
     * i samma import. Rader ur samma fil jämförs inte med varandra: två likadana köp i en export är två köp.
     *
     * Raderna prövas i filordning (filindex, sedan plats i listan), så svaret beror inte på i vilken ordning
     * skärmen visar dem. Varje sparad transaktion, och varje rad ur en tidigare fil, förbrukas av högst en rad.
     * Jämförelsen sker bara inom samma fond, dag och typ.
     */
    fun find(candidates: List<Transaction?>, existing: List<Transaction>, fileIndices: List<Int>): Set<Int> {
        require(fileIndices.size == candidates.size) { "en filindex per rad" }
        val unusedSaved = existing.groupBy(::key).mapValues { it.value.toMutableList() }
        val unusedEarlierFiles = mutableMapOf<Key, MutableList<Transaction>>()
        val duplicates = mutableSetOf<Int>()
        candidates.indices
            .filter { candidates[it] != null }
            .sortedWith(compareBy({ fileIndices[it] }, { it }))
            .groupBy { fileIndices[it] }
            .toSortedMap()
            .values
            .forEach { fileRows ->
                fileRows.forEach { index ->
                    val candidate = requireNotNull(candidates[index])
                    if (consume(unusedSaved[key(candidate)], candidate) || consume(unusedEarlierFiles[key(candidate)], candidate)) duplicates += index
                }
                // Filens rader blir jämförelse för senare filer först när hela filen prövats.
                fileRows.forEach { index ->
                    val candidate = requireNotNull(candidates[index])
                    unusedEarlierFiles.getOrPut(key(candidate)) { mutableListOf() } += candidate
                }
            }
        return duplicates
    }

    private data class Key(val fundId: String, val epochDay: Long, val type: TransactionType)

    private fun key(tx: Transaction) = Key(tx.fundId, tx.epochDay, tx.type)

    /** Tar bort och svarar sant för den första i [pool] som är [same] som [candidate]. */
    private fun consume(pool: MutableList<Transaction>?, candidate: Transaction): Boolean {
        if (pool == null) return false
        val match = pool.indexOfFirst { same(candidate, it) }
        if (match < 0) return false
        pool.removeAt(match)
        return true
    }

    /** Samma fond, dag och typ, och antal och kurs inom avrundningstoleransen. */
    fun same(a: Transaction, b: Transaction): Boolean = a.fundId == b.fundId &&
        a.epochDay == b.epochDay &&
        a.type == b.type &&
        abs(a.shares - b.shares) <= SHARES_TOLERANCE + EPSILON &&
        abs(a.pricePerShare - b.pricePerShare) <= PRICE_TOLERANCE + EPSILON
}
