package com.alexisgordr.cellcase.core

import com.alexisgordr.cellcase.core.analysis.Abstention
import com.alexisgordr.cellcase.core.analysis.AbstentionKind
import com.alexisgordr.cellcase.core.analysis.CaseAnalysis
import com.alexisgordr.cellcase.core.analysis.CaseAnalyzer
import com.alexisgordr.cellcase.core.analysis.DatasetCuts
import com.alexisgordr.cellcase.core.analysis.NotEvaluated
import com.alexisgordr.cellcase.core.analysis.RULESET_VERSION
import com.alexisgordr.cellcase.core.analysis.VersionSplit
import com.alexisgordr.cellcase.core.i18n.Language
import com.alexisgordr.cellcase.core.i18n.Messages
import com.alexisgordr.cellcase.core.i18n.ReasonGlossary
import com.alexisgordr.cellcase.core.importing.ImportPipeline
import com.alexisgordr.cellcase.core.importing.ImportResult
import com.alexisgordr.cellcase.core.importing.READERS_VERSION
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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.time.Instant

/**
 * ICdetector 3.1.8 y 3.2.0 en el análisis y el informe (CellCase 1.0, `cellcase-rules/4`): motivos nuevos de las reglas
 * no evaluadas, el motivo de H3 con una red de pruebas y los cortes de dataset de 3.1.8 y 3.2.0.
 */
class Icd32RulesTest {
    private val csv32 = TestSupport.sample("icd32/SYNTHETIC_icd32_history.csv")
    private val csv31 = TestSupport.sample("icd31/SYNTHETIC_icd31_history.csv")

    private fun import(bytes: ByteArray, name: String = "h.csv"): ImportResult = ImportPipeline.process(bytes, name, name, TestSupport.MADRID)
    private fun analyze(vararg r: ImportResult) = CaseAnalyzer.analyze(r.toList(), TestSupport.MADRID, null)
    private val a32 by lazy { analyze(import(csv32.readBytes(), csv32.name)) }
    private val a31 by lazy { analyze(import(csv31.readBytes(), csv31.name)) }

    private fun text(lang: Language, a: CaseAnalysis, mode: ReportMode = ReportMode.FULL): String {
        val ctx = TextContext(CaseInfo("x", "3.2", Instant.EPOCH, "Sintético", TestSupport.MADRID, DataOrigin.SYNTHETIC, null, null), a.results,
            ReportOptions(generatedAt = Instant.EPOCH, appVersion = "t", mode = mode))
        val builder = ReportBuilder(reportTexts(lang))
        builder.writePdf(ctx, a, ByteArrayOutputStream())       // el PDF se genera sin fallar con los textos nuevos
        return builder.build(ctx, a).blocks.joinToString("\n") { b ->
            when (b) { is Block.Heading -> b.text; is Block.Paragraph -> b.text; is Block.KeyValues -> b.rows.joinToString { "${it.first}: ${it.second}" }
                is Block.Labeled -> b.label + ": " + b.items.joinToString(); is Block.Bullets -> b.items.joinToString("\n"); is Block.Callout -> b.title + ": " + b.text
                is Block.Table -> (b.caption ?: "") + "\n" + b.rows.joinToString("\n") { it.joinToString(" | ") }; else -> "" } }
    }
    private fun m(lang: Language, k: String, vararg args: Any) = Messages.format(lang, k, args.toList())

    // ── 1. Versiones ──

    @Test fun rulesAndReadersVersionsOfCellCase10() {
        assertEquals("cellcase-rules/4", RULESET_VERSION)
        assertEquals("readers/2.5.0", READERS_VERSION)
    }

    // ── 2. Motivos de las reglas no evaluadas ──

    @Test fun everyAbstentionCodeOfIcdetector320IsKnownAndHasATextInBothLanguages() {
        // HeuristicReport y MccAbstention de ICdetector v3.2.0
        val codes = listOf("csg", "roaming", "frontera", "sin_sim", "sin_servicestate", "sin_mcc_servidora", "fix_viejo", "fix_impreciso",
            "handover_sin_asentar", "rf_sin_asentar", "fix_sin_confirmar", "ta_gsm", "ta_stub", "ta_sin_verificar", "sin_vecinas_modem",
            "vecinas_sin_verificar", "agregacion", "emparejamiento_modem", "retirada", "sombra")
        for (c in codes) {
            assertTrue(c, c in NotEvaluated.KNOWN_REASONS)
            for (lang in Language.values()) assertTrue("$lang $c", Messages.has(lang, "noteval.reason.$c"))
        }
        assertEquals(codes.toSet(), NotEvaluated.KNOWN_REASONS)
    }

