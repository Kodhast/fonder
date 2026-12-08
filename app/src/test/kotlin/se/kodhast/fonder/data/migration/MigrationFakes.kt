package se.kodhast.fonder.data.migration

import java.io.IOException
import kotlinx.coroutines.yield
import se.kodhast.db.data.DataError
import se.kodhast.db.data.RawDocumentWriter
import se.kodhast.db.data.RawDocuments
import se.kodhast.db.data.UserDirectory
import se.kodhast.db.schema.Doc
import se.kodhast.db.schema.RawDocument
import se.kodhast.db.testing.FakeStore
import se.kodhast.fonder.data.repository.BackupPayload
import se.kodhast.fonder.data.repository.LegacyUserData

/**
 * Servern för flytten i db-bibliotekets [FakeStore] – samma minne som `FakeCollections`, så att ett test kan läsa det
 * flytten skrivit med appens samlingar. Råa dokument skrivs med merge som `FirestoreRawWriter`; heltal lagras som `Long`
 * (fejkens Firestore-semantik). Styrs med [online], [failAfterBatches] och [tamper].
 */
class FakeMigrationServer(val store: FakeStore) :
    RawDocuments,
    RawDocumentWriter,
    UserDirectory {
    /** Utan nät blir varje läsning och skrivning [DataError.Offline]. */
    var online = true

    /** Så många batchar går igenom, sedan blir varje skrivning [DataError.Offline] (nätet försvinner mitt i). */
    var failAfterBatches: Int? = null

    /** Ändrar det som läses tillbaka för en sökväg ([documents]) – en server som inte har det som skrevs. */
    var tamper: (path: String, doc: Doc) -> Doc = { _, doc -> doc }

    /** Storleken på varje batch som skrivits, i ordning. */
    val batches = mutableListOf<Int>()

    /** Antal läsningar av ett enskilt dokument ([document]) – kontrollen av `users/{uid}`. */
    var documentReads = 0
        private set

    override suspend fun awaitPendingWrites() = Unit

    override suspend fun document(path: String): Doc? {
        documentReads++
        ensureOnline()
        return read(path)
    }

    override suspend fun collection(path: String): Map<String, Doc> {
        ensureOnline()
        return store.documents.value[path].orEmpty()
    }

    override suspend fun documents(paths: Collection<String>): Map<String, Doc> {
        ensureOnline()
        return paths.mapNotNull { path -> read(path)?.let { path to tamper(path, it) } }.toMap()
    }

    override suspend fun writeBatch(documents: List<RawDocument>): Result<Unit> {
        // Som Firestore: en batch väntar på servern, och appen hinner visa förloppet emellan.
        yield()
        if (!online || failAfterBatches?.let { batches.size >= it } == true) return Result.failure(DataError.Offline)
        require(documents.size <= RawDocumentWriter.MAX_BATCH)
        for (document in documents) store.set(parentOf(document.path), idOf(document.path), document.data, merge = true)
        batches += documents.size
        return Result.success(Unit)
    }

    override suspend fun deleteBatch(paths: List<String>): Result<Unit> {
        if (!online) return Result.failure(DataError.Offline)
        paths.forEach { store.delete(parentOf(it), idOf(it)) }
        return Result.success(Unit)
    }

    override suspend fun createIfMissing(uid: String, initial: Doc): Result<Doc> {
        if (!online) return Result.failure(DataError.Offline)
        val path = "users/$uid"
        return Result.success(read(path) ?: initial.also { store.set(parentOf(path), idOf(path), it, merge = false) })
    }

    /** Dokumentet på [path] som det ligger lagrat. */
    fun read(path: String): Doc? = store.read(parentOf(path), idOf(path))

    /** Dokumenten i samlingen [path]. */
    fun collectionOf(path: String): Map<String, Doc> = store.documents.value[path].orEmpty()

    private fun ensureOnline() {
        if (!online) throw DataError.Offline
    }

    private fun parentOf(path: String) = path.substringBeforeLast('/')

    private fun idOf(path: String) = path.substringAfterLast('/')
}

/** Room och de gamla valen som en säkerhetskopia, i minnet; [reads] räknar läsningarna, [error] gör dem omöjliga. */
class FakeLegacyUserData(var payload: BackupPayload = BackupPayload(exportedAtEpochMillis = 1)) : LegacyUserData {
    var reads = 0
        private set
    var error: Exception? = null

    override suspend fun snapshot(): BackupPayload {
        reads++
        error?.let { throw it }
        return payload
    }
}

/**
 * Hämtade filer i minnet. Ett namn som redan finns får ett eget, som i MediaStore. [failSave] gör sparandet omöjligt,
 * [corruptRead] gör att filen inte läses tillbaka likadan.
 */
class FakeCopyFileStore : CopyFileStore {
    val files = linkedMapOf<String, ByteArray>()
    var failSave = false
    var corruptRead = false

    override suspend fun save(fileName: String, bytes: ByteArray): SavedCopy {
        if (failSave) throw IOException("fullt")
        var name = fileName
        var n = 1
        while (name in files) name = fileName.removeSuffix(".json") + " (${n++}).json"
        files[name] = bytes.copyOf()
        return SavedCopy(ref = "content://downloads/$name", name = name)
    }

    override suspend fun read(copy: SavedCopy): ByteArray {
        val bytes = files.getValue(copy.name)
        return if (corruptRead) bytes.copyOf(bytes.size / 2) else bytes
    }
}
