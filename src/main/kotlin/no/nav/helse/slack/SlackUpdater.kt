package no.nav.helse.slack

import no.nav.helse.innmeldinger.Innmeldingsoversikt
import no.nav.helse.model.RedTeam
import no.nav.helse.model.Workday
import org.slf4j.LoggerFactory
import java.time.Clock
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime

class SlackUpdater(
    private val clock: Clock,
    private val slackClient: RedTeamSlack,
    private val redTeam: RedTeam,
    private val innmeldingsoversikt: Innmeldingsoversikt,
) {
    private val logger = LoggerFactory.getLogger("red-team-slack-updater")
    private val now get() = LocalDateTime.now(clock)
    private val today get() = now.toLocalDate()

    // Nye meldinger postes mellom 8 og 20, og red team tagges bare mellom 8 og 16. Oversikten oppdateres når som helst.
    private val postetimer = 8 until 20
    private val taggetimer = 8 until 16
    private val tagg get() = now.hour in taggetimer
    private val tulletidsrommet = LocalTime.of(8, 30)..LocalTime.of(9, 30)

    // Siste tekst i oversikten, så den bare redigeres når innholdet er endret
    private var sistPostet: Oversikt? = null

    private data class Oversikt(
        val ts: String,
        val tekst: String,
    )

    private var tulleLock = false

    fun handleOverride(overrideDate: LocalDate) {
        if (overrideDate != today) return
        val redTeamForDay = redTeam.teamFor(today)
        if (redTeamForDay !is Workday) return
        slackClient.updateRedTeamGroup(redTeamForDay)
        slackClient.postRedTeamOverride(redTeamForDay, tagg)
    }

    fun update() {
        postMorgenmeldingOgOversikt()
        tulle()
    }

    // Ser i Slack hver gang, så en slettet oversikt blir postet på nytt med en gang
    private fun postMorgenmeldingOgOversikt() {
        val morgenmelding =
            try {
                slackClient.finnMorgenmelding(today)
            } catch (e: Exception) {
                logger.error("Klarte ikke å se etter dagens morgenmelding i Slack", e)
                return
            }
        val oversiktTs = morgenmelding?.innmeldingsoversiktTs
        if (oversiktTs != null) {
            oppdater(oversiktTs)
            return
        }
        if (now.hour !in postetimer) return
        val tråd = morgenmelding?.ts ?: postMorgenmelding() ?: return
        postInnmeldingsoversikt(tråd)
    }

    // På dager uten red team kommer oversikten likevel, i tråden til en morgenmelding som ikke tagger noen
    private fun postMorgenmelding(): String? {
        val redTeamForDay = redTeam.teamFor(today)
        if (redTeamForDay is Workday) return postMorgenmelding(redTeamForDay)
        return try {
            slackClient.postMorgenmeldingUtenRedTeam(today).also {
                logger.info("Morgenmeldingen for en dag uten red team er postet")
            }
        } catch (e: Exception) {
            logger.error("Klarte ikke å poste morgenmeldingen for en dag uten red team", e)
            null
        }
    }

    // Gruppa oppdateres først, så en feil der ikke gir en morgenmelding som aldri får oppdatert gruppa
    private fun postMorgenmelding(redTeamForDay: Workday): String? =
        try {
            slackClient.updateRedTeamGroup(redTeamForDay)
            logger.info("Today's red team has been updated in the slack user group")
            slackClient.postRedTeam(redTeamForDay, tagg).also {
                logger.info("Today's red team has been posted to slack")
            }
        } catch (e: Exception) {
            logger.error("Error occurred attempting to use slack API", e)
            null
        }

    // Egen feilhåndtering, så en feil her ikke stopper morgenmeldingen eller gruppeoppdateringen
    private fun postInnmeldingsoversikt(tråd: String) {
        try {
            val tekst = innmeldingsoversikt.lag(clock.instant())
            val ts = slackClient.postInnmeldingsoversikt(tråd = tråd, tekst = tekst)
            sistPostet = Oversikt(ts, tekst)
            logger.info("Oversikten over innmeldinger er postet i tråden til dagens red team")
        } catch (e: Exception) {
            logger.error("Klarte ikke å poste oversikten over innmeldinger", e)
        }
    }

    private fun oppdater(ts: String) {
        try {
            val tekst = innmeldingsoversikt.lag(clock.instant())
            if (sistPostet == Oversikt(ts, tekst)) return
            slackClient.oppdaterInnmeldingsoversikt(ts = ts, tekst = tekst)
            sistPostet = Oversikt(ts, tekst)
            logger.info("Oversikten over innmeldinger er oppdatert")
        } catch (e: Exception) {
            logger.error("Klarte ikke å oppdatere oversikten over innmeldinger", e)
        }
    }

    private fun erITulletidsrommet() = now.dayOfWeek == DayOfWeek.FRIDAY && now.toLocalTime() in tulletidsrommet

    private fun tulle() {
        if (erITulletidsrommet() && !tulleLock) {
            try {
                slackClient.tullOgFjas()
                logger.info("Tulla litt")
                tulleLock = true
            } catch (e: Exception) {
                logger.error("Error occurred attempting to use slack API", e)
            }
        } else if (!erITulletidsrommet() && tulleLock) {
            tulleLock = false
        }
    }
}
