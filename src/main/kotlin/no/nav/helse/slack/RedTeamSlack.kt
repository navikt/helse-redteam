package no.nav.helse.slack

import com.slack.api.Slack
import com.slack.api.model.Message
import no.nav.helse.model.Workday
import no.nav.helse.slack.RedTeamSlack.Companion.tekst
import no.nav.helse.teamDataFromFile
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatterBuilder
import java.time.temporal.ChronoField
import java.util.*

/** Dagens morgenmelding slik den ligger i Slack. ts brukes som tråd for oversikten. */
data class Morgenmelding(
    val ts: String,
    /** ts til oversikten i tråden, hvis den er postet */
    val innmeldingsoversiktTs: String?,
)

interface RedTeamSlack {
    fun finnMorgenmelding(dato: LocalDate): Morgenmelding?

    /**
     * @param tagg tagger red team når true, ellers står bare navnene i meldingen
     * @return ts til meldingen, slik at det kan svares i tråden
     */
    fun postRedTeam(
        team: Workday,
        tagg: Boolean,
    ): String

    /** Morgenmeldingen på dager uten red team. @return ts til meldingen, slik at det kan svares i tråden */
    fun postMorgenmeldingUtenRedTeam(dato: LocalDate): String

    /** @return ts til oversikten, slik at den kan oppdateres */
    fun postInnmeldingsoversikt(
        tråd: String,
        tekst: String,
    ): String

    fun oppdaterInnmeldingsoversikt(
        ts: String,
        tekst: String,
    )

    fun postRedTeamOverride(
        team: Workday,
        tagg: Boolean,
    )

    fun tullOgFjas()

    fun updateRedTeamGroup(team: Workday)

    companion object {
        fun Workday.toPostText() =
            teams.joinToString("") { team ->
                " - ${team.redteamMembers.joinToString { "<@${it.slackId}>" }} (${team.team})\n"
            }

        fun Workday.toNameText() =
            teams.joinToString("") { team ->
                " - ${team.redteamMembers.joinToString { it.name }} (${team.team})\n"
            }

        fun Workday.tekst(tagg: Boolean) = if (tagg) toPostText() else toNameText()
    }
}

class RedTeamSlackClient(
    private val token: String,
    private val slackChannel: String,
    private val tullekanal: String,
    private val userGroup: String,
) : RedTeamSlack {
    private val client: Slack get() = Slack.getInstance()

    // Morgenmeldingen og oversikten merkes med metadata, så appen finner dem igjen uten å huske noe selv
    override fun finnMorgenmelding(dato: LocalDate): Morgenmelding? {
        val historikk =
            client.methods(token).conversationsHistory {
                it
                    .channel(slackChannel)
                    .oldest(dato.atStartOfDay(oslo).toEpochSecond().toString())
                    .includeAllMetadata(true)
                    .limit(200)
            }
        if (!historikk.isOk) {
            throw RuntimeException("Error occured when reading slack history: ${historikk.error}")
        }
        val morgenmelding =
            historikk.messages.firstOrNull {
                it.metadata?.eventType == MORGENMELDING && it.metadata.eventPayload?.get("dato") == dato.toString()
            } ?: return null

        val tråd =
            client.methods(token).conversationsReplies {
                it
                    .channel(slackChannel)
                    .ts(morgenmelding.ts)
                    .includeAllMetadata(true)
                    .limit(200)
            }
        if (!tråd.isOk) {
            throw RuntimeException("Error occured when reading slack thread: ${tråd.error}")
        }
        return Morgenmelding(
            ts = morgenmelding.ts,
            innmeldingsoversiktTs = tråd.messages.firstOrNull { it.metadata?.eventType == INNMELDINGSOVERSIKT }?.ts,
        )
    }

    override fun postRedTeam(
        team: Workday,
        tagg: Boolean,
    ): String {
        val dateString = team.date.format(formatter)
        val response =
            client.methods(token).chatPostMessage {
                it
                    .channel(slackChannel)
                    .text(
                        ":wave: :small_airplane: Red team for $dateString:\n" +
                            team.tekst(tagg) +
                            "Red team kan administreres på <https://sykepenger-red-team.ansatt.nav.no|sykepenger-red-team.ansatt.nav.no>\n" +
                            RUTINE,
                    ).metadata(Message.Metadata(MORGENMELDING, mapOf("dato" to team.date.toString())))
            }

        if (!response.isOk) {
            throw RuntimeException("Error occured when posting to slack: ${response.errors}")
        }
        return response.ts
    }

    override fun postMorgenmeldingUtenRedTeam(dato: LocalDate): String {
        val response =
            client.methods(token).chatPostMessage {
                it
                    .channel(slackChannel)
                    .text(":wave: Ingen har red team ${dato.format(formatter)}. Oversikten over innmeldinger ligger i tråden.\n$RUTINE")
                    .metadata(Message.Metadata(MORGENMELDING, mapOf("dato" to dato.toString())))
            }
        if (!response.isOk) {
            throw RuntimeException("Error occured when posting to slack: ${response.errors}")
        }
        return response.ts
    }

    override fun postInnmeldingsoversikt(
        tråd: String,
        tekst: String,
    ): String {
        val response =
            client.methods(token).chatPostMessage {
                it
                    .channel(slackChannel)
                    .threadTs(tråd)
                    .text(tekst)
                    .unfurlLinks(false)
                    .unfurlMedia(false)
                    .metadata(oversiktsmetadata)
            }
        if (!response.isOk) {
            throw RuntimeException("Error occured when posting to slack: ${response.error}")
        }
        return response.ts
    }

    // Metadata sendes med på nytt, så oversikten fortsatt kan kjennes igjen etter redigering
    override fun oppdaterInnmeldingsoversikt(
        ts: String,
        tekst: String,
    ) {
        val response =
            client.methods(token).chatUpdate {
                it
                    .channel(slackChannel)
                    .ts(ts)
                    .text(tekst)
                    .metadata(oversiktsmetadata)
            }
        if (!response.isOk) {
            throw RuntimeException("Error occured when updating message on slack: ${response.error}")
        }
    }

    override fun postRedTeamOverride(
        team: Workday,
        tagg: Boolean,
    ) {
        val dateString = team.date.format(formatter)
        val response =
            client.methods(token).chatPostMessage {
                it
                    .channel(slackChannel)
                    .text(
                        ":wave: :small_airplane: Red team har blitt oppdatert for $dateString: :thanks: \n" +
                            team.tekst(tagg) +
                            "Red team kan administreres på <https://sykepenger-red-team.ansatt.nav.no|sykepenger-red-team.ansatt.nav.no>\n" +
                            RUTINE,
                    )
            }

        if (!response.isOk) {
            throw RuntimeException("Error occured when posting to slack: ${response.errors}")
        }
    }

    override fun tullOgFjas() {
        val kandidater =
            tulleFolk.keys
                .toList()
                .shuffled()
                .take(2)
        siNoeTull(tulleMessages.shuffled().first()("<@${kandidater.last()}>"))
        siNoeTull(memeMessages.shuffled().first()("<@${kandidater.first()}>"))
    }

    private fun siNoeTull(fjas: String) {
        val response =
            client.methods(token).chatPostMessage {
                it
                    .channel(tullekanal)
                    .text(fjas)
            }
        if (!response.isOk) {
            throw RuntimeException("Error occured when posting to slack: ${response.errors}")
        }
    }

    override fun updateRedTeamGroup(team: Workday) {
        val slackIDs = team.teams.flatMap { it.redteamMembers }.map { it.slackId }
        val response = client.methods(token).usergroupsUsersUpdate { it.usergroup(userGroup).users(slackIDs) }
        if (!response.isOk) {
            throw RuntimeException("Error occurred when updating group on slack: ${response.error}")
        }
    }

    private companion object {
        const val MORGENMELDING = "red_team_morgenmelding"
        const val INNMELDINGSOVERSIKT = "red_team_innmeldingsoversikt"
        const val RUTINE = "Rutinen for red team: <https://sas-whiteboard.ansatt.nav.no/speilvakta.html|Speilvakta (forslag)>"
        val oslo: ZoneId = ZoneId.of("Europe/Oslo")
        val oversiktsmetadata = Message.Metadata(INNMELDINGSOVERSIKT, mapOf("innhold" to "innmeldingsoversikt"))
        val formatter =
            DateTimeFormatterBuilder()
                .appendText(ChronoField.DAY_OF_MONTH)
                .appendLiteral(". ")
                .appendText(ChronoField.MONTH_OF_YEAR)
                .toFormatter(Locale.getDefault())
    }
}

