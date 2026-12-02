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
 * Textextraktion via PdfBox-Android (se KRAVLISTA-risknotis: odokumenterat PDF-layout,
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

    override suspend fun extractText(bytes: ByteArray): String = withContext(computation) {
        resources.value
        PDDocument.load(ByteArrayInputStream(bytes)).use { document ->
            PDFTextStripper().getText(document)
        }
    }
}