    @Test fun newReasonsAreMissingDataNotRetiredOrShadow() {
        val parts = NotEvaluated.parse("H9;H11(fix_sin_confirmar);H12(retirada);H13(handover_sin_asentar);H14(rf_sin_asentar);H15(agregacion);H1(sin_vecinas_modem);H17(sombra)")!!
        val kinds = parts.associate { it.code to it.kind }
        for (c in listOf("H11(fix_sin_confirmar)", "H13(handover_sin_asentar)", "H14(rf_sin_asentar)", "H15(agregacion)", "H1(sin_vecinas_modem)"))
            assertEquals(c, AbstentionKind.DATA, kinds.getValue(c))
        assertEquals(AbstentionKind.RETIRED, kinds.getValue("H12(retirada)")); assertEquals(AbstentionKind.SHADOW, kinds.getValue("H17(sombra)"))
    }

    @Test fun reportExplainsTheNewReasonsOfTheSyntheticHistory() {
        val coverage = a32.historyAnalysis!!.ruleCoverage!!
        val seen = coverage.byRule.map { it.abstention.code }.toSet()
        for (c in listOf("H13(handover_sin_asentar)", "H14(handover_sin_asentar)", "H15(handover_sin_asentar)", "H13(rf_sin_asentar)", "H11(fix_sin_confirmar)"))
            assertTrue(c, c in seen)
        for (lang in Language.values()) {
            val t = text(lang, a32)
            for (c in listOf("handover_sin_asentar", "rf_sin_asentar", "fix_sin_confirmar")) {
                val line = m(lang, "noteval.reason.$c")
                assertTrue("$lang $c", t.contains(line))
                assertTrue("$lang $c: el código original va entre paréntesis", t.contains("$line (H"))
            }
            // Ningún motivo de la muestra queda sin texto (solo el código)
            for (r in coverage.byRule) if (r.abstention.reason != null)
                assertTrue("$lang ${r.abstention.code}", t.contains(m(lang, "noteval.reason.${r.abstention.reason}")))
        }
        val es = reportTexts(Language.ES)
        assertTrue(es.abstentionReason(Abstention("H13", "handover_sin_asentar")).startsWith("primera lectura tras un cambio de celda"))
        assertEquals("H13(motivo_futuro)", es.abstentionReason(Abstention("H13", "motivo_futuro")))     // uno desconocido sigue saliendo tal cual
    }

    // ── 3. Motivo de H3 con una red de pruebas (3.2.0) ──

    @Test fun h3TestNetworkReasonIsTranslatedKeepingItsCodes() {
        assertEquals("MCC inconsistency: serving 001 is a test or unassigned code (SIM 226)",
            ReasonGlossary.english("Inconsistencia MCC: servidora 001 es un código de pruebas o no asignado (SIM 226)"))
        assertEquals("[sub-threshold] MCC inconsistency: serving 999 is a test or unassigned code (SIM 214)",
            ReasonGlossary.english("[sub-umbral] Inconsistencia MCC: servidora 999 es un código de pruebas o no asignado (SIM 214)"))
        assertEquals("MCC inconsistency", ReasonGlossary.english("Inconsistencia MCC"))            // el de siempre no cambia
    }

    // ── 4. Cortes de dataset de 3.1.8 y 3.2.0 ──

    @Test fun laterCutsAre318And320InOrderWithTheirFields() {
        assertEquals(listOf("3.1.8", "3.2.0"), DatasetCuts.LATER.map { it.version })
        assertEquals(listOf("3_1_8", "3_2_0"), DatasetCuts.LATER.map { it.key })
        for (f in listOf("H1", "H15", "SecurityScore")) assertTrue(f in DatasetCuts.ICD_3_1_8)
        for (f in listOf("H3", "H11", "H13", "H14", "H15", "SecurityScore", "AnomalyConfidence", "ChurnMotion", "COORDINATES", "LOCAL_CELL_TRUST"))
            assertTrue(f, f in DatasetCuts.ICD_3_2_0)
        for (cut in DatasetCuts.LATER) for (lang in Language.values()) {
            assertTrue(Messages.has(lang, "dataset_cut.${cut.key}.title")); assertTrue(Messages.has(lang, "dataset_cut.${cut.key}.text"))
        }
    }

    @Test fun historyOf320IsSplitAtBothLaterCuts() {
        val obs = a32.history!!.import.observations
        val cuts = a32.historyAnalysis!!.laterCuts
        assertEquals(listOf("3.1.8", "3.2.0"), cuts.map { it.cut.version })
        // La muestra no tiene filas de 3.1.8: los dos cortes separan las mismas 49 filas de 3.2.0
        val of320 = obs.count { it.appVersion?.startsWith("3.2.0") == true }
        assertEquals(49, of320)
        for (s in cuts) {
            assertTrue(s.mixed); assertEquals(of320, s.rowsFrom); assertEquals(obs.size - of320, s.rowsBefore)
            assertTrue(s.lastBefore!! < s.firstFrom!!)
        }
    }

