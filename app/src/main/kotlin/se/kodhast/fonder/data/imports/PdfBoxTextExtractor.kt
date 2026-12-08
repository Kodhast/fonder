package se.kodhast.fonder.data.imports

import android.content.Context
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.ByteArrayInputStream
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import se.kodhast.fonder.di.DefaultDispatcher

/**
 * Text- och formulärfältsextraktion via PdfBox-Android (se KRAVLISTA-risknotis: odokumenterat PDF-layout,
 * text kan brytas annorlunda än förväntat om Handelsbankens mall ändras). Biblioteket laddas
 * först när en avräkningsnota läses (TP-16), inte vid appstart: de flesta starter importerar
 * ingenting. Läsningen går på [computation], aldrig på huvudtråden.
 */
@Singleton
class PdfBoxTextExtractor @Inject constructor(
    @ApplicationContext private val context: Context,
    @param:DefaultDispatcher private val computation: CoroutineDispatcher
) : PdfTextExtractor {

    /** `PDFBoxResourceLoader.init` en gång per process, före första PDF-anropet – trådsäkert via `lazy`. */
    private val resources = lazy { PDFBoxResourceLoader.init(context) }

    override suspend fun extractText(bytes: ByteArray): String = extract(bytes).text

    override suspend fun extract(bytes: ByteArray): PdfContent = withContext(computation) {
        resources.value
        PDDocument.load(ByteArrayInputStream(bytes)).use { document ->
            PdfContent(text = PDFTextStripper().getText(document), formFields = formFields(document))
        }
    }

    /**
     * Formulärfältens värden; en PDF utan formulär ger en tom karta. Ett formulär som inte går att läsa ger
     * också en tom karta, så att sidtexten (Handelsbankens nota) ändå kommer fram.
     */
    private fun formFields(document: PDDocument): Map<String, String> = try {
        document.documentCatalog.acroForm?.fieldTree?.toList().orEmpty()
            .mapNotNull { field -> field.valueAsString?.takeIf { it.isNotBlank() }?.let { field.fullyQualifiedName to it } }
            .toMap()
    } catch (_: java.io.IOException) {
        emptyMap()
    } catch (_: RuntimeException) {
        emptyMap()
    }
}
