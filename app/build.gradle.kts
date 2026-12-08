import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp)
    alias(libs.plugins.hilt)
    alias(libs.plugins.kotlin.serialization)
    // Läser app/google-services.json och genererar bl.a. R.string.default_web_client_id,
    // som Credential Manager begär ID-token för (TP-6). Filen är incheckad — utan den
    // fäller pluginet bygget, se docs/GOOGLE-SETUP.md.
    alias(libs.plugins.google.services)
    // Skärmdumpar i JVM (Robolectric): recordRoborazziDebug / verifyRoborazziDebug (skill testing-strategy)
    alias(libs.plugins.roborazzi)
}

private val buildTimestamp = SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(Date())

private val versionNameOverride = findProperty("versionNameOverride") as String?

// Versionen står i version.properties (ARKITEKTUR.md → Byggkonfiguration).
private val appVersion = Properties().apply {
    rootProject.file("version.properties").inputStream().use { load(it) }
}

private val localProps = Properties().apply {
    rootProject.file("local.properties").takeIf { it.exists() }?.inputStream()?.use { load(it) }
}

android {
    namespace = "se.kodhast.fonder"
    compileSdk {
        version = release(37) { minorApiLevel = 1 }
    }

    defaultConfig {
        // Appens id står kvar efter bytet till se.kodhast.fonder: telefonerna uppdaterar samma app,
        // och Google-inloggningen och Drive-backupen är knutna till id:t (fonder #253).
        applicationId = "se.partee71.fonder"
        minSdk = 30
        targetSdk = 36
        versionCode = appVersion.getProperty("versionCode").toInt()
        versionName = versionNameOverride ?: appVersion.getProperty("versionName")

        // HiltTestApplication i stället för FonderApp, så att @HiltAndroidTest kan starta MainActivity.
        testInstrumentationRunner = "se.kodhast.fonder.HiltTestRunner"
    }

    val releaseStorePassword = localProps.getProperty("signing.storePassword")
        ?: System.getenv("SIGNING_STORE_PASSWORD")
    val releaseKeyPassword = localProps.getProperty("signing.keyPassword")
        ?: System.getenv("SIGNING_KEY_PASSWORD")
    val hasSigningCredentials = releaseStorePassword != null && releaseKeyPassword != null

    signingConfigs {
        // Fast, incheckad debug-keystore (se .gitignore) — annars auto-genererar AGP en ny
        // ~/.android/debug.keystore per körning på GitHub Actions ephemeral runners, vilket
        // gör att varje CI-byggd debug-APK signeras med olika nyckel och inte går att
        // installera som uppgradering av föregående. Lösenord/alias är Android-standard.
        getByName("debug") {
            storeFile = file("debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
        if (hasSigningCredentials) {
            create("release") {
                storeFile = file("fonder.jks")
                storePassword = releaseStorePassword
                keyAlias = localProps.getProperty("signing.keyAlias")
                    ?: System.getenv("SIGNING_KEY_ALIAS")
                    ?: "fonder"
                keyPassword = releaseKeyPassword
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            if (hasSigningCredentials) {
                signingConfig = signingConfigs.getByName("release")
            }
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
            excludes += "META-INF/DEPENDENCIES"
            excludes += "META-INF/INDEX.LIST"
            excludes += "META-INF/*.SF"
            excludes += "META-INF/*.DSA"
            excludes += "META-INF/*.RSA"
        }
    }

    testOptions {
        unitTests {
            // Robolectric läser appens resurser (strängar, tema) – krävs för Compose-tester i JVM.
            isIncludeAndroidResources = true
            // Riktig rendering i Robolectric, så att Roborazzi kan ta skärmdumpar.
            all {
                it.systemProperty("robolectric.graphicsMode", "NATIVE")
                // Robolectric 4.17 på SDK 36 skriver i FileDescriptor via jdk.internal.access.
                it.jvmArgs("--add-exports=java.base/jdk.internal.access=ALL-UNNAMED")
            }
        }
    }

    sourceSets {
        getByName("androidTest").assets.directories += "$projectDir/schemas"
    }
}

androidComponents {
    onVariants { variant ->
        variant.outputs.forEach { output ->
            (output as com.android.build.api.variant.impl.VariantOutputImpl).outputFileName.set(
                output.versionName.map { "fonder-$it-$buildTimestamp.apk" }
            )
        }
    }
}

roborazzi {
    outputDir.set(file("src/test/screenshots"))
}

ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
    arg("room.incremental", "true")
}

// Typer Compose-kompilatorn inte kan bevisa oföränderliga men som är det (skill compose-expert).
composeCompiler {
    stabilityConfigurationFiles.add(project.layout.projectDirectory.file("compose-stability.conf"))
}

dependencies {
    // Domänen: modeller och rena use cases (ren Kotlin/JVM, #171)
    implementation(project(":core"))
    implementation(libs.androidx.core.splashscreen)
    implementation(libs.androidx.compose.ui.text.googlefonts)
    implementation(libs.androidx.appcompat)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.navigation3.runtime)
    implementation(libs.androidx.navigation3.ui)
    implementation(libs.androidx.lifecycle.viewmodel.navigation3)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.collections.immutable)

    // Compose BOM
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)

    // Room
    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    ksp(libs.androidx.room.compiler)

    // DataStore
    implementation(libs.androidx.datastore.preferences)

    // Hilt
    implementation(libs.hilt.android)
    ksp(libs.hilt.compiler)
    implementation(libs.hilt.lifecycle.viewmodel.compose)

    // Image loading
    implementation(libs.coil.compose)

    // WorkManager + Hilt (backup/kursuppdatering)
    implementation(libs.work.runtime.ktx)
    implementation(libs.hilt.work)
    ksp(libs.hilt.work.compiler)

    // Nätverk + HTML-parsning för FundPriceRepository (se issue #2/#3)
    implementation(libs.okhttp)
    implementation(libs.jsoup)

    // PDF-textextraktion (import av avräkningsnotor, issue #8-uppföljning)
    implementation(libs.pdfbox.android)

    // Diagram (kurshistorik i Fonddetalj, se issue #7)
    implementation(libs.vico.compose.m3)
    // android-ui: tema, tillstånd och komponenter delade med ReseApoteket och Dagboken (#172–#174)
    implementation(libs.android.ui.components)
    // Navigationsramen: TabBackStack, AppNavHost och AppTransitions (NAV-7, #266 F2)
    implementation(libs.android.ui.navigation)

    // Google-inloggning (TP-6) — Firebase Auth växlar Googles ID-token mot en session,
    // Credential Manager äger kontoväljaren (ersätter utfasade GoogleSignIn).
    implementation(platform(libs.firebase.bom))
    implementation(libs.firebase.auth)
    implementation(libs.credentials)
    implementation(libs.credentials.play.services)
    implementation(libs.googleid)
    // Användardatan i Firestore offline-först (ADR-002, #341 steg C): db-biblioteket och Firestore-SDK:t ur samma BoM.
    implementation(libs.kodhast.db.firestore)
    implementation(libs.firebase.firestore)
    // Explicit, inte transitivt: FirebaseAuthRepository importerar kotlinx.coroutines.tasks.await
    // direkt, och versionen måste följa projektets övriga coroutines-version.
    implementation(libs.kotlinx.coroutines.play.services)

    // Molnbackup till Drive (TP-7 steg 2, SET-7). play-services-auth krävs för
    // Identity.getAuthorizationClient, som begär drive.appdata-scopet skilt från inloggningen.
    implementation(libs.google.auth.play.services)
    implementation(libs.google.api.client.android)
    implementation(libs.google.api.services.drive)

    // Debug
    debugImplementation(libs.androidx.compose.ui.tooling)
    debugImplementation(libs.androidx.compose.ui.test.manifest)

    // Unit tests
    testImplementation(libs.junit)
    testImplementation(libs.android.ui.testing)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.mockk)
    testImplementation(libs.turbine)
    // FakeCollections ur db-biblioteket: rundturen BackupPayload ↔ Firestore-dokument (ADR-002, #341 steg B)
    testImplementation(libs.kodhast.db.testing)
    // Compose i JVM (Robolectric), skärmdumpar (Roborazzi) och regel 4-kontrollen (Konsist)
    testImplementation(platform(libs.androidx.compose.bom))
    testImplementation(libs.androidx.compose.ui.test.junit4)
    testImplementation(libs.robolectric)
    testImplementation(libs.roborazzi)
    testImplementation(libs.roborazzi.compose)
    testImplementation(libs.roborazzi.junit.rule)
    testImplementation(libs.konsist)

    // Instrumented tests
    androidTestImplementation(libs.androidx.junit.ext)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.room.testing)
    androidTestImplementation(libs.kotlinx.coroutines.test)
    androidTestImplementation(libs.turbine)
    androidTestImplementation(libs.androidx.work.testing)
    androidTestImplementation(libs.hilt.android.testing)
    // FakeCollections i stället för Firestore i Hilt-testerna (FakeFirestoreModule)
    androidTestImplementation(libs.kodhast.db.testing)
    kspAndroidTest(libs.hilt.compiler)
}
