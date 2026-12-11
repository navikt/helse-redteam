package no.nav.helse.slack

import io.mockk.clearAllMocks
import io.mockk.mockk
import io.mockk.verify
import no.nav.helse.AbstractRedTeamTest
import no.nav.helse.model.Workday
import no.nav.helse.slack.RedTeamSlack.Companion.toPostText
import org.junit.jupiter.api.Test
import java.time.Duration
import java.time.Instant
import kotlin.test.assertEquals

internal class SlackUpdaterTest : AbstractRedTeamTest() {
    @Test
    fun `updates user group and post message on slack in the morning on a workday`() {
        val slackClient = mockk<RedTeamSlack>(relaxed = true)
        val testklokke = MutableClock(tidspunkt(8, 26))
        val updater = SlackUpdater(testklokke, slackClient, redTeam(), lagInnmeldingsoversikt())
        testklokke += Duration.ofDays(1)

        // Sjekk at det bare blir gjort en gang for dagen
        updater.update()
        updater.update()
        updater.update()

        verify(exactly = 1) { slackClient.updateRedTeamGroup(any()) }
        verify(exactly = 1) { slackClient.postRedTeam(any()) }
    }

    @Test
    fun `does not update or post outside morning`() {
        val slackClient = mockk<RedTeamSlack>(relaxed = true)
        val testklokke = MutableClock(tidspunkt(8, 26))
        val updater = SlackUpdater(testklokke, slackClient, redTeam(), lagInnmeldingsoversikt())
        testklokke += Duration.ofHours(1)

        updater.update()

        verify(exactly = 0) { slackClient.updateRedTeamGroup(any()) }
        verify(exactly = 0) { slackClient.postRedTeam(any()) }
    }

    @Test
    fun `post and update next day (testing the date check)`() {
        val slackClient = mockk<RedTeamSlack>(relaxed = true)
        val testklokke = MutableClock(tidspunkt(7, 26))
        val updater = SlackUpdater(testklokke, slackClient, redTeam(), lagInnmeldingsoversikt())

        updater.update()
        verify(exactly = 0) { slackClient.updateRedTeamGroup(any()) }
        verify(exactly = 0) { slackClient.postRedTeam(any()) }

        testklokke += Duration.ofHours(1)
        updater.update()
        verify(exactly = 1) { slackClient.updateRedTeamGroup(any()) }
        verify(exactly = 1) { slackClient.postRedTeam(any()) }
        clearAllMocks()

        testklokke += Duration.ofHours(1)
        updater.update()
        verify(exactly = 0) { slackClient.updateRedTeamGroup(any()) }
        verify(exactly = 0) { slackClient.postRedTeam(any()) }

        testklokke.nyttTidspunkt(8, 27, 1)
        updater.update()
        verify(exactly = 1) { slackClient.updateRedTeamGroup(any()) }
        verify(exactly = 1) { slackClient.postRedTeam(any()) }
    }

    @Test
    fun `handles non-workdays correctly`() {
        val slackClient = mockk<RedTeamSlack>(relaxed = true)
        val starttidspunkt = tidspunkt(7, 23, 12)
        val testklokke = MutableClock(starttidspunkt)
        val updater =
            SlackUpdater(
                testklokke,
                slackClient,
                redTeam(),
                lagInnmeldingsoversikt(),
            )

        fun assertPoster(tidspunkt: Instant) {
            testklokke.nyttTidspunkt(tidspunkt)
            updater.update()
            verify(exactly = 1) { slackClient.updateRedTeamGroup(any()) }
            verify(exactly = 1) { slackClient.postRedTeam(any()) }
            clearAllMocks()
        }

        fun assertPosterIkke(tidspunkt: Instant) {
            testklokke.nyttTidspunkt(tidspunkt)
            updater.update()
            verify(exactly = 0) { slackClient.updateRedTeamGroup(any()) }
            verify(exactly = 0) { slackClient.postRedTeam(any()) }
        }

        assertPoster(tidspunkt(8, 23, 12))

        assertPosterIkke(tidspunkt(8, 24, 12)) // lørdag

        assertPosterIkke(tidspunkt(8, 25, 12)) // søndag (OG helligdag)

        assertPosterIkke(tidspunkt(8, 26, 12)) // 2. juledag

        assertPoster(tidspunkt(8, 27, 12))
    }

    @Test
    fun `poster oversikten over innmeldinger i tråden under morgenmeldingen`() {
        val slack = FakeRedTeamSlack()
        val oversikt = lagInnmeldingsoversikt()
        val testklokke = MutableClock(tidspunkt(7, 27, 12))
        val updater = SlackUpdater(testklokke, slack, redTeam(), oversikt)
        testklokke += Duration.ofHours(1)

        updater.update()

        assertEquals(listOf(slack.trådTilMorgenmelding to oversikt.lag(testklokke.instant())), slack.svarITråd)
    }

    @Test
    fun `feil i oversikten stopper ikke morgenmeldingen og blir ikke prøvd på nytt samme dag`() {
        val slack = FakeRedTeamSlack()
        val oversikt = lagInnmeldingsoversikt(FakeInnmeldingskilde(feil = RuntimeException("not_in_channel")))
        val testklokke = MutableClock(tidspunkt(7, 27, 12))
        val updater = SlackUpdater(testklokke, slack, redTeam(), oversikt)
        testklokke += Duration.ofHours(1)

        updater.update()
        updater.update()

        assertEquals(1, slack.morgenmeldinger)
        assertEquals(1, slack.gruppeoppdateringer)
        assertEquals(emptyList(), slack.svarITråd)
    }

    @Test
    fun `lager riktig tekst for posting til slack`() {
        val dato = START_DATE.plusDays(2)
        val etRedTeam = redTeam()

        val førOverride =
            """
                | - <@slackid-Morten> (Fag)
                | - <@slackid-Christian> (Utvikling)
                |
            """.trimMargin()
        assertEquals(førOverride, (etRedTeam.teamFor(dato) as Workday).toPostText())

        val etterOverride =
            """
                | - <@slackid-Morten> (Fag)
                | - <@slackid-David>, <@slackid-Sondre> (Utvikling)
                |
            """.trimMargin()

        etRedTeam.override(listOf("David", "Sondre"), "Utvikling", dato)

        val workday = etRedTeam.teamFor(dato) as Workday
        assertEquals(etterOverride, workday.toPostText())
    }
}

private class FakeRedTeamSlack : RedTeamSlack {
    val trådTilMorgenmelding = "1765436400.000100"
    var morgenmeldinger = 0
    var gruppeoppdateringer = 0
    val svarITråd = mutableListOf<Pair<String, String>>()

    override fun postRedTeam(team: Workday): String {
        morgenmeldinger++
        return trådTilMorgenmelding
    }

    override fun postSvarITråd(
        tråd: String,
        tekst: String,
    ) {
        svarITråd += tråd to tekst
    }

    override fun postMelding(tekst: String) {}

    override fun postRedTeamOverride(team: Workday) {}

    override fun tullOgFjas() {}

    override fun updateRedTeamGroup(team: Workday) {
        gruppeoppdateringer++
    }
}
