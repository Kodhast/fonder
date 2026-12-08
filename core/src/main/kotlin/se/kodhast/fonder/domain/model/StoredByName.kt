package se.kodhast.fonder.domain.model

import se.kodhast.db.schema.WireEnum

/**
 * Ett enum som lagras med sitt Kotlin-namn ([Enum.name]) i Firestore (ADR-002 punkt 3) – samma namn som
 * säkerhetskopian (`BackupPayload`, kotlinx.serialization) och Room-kolumnerna redan bär. Ett omdöpt värde ändrar därmed
 * lagrad data i alla tre, och kräver ett medvetet beslut (höjd `schemaVersion`, ny lista i `firestore.rules`).
 *
 * Gör domänens enum läsbara för db-bibliotekets fälthjälpare (`wire`, `wireOrNull`, `encodeWire`) utan att någon
 * codec tolkar namnen på egen hand.
 */
interface StoredByName : WireEnum {
    override val wire: String get() = (this as Enum<*>).name
}
