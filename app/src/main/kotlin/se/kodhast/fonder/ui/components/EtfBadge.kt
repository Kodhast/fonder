package se.kodhast.fonder.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import se.kodhast.fonder.R
import se.kodhast.fonder.ui.theme.Neutral
import se.kodhast.ui.components.InfoPill
import se.kodhast.ui.theme.Tone

/**
 * Märkningen "ETF" för en börshandlad fond (POR-11, issue #304) – bredvid [RiskBadge] i Fondsöks
 * ETF-träffar och på Fonddetalj. Samma neutrala märke som risknivån: det säger vad fonden är, inget
 * mer. Förkortningen läses ut som "Börshandlad fond" (UI-3).
 */
@Composable
fun EtfBadge(modifier: Modifier = Modifier) {
    InfoPill(
        text = stringResource(R.string.etf_badge_label),
        modifier = modifier,
        tone = Tone.Neutral,
        contentDescription = stringResource(R.string.etf_badge_description)
    )
}