private val tulleFolk =
    teamDataFromFile()
        .flatMap { it.members }
        .associate { it.slackId to it.name }

internal val tulleMessages: List<(person: String) -> String> =
    listOf(
        { ":wave: God fredag, $it! Hvis uka di var en av appene våre, hvilken ville det vært? Spleis, Spesialist, Spøkelse eller noe helt annet? Begrunn gjerne :thinking-ass:" },
        { ":wave: Morning $it :ffingerguns: Oppsummer uka di som en commit-melding med gitmoji. Eksempel: «:fire: Fjerner alle møter»" },
        { ":wave: Hei $it! Beskriv uka di med tre emojier, så gjetter vi andre hva som skjedde :pepe-giggles:" },
        { ":wave: God morgen $it! Vi trenger en ny app. Finn på navnet og hva den gjør. Eneste regel: navnet må begynne med «sp» :rocket:" },
        { ":wave: Hallo $it! Arbeidsgiverperioden er 16 dager. Hvor lang er din personlige oppstartsperiode før hjernen er på jobb om morgenen? :coffee:" },
        { ":wave: Morning $it :sloth: Hvis denne uka var et dyr, hvilket dyr ville det vært?" },
        { ":wave: God fredag $it! Når er skjæringstidspunktet for helgen din? Kl. 15:00, eller er du der allerede? :thinking-ass:" },
        { ":wave: Hei $it :excited: Du har fått 6G å bruke på helgen. Hva gjør du med pengene? :moneybag:" },
        { ":wave: Morning $it! To sannheter og én løgn om deg. Vi gjetter i tråden :male-detective:" },
        { ":wave: Hei $it :jammin_squirtle: Hvilken sang har gått på repeat hos deg denne uka? Lenke i tråden, takk!" },
        { ":wave: Morning $it :pirate: Hva er ukas lille seier? Alt teller." },
        { ":wave: Hei $it :small_airplane: Hva er det rareste du har fått spørsmål om som red team? Anonymiser gjerne :shushing_face:" },
        { ":wave: God fredag $it :yum: Hva er det beste du har spist denne uka?" },
    )

internal val memeMessages: List<(person: String) -> String> =
    listOf(
        { ":wave: Fredagsmeme! $it åpner: del den beste memen du har sett denne uka. Den trenger ikke handle om jobb. Alle andre fyller på i tråden :ffingerguns:" },
        { ":wave: GIF-fredag! $it starter med en GIF som beskriver uka. Alle andre svarer med en GIF tilbake :pepe-giggles:" },
    )