    @Test fun aRowWithoutAppVersionOrFromAnOlderVersionIsBeforeTheCut() {
        val cut = DatasetCuts.LATER.last()
        val obs = a32.history!!.import.observations
        val s = VersionSplit.of(cut, obs)
        assertEquals(obs.count { it.appVersion == null || !it.appVersion!!.startsWith("3.2") }, s.rowsBefore)
        assertFalse(VersionSplit.of(cut, obs.filter { it.appVersion?.startsWith("3.2.0") == true }).mixed)      // solo 3.2.0: sin corte
        assertFalse(VersionSplit.of(cut, emptyList()).mixed)
        // 3.2.1 y 3.3.0 cuentan como «3.2.0 o posterior»; 3.1.9 no
        fun from(v: String) = com.alexisgordr.cellcase.core.importing.IcdVersion.atLeast(v, cut.major, cut.minor, cut.patch)
        assertTrue(from("3.2.0+7ed48c7")); assertTrue(from("3.2.1")); assertTrue(from("3.3.0")); assertTrue(from("4.0.0"))
        assertFalse(from("3.1.9")); assertFalse(from("3.1.8+fb8f175")); assertFalse(from(""))
    }

    @Test fun reportWarnsAboutThe320CutOnlyInTheFullReportAndOnlyWhenTheHistoryCrossesIt() {
        for (lang in Language.values()) {
            val t = text(lang, a32)
            val title = m(lang, "dataset_cut.3_2_0.title")
            assertTrue("$lang", t.contains(title))
            val body = t.substringAfter(title).substringBefore("\n")
            for (f in listOf("H3", "H11", "H13", "H14", "H15", "ChurnMotion", "SecurityScore", "AnomalyConfidence", m(lang, "dataset_cut.field.COORDINATES"),
                m(lang, "dataset_cut.local_cell_trust"))) assertTrue("$lang $f", body.contains(f))
            assertTrue("$lang filas", body.contains("49"))
            assertFalse("$lang: sin claves sin traducir", Regex("dataset_cut\\.\\w").containsMatchIn(t))
            assertFalse(text(lang, a32, ReportMode.EXPLAINED).contains(title))
        }
        // Un historial de 3.1.0 no cruza ninguno de los dos cortes nuevos
        assertTrue(a31.historyAnalysis!!.laterCuts.none { it.mixed })
        val t31 = text(Language.ES, a31)
        assertFalse(t31.contains(m(Language.ES, "dataset_cut.3_2_0.title"))); assertFalse(t31.contains(m(Language.ES, "dataset_cut.3_1_8.title")))
        assertTrue(t31.contains(m(Language.ES, "dataset_cut.title")))                                  // el de 3.1.0 sigue saliendo
    }

    @Test fun the318CutHasItsOwnNoticeWhenTheHistoryHasRowsOf318() {
        // Las filas de 3.2.0 de la muestra, reetiquetadas como 3.1.8: cruzan el corte de 3.1.8 y no el de 3.2.0
        val relabelled = String(csv32.readBytes()).replace("3.2.0+7ed48c7", "3.1.8+fb8f175").toByteArray()
        val a = analyze(import(relabelled))
        val cuts = a.historyAnalysis!!.laterCuts.associateBy { it.cut.version }
        assertTrue(cuts.getValue("3.1.8").mixed); assertFalse(cuts.getValue("3.2.0").mixed)
        val t = text(Language.EN, a)
        assertTrue(t.contains(m(Language.EN, "dataset_cut.3_1_8.title"))); assertFalse(t.contains(m(Language.EN, "dataset_cut.3_2_0.title")))
        assertTrue(t.substringAfter(m(Language.EN, "dataset_cut.3_1_8.title")).substringBefore("\n").contains(m(Language.EN, "dataset_cut.field.ALARMS")))
    }

    @Test fun theCutsDoNotChangeEpisodesOrPriorities() {
        // Las mismas filas etiquetadas todas como 3.1.0 (sin cortes posteriores) dan los mismos episodios y prioridades
        val same = String(csv32.readBytes()).replace("3.2.0+7ed48c7", "3.1.0+90627b7").toByteArray()
        val without = analyze(import(same))
        assertTrue(without.historyAnalysis!!.laterCuts.none { it.mixed })
        assertNotNull(a32.episodes)
        assertEquals(without.episodes.episodes.map { listOf(it.start, it.mainPattern, it.priority) }, a32.episodes.episodes.map { listOf(it.start, it.mainPattern, it.priority) })
        assertEquals(without.assessment, a32.assessment)
    }
}
