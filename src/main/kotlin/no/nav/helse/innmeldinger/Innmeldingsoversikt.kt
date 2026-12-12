package no.nav.helse.innmeldinger

import org.slf4j.LoggerFactory
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.time.temporal.TemporalAdjusters
import java.time.temporal.WeekFields

interface Innmeldingskilde {
    fun hentInnmeldinger(fra: Instant): List<Innmelding>

    fun permalenke(innmelding: Innmelding): String

    fun navn(brukerId: String): String
}

/**
 * Lager den daglige oversikten over innmeldinger. Ut går bare permalenker, tidspunkter,
 * hastegrad, tall og navnet på den som har tatt en sak – aldri meldingstekst.
 * Innenfor hver gruppe kommer A før B og B før C. Saker uten hastegrad vises med «?» til slutt.
 */
class Innmeldingsoversikt(
    private val kilde: Innmeldingskilde,
    private val startdato: LocalDate,
    private val dagerFørLiggetLenge: Long = 14,
    private val ukerIStatistikk: Long = 8,
) {
    private val logger = LoggerFactory.getLogger("red-team-innmeldinger")

    fun lag(nå: Instant): String {
        val idag = nå.dato
        val fra = startdato.atStartOfDay(oslo).toInstant()
        val innmeldinger =
            kilde
                .hentInnmeldinger(fra)
                .filter { it.tidspunkt >= fra }
                .sortedBy { it.tidspunkt }
        val åpne = innmeldinger.filter { it.status.åpen }
        logger.debug("Lager oversikt over innmeldinger: ${innmeldinger.size} totalt, ${åpne.size} åpne")

        val (liggetLenge, nyere) = åpne.partition { alder(it, idag) > dagerFørLiggetLenge }
        return buildString {
            appendLine("*Innmeldinger fra saksbehandlerne* (fra og med ${startdato.format(datoformat)})")
            if (åpne.isEmpty()) {
                appendLine()
                appendLine("Ingen åpne saker :tada:")
            }
            seksjon(":hourglass: *Over $dagerFørLiggetLenge dager*", liggetLenge, idag, visStatus = true)
            seksjon(":new: *Ikke tatt*", nyere.filter { it.status == Status.IKKE_TATT }, idag, visStatus = false)
            seksjon(":eyes: *Under arbeid*", nyere.filter { it.status == Status.UNDER_ARBEID }, idag, visStatus = false)
            appendLine()
            appendLine(":bar_chart: *Per uke*")
            ukestatistikk(innmeldinger, idag).forEach { appendLine(it) }
        }.trimEnd()
    }

    private fun StringBuilder.seksjon(
        overskrift: String,
        innmeldinger: List<Innmelding>,
        idag: LocalDate,
        visStatus: Boolean,
    ) {
        if (innmeldinger.isEmpty()) return
        appendLine()
        appendLine("$overskrift (${innmeldinger.size})")
        innmeldinger
            .sortedWith(compareBy(nullsLast()) { it: Innmelding -> it.hastegrad }.thenBy { it.tidspunkt })
            .forEach { appendLine(linje(it, idag, visStatus)) }
    }

    private fun linje(
        innmelding: Innmelding,
        idag: LocalDate,
        visStatus: Boolean,
    ): String {
        val deler =
            buildList {
                add("*${innmelding.hastegrad ?: "?"}*")
                add("<${kilde.permalenke(innmelding)}|${innmelding.tidspunkt.atZone(oslo).format(tidspunktformat)}>")
                add(alderTekst(alder(innmelding, idag)))
                if (visStatus) add(if (innmelding.status == Status.UNDER_ARBEID) "under arbeid" else "ikke tatt")
                if (innmelding.status == Status.UNDER_ARBEID) {
                    innmelding.tattAv
                        .takeIf { it.isNotEmpty() }
                        ?.let { brukere -> add(brukere.joinToString { escape(kilde.navn(it)) }) }
                }
            }
        return "• " + deler.joinToString(" – ")
    }

    private fun ukestatistikk(
        innmeldinger: List<Innmelding>,
        idag: LocalDate,
    ): List<String> {
        val denneUka = idag.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
        val førsteUke =
            maxOf(
                startdato.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)),
                denneUka.minusWeeks(ukerIStatistikk - 1),
            )
        val perUke = innmeldinger.groupBy { it.tidspunkt.dato.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)) }
        return generateSequence(førsteUke) { it.plusWeeks(1) }
            .takeWhile { !it.isAfter(denneUka) }
            .map { mandag ->
                val uka = perUke[mandag].orEmpty()
                val uke = mandag.get(WeekFields.ISO.weekOfWeekBasedYear())
                "Uke $uke: ${uka.size} inn · ${uka.count { it.status == Status.LØST }} løst · " +
                    "${uka.count { it.status == Status.EGET_SPOR }} eget spor · ${uka.count { it.status.åpen }} åpne"
            }.toList()
    }

    private fun alder(
        innmelding: Innmelding,
        idag: LocalDate,
    ) = ChronoUnit.DAYS.between(innmelding.tidspunkt.dato, idag)

    private fun alderTekst(dager: Long) =
        when (dager) {
            0L -> "i dag"
            1L -> "1 dag"
            else -> "$dager dager"
        }

    private fun escape(tekst: String) = tekst.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")

    private companion object {
        val oslo: ZoneId = ZoneId.of("Europe/Oslo")
        val Instant.dato: LocalDate get() = atZone(oslo).toLocalDate()
        val datoformat: DateTimeFormatter = DateTimeFormatter.ofPattern("dd.MM.yyyy")
        val tidspunktformat: DateTimeFormatter = DateTimeFormatter.ofPattern("dd.MM 'kl.' HH:mm")
    }
}
