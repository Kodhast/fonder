package se.kodhast.fonder.data.imports

/**
 * Extraherar innehållet ur en PDF-fil. Abstraherat bort från PDFBox-implementationen så
 * [AvrakningsnotaPdfParser]s och [AvanzaAvrakningsnotaParser]s anropare kan enhetstestas med en
 * fejk, utan det tunga PDF-biblioteket (samma princip som
 * [se.kodhast.fonder.data.network.FondlistaHtmlSource]). `suspend`, så att implementationen själv
 * väljer tråd: att läsa en PDF tar för lång tid för huvudtråden.
 */
fun interface PdfTextExtractor {
    /** Sidornas text. */
    suspend fun extractText(bytes: ByteArray): String

    /**
     * Sidornas text och formulärfältens värden. Avanzas avräkningsnota har sina värden i
     * formulärfält, inte i sidtexten. En fejk som bara ger text har inga fält.
     */
    suspend fun extract(bytes: ByteArray): PdfContent = PdfContent(extractText(bytes), emptyMap())
}

/**
 * En PDF:s innehåll: [text] är sidornas text, [formFields] formulärfältens fullständiga namn och
 * värden (tomma och saknade värden utelämnade).
 */
data class PdfContent(val text: String, val formFields: Map<String, String>)
