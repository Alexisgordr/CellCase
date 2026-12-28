package com.alexisgordr.cellcase.core

import com.alexisgordr.cellcase.core.analysis.CaseAnalyzer
import com.alexisgordr.cellcase.core.importing.EntryRole
import com.alexisgordr.cellcase.core.importing.ExportKind
import com.alexisgordr.cellcase.core.importing.Hashing
import com.alexisgordr.cellcase.core.importing.ImportPipeline
import com.alexisgordr.cellcase.core.importing.ImportResult
import com.alexisgordr.cellcase.core.importing.ImportState
import com.alexisgordr.cellcase.core.importing.ImportedData
import com.alexisgordr.cellcase.core.importing.IntegrityStatus
import com.alexisgordr.cellcase.core.model.ForensicCaseData
import com.alexisgordr.cellcase.core.model.Severity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/**
 * Caso forense exportado por ICdetector 3.2.0 (`ForensicExporter`, #58): `terminal_en.log` y las columnas `reason_en`,
 * `data_quality_reason_en` (timeline.csv), `name_en` y `explanation_en` (heuristics.csv), todas al final y listadas en
 * SHA256SUMS.txt. El caso de 3.2.0 se construye aquí a partir del de 3.1.0 de las muestras, con el mismo formato.
 */
class Icd32ForensicTest {
    private val case31 = TestSupport.sample("icd31/SYNTHETIC_icd31_ICD-2026-10-28-0004.zip")

    private fun entries(): LinkedHashMap<String, ByteArray> = ZipFile(case31).use { z ->
        LinkedHashMap<String, ByteArray>().also { m -> z.entries().asSequence().forEach { e -> m[e.name] = z.getInputStream(e).readBytes() } }
    }

    private fun zip(e: Map<String, ByteArray>): ByteArray = ByteArrayOutputStream().also { bo ->
        ZipOutputStream(bo).use { z -> e.forEach { (n, b) -> z.putNextEntry(ZipEntry(n)); z.write(b); z.closeEntry() } }
    }.toByteArray()

    /** Añade columnas al final de un CSV de ICdetector (todos los campos entre comillas). */
    private fun withColumns(csv: ByteArray, header: String, value: (Int) -> String): ByteArray {
        val lines = String(csv).trimEnd('\n').split("\n")
        return (listOf(lines[0] + "," + header) + lines.drop(1).mapIndexed { i, l -> l + "," + value(i) }).joinToString("\n", postfix = "\n").toByteArray()
    }

    /** El caso de 3.1.0 tal como lo exportaría 3.2.0. [edit] puede tocar las entradas antes de calcular SHA256SUMS.txt. */
    private fun case32(sums: Boolean = true, edit: (LinkedHashMap<String, ByteArray>) -> Unit = {}): ByteArray {
        val e = entries()
        val out = LinkedHashMap<String, ByteArray>()
        for ((n, b) in e) when (n) {
            "SHA256SUMS.txt" -> {}
            "case.json" -> out[n] = String(b).replace("3.1.0+90627b7", "3.2.0+7ed48c7").toByteArray()
            "timeline.csv" -> out[n] = withColumns(b, "reason_en,data_quality_reason_en") { "\"[sub-threshold] Forced band downgrade (2620MHz→925MHz, B7→B8)\",\"\"" }
            "heuristics.csv" -> out[n] = withColumns(b, "name_en,explanation_en") { i -> if (i % 2 == 0) "\"Band\",\"B7→B8 with no change of base station\"" else "\"Latency + RF\",\"rule retired in 3.1.0\"" }
            "terminal.log" -> { out[n] = b; out["terminal_en.log"] = String(b).replace("ciclo", "cycle").toByteArray() }
            else -> out[n] = b
        }
        edit(out)
        if (sums) out["SHA256SUMS.txt"] = out.entries.joinToString("\n", postfix = "\n") { (n, b) -> "${Hashing.sha256Hex(b)}  $n" }.toByteArray()
        return zip(out)
    }

    /** Las cuatro columnas de 3.2.0 (otras tablas tienen columnas como `site_enforced`, que no son de estas). */
    private val newColumns = Regex("\\b(reason_en|data_quality_reason_en|name_en|explanation_en)\\b")

    private fun import(bytes: ByteArray, name: String = "SYNTHETIC_ICD-2026-10-28-0004.zip"): ImportResult = ImportPipeline.process(bytes, name, name, TestSupport.MADRID)
    private fun data(r: ImportResult): ForensicCaseData = (r.data as ImportedData.Forensic).data

    @Test fun caseOf320IsImportedAsAForensicCaseWithItsIntegrityVerified() {
        val r = import(case32())
        assertEquals(ImportState.IMPORTED, r.state); assertEquals(ExportKind.FORENSIC_CASE, r.kind)
        assertEquals(IntegrityStatus.VERIFIED, r.integrity!!.status)
        assertEquals("3.2.0+7ed48c7", data(r).meta.appVersion)
    }

