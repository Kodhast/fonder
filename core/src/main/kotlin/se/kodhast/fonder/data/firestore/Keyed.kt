package se.kodhast.fonder.data.firestore

import se.kodhast.db.schema.Doc
import se.kodhast.db.schema.DocCodec
import se.kodhast.db.schema.Identified
import se.kodhast.db.schema.SafeIds

/**
 * En domänmodell med sitt dokument-id (ADR-002 punkt 4). db-bibliotekets samlingar kräver `id: String`, men Fonders
 * modeller har Room-id:n som `Long` (`Transaction`, `SwitchWatch`, `SuggestionRecord`) eller ett annat nyckelfält
 * (`Fund.fundId`), och ändras inte för lagringens skull. Omslaget bär id:t som text; modellen är oförändrad.
 */
data class Keyed<T>(override val id: String, val value: T) : Identified

/**
 * Codec för en av Fonders samlingar: modellen [T] i ett [Keyed], och regeln för dess dokument-id ([idOf]). Id:t lagras
 * aldrig som fält – det är dokumentets namn – och [decodeValue] får det tillbaka.
 */
abstract class KeyedCodec<T> : DocCodec<Keyed<T>> {
    /** Dokument-id:t för [value]; samma värde ger alltid samma id. */
    abstract fun idOf(value: T): String

    protected abstract fun encodeValue(value: T): Doc

    protected abstract fun decodeValue(id: String, doc: Doc): T

    fun keyed(value: T): Keyed<T> = Keyed(idOf(value), value)

    final override fun encode(value: Keyed<T>): Doc = encodeValue(value.value)

    final override fun decode(id: String, map: Doc): Keyed<T> = Keyed(id, decodeValue(id, map))
}

/**
 * Numeriska dokument-id (Room-id:n och `SafeIds.newLongId`): 1..2^53-1 som text utan inledande nolla – samma regel som
 * `isLongId` i `firestore.rules`, så att `tools/db` i JavaScript läser dem exakt.
 */
object LongIds {
    /** Samma mönster som rules `isLongId`. */
    const val PATTERN = "^[1-9][0-9]{0,15}$"

    private val regex = Regex(PATTERN)

    /** Id:t som text. Ett id utanför 1..2^53-1 (t.ex. 0, "ny rad" i Room) är ett programfel: tilldela ett med `SafeIds` först. */
    fun text(id: Long): String {
        require(SafeIds.isSafe(id)) { "Dokument-id måste ligga i 1..${SafeIds.MAX_SAFE}" }
        return id.toString()
    }

    fun isValid(id: String): Boolean = regex.matches(id) && id.toLong() <= SafeIds.MAX_SAFE

    /**
     * Modellens id ur dokument-id:t. Ett id som rules inte släpper in (skrivet förbi dem, t.ex. med `tools/db`) läses som
     * 0 – codecs kastar aldrig – och kan inte skrivas tillbaka ([text]).
     */
    fun parse(id: String): Long = if (isValid(id)) id.toLong() else 0L
}
