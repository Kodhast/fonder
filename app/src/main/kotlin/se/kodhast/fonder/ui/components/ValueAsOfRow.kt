package se.kodhast.fonder.ui.components

import androidx.annotation.StringRes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import se.kodhast.fonder.R
import se.kodhast.ui.theme.AppTheme

private val dateFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd")

/**
 * Diskret "Värde per <datum>"-rad (POR-7, issue #27) — visar NAV-datumet bredvid ett värde så
 * en normal endagsförskjutning mot en extern källa (t.ex. banken) blir begriplig i stället för
 * att se ut som ett fel. Delad mellan Portfölj och Hem (regel 4) i stället för en kopia var.
 * Renderar ingenting om [navEpochDay] är null (inget känt värde att ange datum för).
 *
 * @param format texten med datumet som `%1$s` – standard "Värde per <datum>"; genomlysningen (POR-13)
 *   skriver "Uppgifter per <datum>" med samma stil och datumformat.
 */
@Composable
fun ValueAsOfRow(navEpochDay: Long?, modifier: Modifier = Modifier, @StringRes format: Int = R.string.format_value_as_of) {
    if (navEpochDay == null) return
    Text(
        stringResource(format, LocalDate.ofEpochDay(navEpochDay).format(dateFormatter)),
        style = AppTheme.typography.caption,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier
    )
}
