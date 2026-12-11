package no.nav.helse.innmeldinger

import java.time.Instant

/**
 * En innmelding i #helseytelser-saksbehandler. Bevisst uten meldingstekst:
 * teksten kan inneholde personopplysninger og skal aldri ut av Slack-kallet.
 */
data class Innmelding(
    val ts: String,
    val tidspunkt: Instant,
    // Emoji (uten hudtone) til brukerne som har reagert med den
    val reaksjoner: Map<String, List<String>>,
) {
    val status: Status
        get() =
            when {
                reaksjoner.keys.any { it in Status.LØST.emojier } -> Status.LØST
                reaksjoner.keys.any { it in Status.EGET_SPOR.emojier } -> Status.EGET_SPOR
                reaksjoner.keys.any { it in Status.UNDER_ARBEID.emojier } -> Status.UNDER_ARBEID
                else -> Status.IKKE_TATT
            }

    val tattAv: List<String>
        get() =
            Status.UNDER_ARBEID.emojier
                .flatMap { reaksjoner[it].orEmpty() }
                .distinct()
}

enum class Status(
    val emojier: Set<String>,
    val åpen: Boolean,
) {
    IKKE_TATT(emptySet(), åpen = true),
    UNDER_ARBEID(setOf("eyes"), åpen = true),
    EGET_SPOR(setOf("notert"), åpen = false),
    LØST(setOf("checked", "solved"), åpen = false),
}
