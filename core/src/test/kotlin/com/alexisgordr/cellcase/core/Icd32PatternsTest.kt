package com.alexisgordr.cellcase.core

import com.alexisgordr.cellcase.core.analysis.CaseAnalysis
import com.alexisgordr.cellcase.core.analysis.CaseAnalyzer
import com.alexisgordr.cellcase.core.analysis.EPISODE_RULES_VERSION
import com.alexisgordr.cellcase.core.analysis.PatternKind
import com.alexisgordr.cellcase.core.analysis.ReasonParser
import com.alexisgordr.cellcase.core.analysis.SpoofingRelevance
import com.alexisgordr.cellcase.core.backup.IcdBackupReader
import com.alexisgordr.cellcase.core.i18n.Language
import com.alexisgordr.cellcase.core.i18n.Messages
import com.alexisgordr.cellcase.core.importing.ExportKind
import com.alexisgordr.cellcase.core.importing.ImportPipeline
import com.alexisgordr.cellcase.core.importing.ImportResult
import com.alexisgordr.cellcase.core.report.Block
import com.alexisgordr.cellcase.core.report.CaseInfo
import com.alexisgordr.cellcase.core.report.DataOrigin
import com.alexisgordr.cellcase.core.report.ReportBuilder
import com.alexisgordr.cellcase.core.report.ReportMode
import com.alexisgordr.cellcase.core.report.ReportOptions
import com.alexisgordr.cellcase.core.report.TextContext
import com.alexisgordr.cellcase.core.report.reportTexts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.time.Instant

/**
 * CellCase 1.0.0 (`episodes/8`): los dos motivos más frecuentes de ICdetector 3.x dejan de ser «otro aviso», y el informe
 * conserva la copia de seguridad aunque reciba solo sus partes, que es lo que le pasa la app.
 */
class Icd32PatternsTest {
    private val trustArfcn = "[sub-umbral] Cambio en identidad celular consolidada (ARFCN)"
    private val distance = "Celda detectada a distancia anómala (> 25000m) | Cambio en identidad celular consolidada (GEOMETRY)"

    private fun import(bytes: ByteArray, name: String = "h.csv"): ImportResult = ImportPipeline.process(bytes, name, name, TestSupport.MADRID)
    private fun analyze(vararg r: ImportResult) = CaseAnalyzer.analyze(r.toList(), TestSupport.MADRID, null)
    private fun m(lang: Language, k: String, vararg args: Any) = Messages.format(lang, k, args.toList())

    /** El informe como lo genera la app: con los resultados del análisis (cada copia ya sustituida por sus partes). */
    private fun text(lang: Language, a: CaseAnalysis, mode: ReportMode = ReportMode.FULL, results: List<ImportResult> = a.results): String {
        val ctx = TextContext(CaseInfo("x", "1.0", Instant.EPOCH, "Sintético", TestSupport.MADRID, DataOrigin.SYNTHETIC, null, null), results,
            ReportOptions(generatedAt = Instant.EPOCH, appVersion = "t", mode = mode))
        val builder = ReportBuilder(reportTexts(lang))
        builder.writePdf(ctx, a, ByteArrayOutputStream())
        return builder.build(ctx, a).blocks.joinToString("\n") { b ->
            when (b) { is Block.Heading -> b.text; is Block.Paragraph -> b.text; is Block.KeyValues -> b.rows.joinToString { "${it.first}: ${it.second}" }
                is Block.Labeled -> b.label + ": " + b.items.joinToString(); is Block.Bullets -> b.items.joinToString("\n"); is Block.Callout -> b.title + ": " + b.text
                is Block.Table -> (b.caption ?: "") + "\n" + b.rows.joinToString("\n") { it.joinToString(" | ") }; else -> "" } }
    }

