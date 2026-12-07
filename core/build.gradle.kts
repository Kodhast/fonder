// Domänen (domain/model och de rena use casen i domain/usecase) som ren Kotlin/JVM – inga Android-,
// Room- eller Hilt-beroenden, så att testerna körs utan Android SDK (ARKITEKTUR.md → Moduler och
// paket, #171). Java-målet sätts en gång för alla moduler i rotens build.gradle.kts.
plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
}

dependencies {
    implementation(libs.kotlinx.serialization.json)
    // Databasbiblioteket (ADR-002): codecs, DocumentRules och SchemaPolicy i data/firestore. `api`, eftersom domänens
    // enum är WireEnum (lagrade med sina namn) och :app ser dem; ren Kotlin, ingen Firestore-SDK.
    api(libs.kodhast.db.core)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.kodhast.db.testing)
}

// TaxCalcTest jämför ISK_PARAMETERS med tools/fondmatte och skill fondmatematik (issue #199): de
// två filerna är testets indata, så att build cache inte hoppar över testet när bara de ändrats.
tasks.test {
    val taxParameterSources = listOf(
        rootProject.file("tools/fondmatte/fondmatte.py"),
        rootProject.file(".claude/skills/fondmatematik/SKILL.md")
    )
    inputs.files(taxParameterSources).withPropertyName("taxParameterSources").withPathSensitivity(PathSensitivity.NONE)
    // Firestore-facit (ADR-002, #341): codec-, rules- och samlingstesterna läser rules, fixturen och verktygens
    // samlingslista ur repot, så de är indata av samma skäl.
    val firestoreSources = listOf(
        rootProject.file("firestore.rules"),
        rootProject.file("tools/db/db.config.json"),
        rootProject.file("tools/db/test/fixtures/documents.json")
    )
    inputs.files(firestoreSources).withPropertyName("firestoreSources").withPathSensitivity(PathSensitivity.NONE)
}
