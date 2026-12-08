package se.kodhast.fonder.data.migration

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.IOException
import javax.inject.Inject
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import se.kodhast.fonder.di.IoDispatcher

/** En sparad kopia: [ref] för att läsa den igen ([CopyFileStore.read]) och [name], namnet användaren ser. */
data class SavedCopy(val ref: String, val name: String)

/**
 * Där flytten sparar sin kopia av användardatan innan något skrivs till Firestore (#341 steg D): en fil i Hämtade
 * filer. Bakom ett gränssnitt, så att flyttens tester kan fejka den och pröva en kopia som inte går att spara eller
 * läsa tillbaka.
 */
interface CopyFileStore {
    /** Sparar [bytes] som en **ny** fil med namnet [fileName] (finns namnet får filen ett eget). Kastar vid fel. */
    suspend fun save(fileName: String, bytes: ByteArray): SavedCopy

    /** Filens innehåll som det ligger lagrat. Kastar om den inte går att läsa. */
    suspend fun read(copy: SavedCopy): ByteArray
}

/**
 * Hämtade filer via `MediaStore.Downloads` (API 29+, appens minSdk är 30): ingen behörighet krävs för en fil appen
 * själv skapar, och filen ligger kvar om appen avinstalleras – den är användarens kopia, inte appens. Filen skrivs
 * först som väntande (`IS_PENDING`), så att ingen annan app ser en halvskriven fil, och tas bort om skrivningen
 * misslyckas.
 */
class MediaStoreCopyFileStore @Inject constructor(
    @ApplicationContext private val context: Context,
    @param:IoDispatcher private val io: CoroutineDispatcher
) : CopyFileStore {

    override suspend fun save(fileName: String, bytes: ByteArray): SavedCopy = withContext(io) {
        val resolver = context.contentResolver
        val pending = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, fileName)
            put(MediaStore.Downloads.MIME_TYPE, MIME_TYPE)
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), pending)
            ?: throw IOException("Filen kunde inte skapas i Hämtade filer")
        try {
            resolver.openOutputStream(uri, "w")?.use { it.write(bytes) } ?: throw IOException("Filen kunde inte öppnas för skrivning")
            resolver.update(uri, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null)
        } catch (e: Exception) {
            resolver.delete(uri, null, null)
            throw e
        }
        SavedCopy(uri.toString(), displayName(uri) ?: fileName)
    }

    override suspend fun read(copy: SavedCopy): ByteArray = withContext(io) {
        context.contentResolver.openInputStream(Uri.parse(copy.ref))?.use { it.readBytes() } ?: throw IOException("Filen kunde inte läsas")
    }

    /** Namnet MediaStore gav filen – ett eget, t.ex. "… (1).json", när namnet redan fanns. */
    private fun displayName(uri: Uri): String? = context.contentResolver.query(uri, arrayOf(MediaStore.Downloads.DISPLAY_NAME), null, null, null)
        ?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }

    private companion object {
        const val MIME_TYPE = "application/json"
    }
}