    /** Tres días con un aviso de confianza local sub-umbral y una alarma de distancia el último. */
    private val history: ByteArray by lazy {
        val rows = ArrayList<String>()
        for (day in 10..12) for (h in 8..20) {
            val reason = when { h == 9 -> trustArfcn; day == 12 && h == 15 -> distance; else -> "OK" }
            val score = when (reason) { "OK" -> "100"; trustArfcn -> "90"; else -> "35" }
            rows += TestSupport.row("2026-11-$day ${"%02d".format(h)}:00:00", mapOf("FailedHeuristics" to reason, "SecurityScore" to score))
        }
        TestSupport.csv(*rows.toTypedArray()).toByteArray()
    }

    // ── 1. Clasificación de los motivos ──

    @Test fun episodeRulesVersion() = assertEquals("episodes/8", EPISODE_RULES_VERSION)

    @Test fun localTrustReasonsHaveTheirOwnKindWhateverTheField() {
        for (f in listOf("ARFCN", "PCI", "GEOMETRY", "PCI, ARFCN"))
            assertEquals(f, listOf(PatternKind.LOCAL_TRUST), ReasonParser.parse("Cambio en identidad celular consolidada ($f)").map { it.kind })
        assertEquals(listOf(PatternKind.LOCAL_TRUST), ReasonParser.parse(trustArfcn).map { it.kind })
    }

    @Test fun anomalousDistanceIsGeography() {
        assertEquals(listOf(PatternKind.GEOGRAPHY, PatternKind.LOCAL_TRUST), ReasonParser.parse(distance).map { it.kind })
        assertEquals(listOf(PatternKind.GEOGRAPHY), ReasonParser.parse("Celda detectada a distancia anómala (> 5000m)").map { it.kind })
    }

    @Test fun theOtherReasonsKeepTheirKind() {
        val expected = mapOf(
            "Downgrade de banda forzado (1805MHz→791MHz, B3→B20)" to PatternKind.BAND_CHANGE,
            "Identidad RF inestable / posible clon" to PatternKind.RF_IDENTITY,
            "Potencia anómala vs historial (+22dB)" to PatternKind.POWER_DEVIATION,
            "Salto potencia (>35dB)" to PatternKind.POWER_DEVIATION,
            "Efecto Ping-Pong (Cambios rápidos en parado)" to PatternKind.TRANSITION,
            "Celda aislada" to PatternKind.ISOLATED_CELL,
            "Inconsistencia MCC: servidora 001 es un código de pruebas o no asignado (SIM 226)" to PatternKind.NETWORK_IDENTITY,
            "Desviación TAC" to PatternKind.TAC_DEVIATION,
            "Un motivo que nadie conoce" to PatternKind.OTHER)
        for ((text, kind) in expected) assertEquals(text, listOf(kind), ReasonParser.parse(text).map { it.kind })
    }

    // ── 2. Episodios, valoración e informe ──

    @Test fun episodesAreNamedAndNoneIsOther() {
        val a = analyze(import(history))
        val kinds = a.episodes.episodes.map { it.mainPattern }
        assertTrue(kinds.isNotEmpty())
        assertFalse(PatternKind.OTHER in kinds)
        assertEquals(setOf(PatternKind.LOCAL_TRUST, PatternKind.GEOGRAPHY), kinds.toSet())
    }

    @Test fun relevanceIsTheOneTheseReasonsAlreadyHad() {
        // Como «otro aviso»: sub-umbral sin indicios; con alarma, necesita más datos. El nombre no cambia la valoración.
        val a = analyze(import(history))
        val byKind = a.episodes.episodes.groupBy { it.mainPattern }
        assertTrue(byKind.getValue(PatternKind.LOCAL_TRUST).all { it.relevance.relevance == SpoofingRelevance.NO_INDICATION })
        assertTrue(byKind.getValue(PatternKind.GEOGRAPHY).all { it.relevance.relevance == SpoofingRelevance.NEEDS_MORE_DATA && it.hasAlarm })
        assertEquals(SpoofingRelevance.NEEDS_MORE_DATA, a.assessment.overall)
    }