    @Test fun theEnglishColumnsAndTheEnglishLogAreReadNotReportedAsUnknown() {
        val r = import(case32())
        // El caso de 3.1.0 ya trae columnas que CellCase no interpreta (otras tablas): las de 3.2.0 no se suman a ellas
        val before = import(case31.readBytes(), case31.name).issues.filter { it.code == "EXTRA_COLUMNS" }.map { it.text.toString() }
        assertEquals(before, r.issues.filter { it.code == "EXTRA_COLUMNS" }.map { it.text.toString() })
        assertTrue(r.issues.none { it.code == "EXTRA_COLUMNS" && newColumns.containsMatchIn(it.text.toString()) })
        assertTrue(r.issues.none { it.code == "ZIP_UNKNOWN_ENTRIES" })
        assertEquals(EntryRole.CONTEXT, r.entries.single { it.name == "terminal_en.log" }.role)
        val d = data(r)
        assertTrue(d.hasEnglishTexts)
        assertEquals(d.terminal.size, d.terminalEnglish.size)
        assertTrue(d.terminal.isNotEmpty() && d.terminal.zip(d.terminalEnglish).all { (es, en) -> en == es.replace("ciclo", "cycle") })
        assertTrue(d.samples.all { it.reasonEn == "[sub-threshold] Forced band downgrade (2620MHz→925MHz, B7→B8)" && it.dataQualityReasonEn == null })
        assertEquals(setOf("Band", "Latency + RF"), d.heuristics.mapNotNull { it.nameEn }.toSet())
        assertTrue(d.heuristics.all { it.explanationEn != null })
        val info = r.issues.single { it.code == "FORENSIC_ENGLISH" }
        assertEquals(Severity.INFO, info.severity)
    }

    @Test fun theOriginalSpanishTextIsStillTheData() {
        val a = data(import(case31.readBytes(), case31.name)); val b = data(import(case32()))
        assertEquals(a.samples.map { listOf(it.time, it.event, it.phase, it.score, it.reason, it.dataQualityReason, it.heuristics) },
            b.samples.map { listOf(it.time, it.event, it.phase, it.score, it.reason, it.dataQualityReason, it.heuristics) })
        assertEquals(a.heuristics.map { listOf(it.time, it.id, it.name, it.status, it.explanation) }, b.heuristics.map { listOf(it.time, it.id, it.name, it.status, it.explanation) })
        assertEquals(a.terminal, b.terminal); assertEquals(a.cells.size, b.cells.size)
    }

    @Test fun aCaseOf310HasNoEnglishTextsAndNoNotice() {
        val r = import(case31.readBytes(), case31.name)
        val d = data(r)
        assertFalse(d.hasEnglishTexts); assertTrue(d.terminalEnglish.isEmpty())
        assertTrue(d.samples.all { it.reasonEn == null }); assertTrue(d.heuristics.all { it.nameEn == null && it.explanationEn == null })
        assertTrue(r.issues.none { it.code == "FORENSIC_ENGLISH" || it.code == "TERMINAL_EN_LINES" })
    }

    @Test fun anEnglishLogWithADifferentNumberOfLinesIsFlagged() {
        val r = import(case32 { e -> e["terminal_en.log"] = (String(e.getValue("terminal_en.log")) + "one line too many\n").toByteArray() })
        assertEquals(ImportState.IMPORTED, r.state)
        val w = r.issues.single { it.code == "TERMINAL_EN_LINES" }
        assertEquals(Severity.WARNING, w.severity)
        assertEquals(IntegrityStatus.VERIFIED, r.integrity!!.status)       // los SHA-256 se calcularon después del cambio
    }

    @Test fun editingTheEnglishLogAfterExportBreaksTheIntegrityCheck() {
        // terminal_en.log va en SHA256SUMS.txt: si se cambia después, se nota
        val good = entriesOf(case32())
        good["terminal_en.log"] = "tampered\n".toByteArray()
        val r = import(zip(good))
        assertEquals(IntegrityStatus.MISMATCH, r.integrity!!.status)
        assertTrue("terminal_en.log" in r.integrity!!.mismatched)
    }

    @Test fun onlyTheEnglishColumnsWithoutTheLogAlsoCount() {
        val r = import(case32 { e -> e.remove("terminal_en.log") })
        val d = data(r)
        assertTrue(d.hasEnglishTexts); assertTrue(d.terminalEnglish.isEmpty())
        assertTrue(r.issues.none { it.code == "TERMINAL_EN_LINES" })
    }

    @Test fun theSameCaseFrom310And320GivesTheSameAnalysis() {
        val a = CaseAnalyzer.analyze(listOf(import(case31.readBytes(), case31.name)), TestSupport.MADRID, null)
        val b = CaseAnalyzer.analyze(listOf(import(case32())), TestSupport.MADRID, null)
        assertEquals(a.episodes.episodes.map { listOf(it.start, it.end, it.mainPattern, it.priority) }, b.episodes.episodes.map { listOf(it.start, it.end, it.mainPattern, it.priority) })
        assertEquals(a.assessment, b.assessment)
    }

    @Test fun aCaseWithoutEnglishColumnsButWithValuesEmptyHasNoEnglishTexts() {
        // Columnas presentes y vacías, sin terminal_en.log: no hay textos en inglés que anunciar
        val r = import(case32 { e ->
            e.remove("terminal_en.log")
            e["timeline.csv"] = String(e.getValue("timeline.csv")).replace("\"[sub-threshold] Forced band downgrade (2620MHz→925MHz, B7→B8)\"", "\"\"").toByteArray()
            e["heuristics.csv"] = String(e.getValue("heuristics.csv")).replace(Regex(",\"(Band|Latency \\+ RF)\",\"[^\"]*\""), ",\"\",\"\"").toByteArray()
        })
        assertFalse(data(r).hasEnglishTexts)
        assertTrue(r.issues.none { it.code == "FORENSIC_ENGLISH" || (it.code == "EXTRA_COLUMNS" && newColumns.containsMatchIn(it.text.toString())) })
        assertNull(data(r).samples.first().reasonEn)
    }

    private fun entriesOf(zipBytes: ByteArray): LinkedHashMap<String, ByteArray> {
        val out = LinkedHashMap<String, ByteArray>()
        java.util.zip.ZipInputStream(zipBytes.inputStream()).use { z -> while (true) { val e = z.nextEntry ?: break; out[e.name] = z.readBytes() } }
        return out
    }
}
