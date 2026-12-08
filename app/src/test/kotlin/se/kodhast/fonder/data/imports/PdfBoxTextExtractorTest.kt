package se.kodhast.fonder.data.imports

import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import se.kodhast.fonder.testing.CountingDispatcher

/**
 * PdfBox laddas först vid import (TP-16): utdraget ska klara en PDF utan att appen initierat
 * biblioteket vid start, och läsa den på beräkningsdispatchern, inte på anroparens tråd.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class PdfBoxTextExtractorTest {

    private val dispatcher = StandardTestDispatcher()
    private val computation = CountingDispatcher(dispatcher)
    private val extractor = PdfBoxTextExtractor(ApplicationProvider.getApplicationContext(), computation)

    @Test
    fun `laser texten utan att biblioteket initierats vid appstart, utanfor anroparens trad`() = runTest(dispatcher) {
        val text = extractor.extractText(onePagePdf("In 2020-03-13 Fond A"))

        assertTrue(text, text.contains("In 2020-03-13 Fond A"))
        assertTrue("PDF:en lästes på anroparens tråd", computation.dispatches > 0)
    }

    @Test
    fun `andra lasningen anvander samma initierade bibliotek`() = runTest(dispatcher) {
        extractor.extractText(onePagePdf("Ett"))
        val text = extractor.extractText(onePagePdf("Tva"))

        assertTrue(text, text.contains("Tva"))
    }

    @Test
    fun `formularfaltens varden lases med sitt namn och tomma falt utelamnas`() = runTest(dispatcher) {
        // Som Avanzas avräkningsnota: värdena står i formulärfält, inte i sidtexten (IMP-12).
        val content = extractor.extract(onePagePdf("Avrakningsnota", formFields = mapOf("isin_number" to "IE0000000307", "sum_3_value" to " ")))

        assertTrue(content.text, content.text.contains("Avrakningsnota"))
        assertEquals(mapOf("isin_number" to "IE0000000307"), content.formFields)
    }

    @Test
    fun `en pdf utan formular har inga falt`() = runTest(dispatcher) {
        assertEquals(emptyMap<String, String>(), extractor.extract(onePagePdf("Ett")).formFields)
    }

    /**
     * En minimal ensidig PDF med [line] i standardtypsnittet Helvetica och textfälten [formFields] (namn till värde),
     * byggd för hand så att testet inte behöver PdfBox för att skapa den.
     */
    private fun onePagePdf(line: String, formFields: Map<String, String> = emptyMap()): ByteArray {
        val stream = "BT /F1 12 Tf 72 720 Td ($line) Tj ET"
        val fieldRefs = formFields.keys.indices.joinToString(" ") { "${it + 6} 0 R" }
        val acroForm = if (formFields.isEmpty()) "" else " /AcroForm << /Fields [$fieldRefs] >>"
        val objects = listOf(
            "<< /Type /Catalog /Pages 2 0 R$acroForm >>",
            "<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
            "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Contents 4 0 R /Resources << /Font << /F1 5 0 R >> >> >>",
            "<< /Length ${stream.length} >>\nstream\n$stream\nendstream",
            "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>"
        ) + formFields.map { (name, value) -> "<< /FT /Tx /T ($name) /V ($value) >>" }
        val out = StringBuilder("%PDF-1.4\n")
        val offsets = objects.mapIndexed { index, body ->
            val offset = out.length
            out.append("${index + 1} 0 obj\n$body\nendobj\n")
            offset
        }
        val xref = out.length
        out.append("xref\n0 ${objects.size + 1}\n0000000000 65535 f \n")
        offsets.forEach { out.append("%010d 00000 n \n".format(it)) }
        out.append("trailer\n<< /Size ${objects.size + 1} /Root 1 0 R >>\nstartxref\n$xref\n%%EOF\n")
        return out.toString().toByteArray(Charsets.US_ASCII)
    }
}