    @Test fun bothReportsNameThePatternsAndExplainThemInBothLanguages() {
        val a = analyze(import(history))
        for (lang in Language.values()) {
            val full = text(lang, a); val plain = text(lang, a, ReportMode.EXPLAINED)
            assertTrue("$lang", full.contains(m(lang, "report.patternLabel.cambio_en_celda_conocida")))
            assertTrue("$lang", full.contains(m(lang, "report.patternLabel.coherencia_geografica")))
            assertFalse("$lang", full.contains(m(lang, "report.patternLabel.otro_motivo_de_icdetector")))
            assertTrue("$lang", plain.contains(m(lang, "report.layTitle.una_celda_conocida_cambio")))
            assertTrue("$lang", plain.contains(m(lang, "report.layTitle.celda_vista_en_lugares_poco")))
            assertFalse("$lang", plain.contains(m(lang, "report.layTitle.otro_aviso_de_icdetector")))
            for (k in listOf("lectura_mezclada_tras_cambio", "celda_conocida_se_vigila_porque", "una_posicion_gps_erronea", "celda_de_mucho_alcance", "posicion_se_vigila_porque"))
                assertTrue("$lang $k", plain.contains(m(lang, "report.layExplanations.$k")))
            assertFalse("$lang: sin claves sin traducir", Regex("report\\.lay\\w+\\.\\w").containsMatchIn(plain + full))
        }
        // El original de ICdetector se sigue citando tal cual en el informe técnico
        assertTrue(text(Language.ES, a).contains("Cambio en identidad celular consolidada (ARFCN)"))
    }

    // ── 2b. Etiquetas cortas de la figura del informe explicado ──

    private val shortKeys = listOf("paso_a_2g_3g", "cambios_de_frecuencia", "identificador_de_radio", "senal_inusual", "celda_conocida", "celda_nueva",
        "caso_guardado", "zona_de_red", "distancia_a_la_celda", "cambio_de_celda", "celda_sin_vecinas", "operador", "frecuencia_o_vecinas", "cifrado",
        "posicion_de_la_celda", "retrasos_y_senal", "otro_aviso")

    @Test fun everyShortLabelExistsInBothLanguagesAndFitsTheFigure() {
        assertEquals(22, com.alexisgordr.cellcase.core.report.LAY_SHORT_MAX)
        for (lang in Language.values()) for (k in shortKeys) {
            assertTrue("$lang $k", Messages.has(lang, "report.layShort.$k"))
            val v = m(lang, "report.layShort.$k")
            assertTrue("$lang $k: «$v» tiene ${v.length} caracteres", v.isNotBlank() && v.length <= com.alexisgordr.cellcase.core.report.LAY_SHORT_MAX)
        }
    }

    /** Las líneas de la figura «Cuándo ocurrió cada observación» del informe explicado. */
    private fun lanes(lang: Language, a: CaseAnalysis): List<String> {
        val ctx = TextContext(CaseInfo("x", "1.0", Instant.EPOCH, "Sintético", TestSupport.MADRID, DataOrigin.SYNTHETIC, null, null), a.results,
            ReportOptions(generatedAt = Instant.EPOCH, appVersion = "t", mode = ReportMode.EXPLAINED))
        return ReportBuilder(reportTexts(lang)).build(ctx, a).blocks.filterIsInstance<Block.Timeline>().flatMap { it.lanes }
    }

