package no.nav.helse.innmeldinger

import org.junit.jupiter.api.Test
import tools.jackson.module.kotlin.jacksonMapperBuilder
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

internal class InnmeldingsoversiktTest {
    private val sone = ZoneId.of("Europe/Oslo")
    private val startdato = LocalDate.of(2026, 11, 23)
    private val nå: Instant = LocalDateTime.of(2026, 12, 11, 7, 0).atZone(sone).toInstant()

    @Test
    fun `grupperer åpne saker etter hastegrad, løfter fram de som har ligget lenge og teller per uke`() {
        val ikkeTattLenge = melding(LocalDateTime.of(2026, 11, 24, 9, 0))
        val underArbeidLenge = melding(LocalDateTime.of(2026, 11, 25, 10, 0), "eyes::skin-tone-2" to "U1")
        val ikkeTatt = melding(LocalDateTime.of(2026, 12, 9, 8, 0)) + ("text" to "*Hastegrad:* C - Ønsker svar i løpet av uka")
        val ukjentSubtype =
            melding(LocalDateTime.of(2026, 12, 9, 9, 0)) +
                mapOf("subtype" to "en_ny_subtype", "text" to "A - Det haster veldig <!subteam^S123>")
        val løst = melding(LocalDateTime.of(2026, 12, 10, 8, 0), "eyes" to "U2", "checked" to "U2")
        val egetSpor = melding(LocalDateTime.of(2026, 12, 10, 9, 0), "eyes" to "U2", "notert" to "U2")
        val underArbeid = melding(LocalDateTime.of(2026, 12, 11, 6, 30), "eyes" to "U2") + ("text" to "B - Ønsker svar i løpet av dagen")
        val systemmelding = melding(LocalDateTime.of(2026, 12, 10, 11, 0)) + ("subtype" to "channel_join")
        val trådsvarTilKanalen = melding(LocalDateTime.of(2026, 12, 10, 12, 0)) + ("subtype" to "thread_broadcast")
        val førStart = melding(LocalDateTime.of(2026, 11, 20, 9, 0))

        val oversikt =
            oversikt(
                ikkeTattLenge,
                underArbeidLenge,
                ikkeTatt,
                ukjentSubtype,
                løst,
                egetSpor,
                underArbeid,
                systemmelding,
                trådsvarTilKanalen,
                førStart,
            ).lag(nå)

        assertEquals(
            """
            |*Innmeldinger fra saksbehandlerne* (fra og med 23.11.2026)
            |
            |:hourglass: *Over 14 dager* (2)
            |• *?* – <${lenke(ikkeTattLenge)}|24.11 kl. 09:00> – 17 dager – ikke tatt
            |• *?* – <${lenke(underArbeidLenge)}|25.11 kl. 10:00> – 16 dager – under arbeid – Kari
            |
            |:new: *Ikke tatt* (2)
            |• *A* – <${lenke(ukjentSubtype)}|09.12 kl. 09:00> – 2 dager
            |• *C* – <${lenke(ikkeTatt)}|09.12 kl. 08:00> – 2 dager
            |
            |:eyes: *Under arbeid* (1)
            |• *B* – <${lenke(underArbeid)}|11.12 kl. 06:30> – i dag – Per
            |
            |:bar_chart: *Per uke*
            |Uke 48: 2 inn · 0 løst · 0 eget spor · 2 åpne
            |Uke 49: 0 inn · 0 løst · 0 eget spor · 0 åpne
            |Uke 50: 5 inn · 1 løst · 1 eget spor · 3 åpne
            """.trimMargin(),
            oversikt,
        )
    }

    @Test
    fun `innholdet i meldingen havner aldri i oversikten`() {
        val innhold = "A - Det haster. Falskt org.nr. 999999999 og falsk aktørId 9999999999999 stopper i Speil"
        val innmelding =
            melding(LocalDateTime.of(2026, 12, 10, 8, 0), "eyes" to "U1") +
                mapOf(
                    "text" to innhold,
                    "blocks" to listOf(mapOf("type" to "section", "text" to mapOf("type" to "mrkdwn", "text" to innhold))),
                    "files" to listOf(mapOf("name" to "999999999.png")),
                )

        val oversikt = oversikt(innmelding).lag(nå)

        assertFalse("999999999" in oversikt)
        assertFalse("9999999999999" in oversikt)
        assertFalse("Det haster" in oversikt)
        assertTrue("*A*" in oversikt)
    }

    @Test
    fun `leser hastegraden bare fra valget i nedtrekkslista`() {
        assertEquals(Hastegrad.A, Hastegrad.fraTekst("Hastegrad: A - Det haster veldig <!subteam^S123>"))
        assertEquals(Hastegrad.B, Hastegrad.fraTekst("*B - en ny tekst etter bindestreken*"))
        assertEquals(Hastegrad.C, Hastegrad.fraTekst("Org.nr. A-ordningen\nC - Ønsker svar i løpet av uka"))
        assertNull(Hastegrad.fraTekst("Saken gjelder A-ordningen og fane B"))
        assertNull(Hastegrad.fraTekst("DATA - noe annet"))
    }

    private fun oversikt(vararg meldinger: Map<String, Any?>) =
        Innmeldingsoversikt(
            kilde =
                object : Innmeldingskilde {
                    override fun hentInnmeldinger(fra: Instant) =
                        tolkHistorikk(json.writeValueAsBytes(mapOf("ok" to true, "messages" to meldinger.toList())).inputStream())
                            .messages
                            .tilInnmeldinger()

                    override fun permalenke(innmelding: Innmelding) = "https://slack.test/p${innmelding.ts}"

                    override fun navn(brukerId: String) = mapOf("U1" to "Kari", "U2" to "Per").getValue(brukerId)
                },
            startdato = startdato,
        )

    private fun lenke(melding: Map<String, Any?>) = "https://slack.test/p${melding["ts"]}"

    private fun melding(
        tidspunkt: LocalDateTime,
        vararg reaksjoner: Pair<String, String>,
    ): Map<String, Any?> =
        mapOf(
            "type" to "message",
            "ts" to "${tidspunkt.atZone(sone).toEpochSecond()}.000100",
            "bot_id" to "B0789",
            "reactions" to reaksjoner.map { (emoji, bruker) -> mapOf("name" to emoji, "users" to listOf(bruker), "count" to 1) },
        )

    private val json = jacksonMapperBuilder().build()
}
