package se.kodhast.fonder.domain.model

/**
 * Vad notiserna om väntande beslut redan sagt (BYT-notiser, issue #311): dagen för den senaste
 * notisen och nycklarna för det som aviserats. Driftstatus, inte ett val — ingår inte i backupen;
 * efter en återställning kan en notis därför komma en gång till.
 */
data class DecisionNoticeLog(
    /** Dagen (epoch day) då den senaste notisen visades, null om ingen visats. Högst en per dag. */
    val lastNoticeEpochDay: Long? = null,
    /** Nycklarna (se `DecisionNoticePlanner`) för det som redan aviserats — samma sak aviseras aldrig två gånger. */
    val notifiedKeys: Set<String> = emptySet()
)