    @Test fun theFigureShowsWholeLabelsNotTitlesCutShort() {
        // Un aviso de cada tipo que antes salía cortado, en celdas y días distintos
        val reasons = listOf("[sub-umbral] Celda aislada", "[sub-umbral] Efecto Ping-Pong (Cambios rápidos en parado)", distance, "[sub-umbral] Desviación TAC",
            "[sub-umbral] Un motivo que nadie conoce", trustArfcn)
        val rows = ArrayList<String>()
        reasons.forEachIndexed { i, reason ->
            val day = 10 + i
            for (h in 8..12) rows += TestSupport.row("2026-11-$day ${"%02d".format(h)}:00:00", mapOf("CID" to "${1000001 + i}", "PCI" to "${101 + i}",
                "FailedHeuristics" to if (h == 10) reason else "OK", "SecurityScore" to if (h == 10) "80" else "100"))
        }
        val a = analyze(import(TestSupport.csv(*rows.toTypedArray()).toByteArray()))
        for (lang in Language.values()) {
            val l = lanes(lang, a)
            assertTrue("$lang: hay figura", l.isNotEmpty())
            val labels = l.map { it.substringAfter(". ") }
            assertTrue("$lang $l", labels.all { it.length <= com.alexisgordr.cellcase.core.report.LAY_SHORT_MAX })
            // Cada etiqueta es una de las del catálogo, entera
            val catalogue = shortKeys.map { m(lang, "report.layShort.$it") }.toSet() + m(lang, "report.patternLabel.servicio_degradado")
            assertTrue("$lang $labels", labels.all { it in catalogue })
            for (k in listOf("celda_sin_vecinas", "cambio_de_celda", "posicion_de_la_celda", "zona_de_red", "otro_aviso", "celda_conocida"))
                assertTrue("$lang $k en $labels", m(lang, "report.layShort.$k") in labels)
            assertTrue(l.all { Regex("^\\d+\\. ").containsMatchIn(it) })
        }
    }

    // ── 3. La copia de seguridad en el informe que genera la app ──

    private val backupFile = TestSupport.sample("icd32/SYNTHETIC_icd32.icdbackup")
    private fun backup() = IcdBackupReader.read(backupFile, "copia.icdbackup", "c", TestSupport.MADRID, tempDir = Files.createTempDirectory("b").toFile())

    @Test fun analysisKeepsTheWholeBackupNextToItsParts() {
        val r = backup(); val a = analyze(r)
        assertEquals(listOf(r), a.backups)
        assertTrue(a.results.none { it.kind == ExportKind.BACKUP })
        assertTrue(analyze(import(history)).backups.isEmpty())
    }

    @Test fun reportBuiltFromTheAnalysisResultsShowsTheBackupItsHashAndItsNotices() {
        val r = backup(); val a = analyze(r)
        for (lang in Language.values()) {
            val t = text(lang, a)                                   // results = a.results: solo las partes, como en la app
            assertTrue("$lang: bloque de la copia", t.contains(m(lang, "backup.report.title")))
            assertTrue("$lang: lecturas de radio", t.contains(m(lang, "backup.report.rf_settled")))
            assertTrue("$lang: SHA-256 del archivo original", t.contains(r.sha256))
            assertTrue("$lang: aviso de lecturas sin asentar", t.contains(m(lang, "import.backup.rf_unsettled", 8, 1139)))
            assertTrue("$lang: versión del lector", t.contains("backup-icd/1.3.0"))
            // La copia figura una vez, delante de sus partes
            val table = t.substringAfter(m(lang, "report.sourcesAndQuality.archivos_aportados"))
            assertTrue(table.indexOf("copia.icdbackup |") in 0 until table.indexOf("copia.icdbackup › history.csv"))
        }
    }

    @Test fun reportIsTheSameWhetherItGetsTheBackupOrOnlyItsParts() {
        val r = backup(); val a = analyze(r)
        for (lang in Language.values()) for (mode in ReportMode.values())
            assertEquals("$lang $mode", text(lang, a, mode, listOf(r)).lines().filterNot { it.contains("archivo") || it.contains(" file") },
                text(lang, a, mode, a.results).lines().filterNot { it.contains("archivo") || it.contains(" file") })
    }

    @Test fun aCaseWithoutBackupsListsItsFilesAsBefore() {
        val h = import(history); val a = analyze(h)
        val t = text(Language.ES, a)
        assertFalse(t.contains(m(Language.ES, "backup.report.title")))
        assertEquals(1, Regex(Regex.escape("h.csv | ")).findAll(t.substringAfter(m(Language.ES, "report.sourcesAndQuality.archivos_aportados")).substringBefore("\n\n")).count())
    }
}
