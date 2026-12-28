package com.alexisgordr.cellcase.core

import com.alexisgordr.cellcase.core.analysis.CaseAnalyzer
import com.alexisgordr.cellcase.core.backup.Icd30Exports
import com.alexisgordr.cellcase.core.backup.IcdBackupFormat
import com.alexisgordr.cellcase.core.backup.IcdBackupReader
import com.alexisgordr.cellcase.core.backup.RfSettledCounts
import com.alexisgordr.cellcase.core.backup.SqliteFile
import com.alexisgordr.cellcase.core.i18n.Language
import com.alexisgordr.cellcase.core.report.CaseInfo
import com.alexisgordr.cellcase.core.report.DataOrigin
import com.alexisgordr.cellcase.core.report.ReportBuilder
import com.alexisgordr.cellcase.core.report.ReportMode
import com.alexisgordr.cellcase.core.report.ReportOptions
import com.alexisgordr.cellcase.core.report.TextContext
import com.alexisgordr.cellcase.core.report.reportTexts
import com.alexisgordr.cellcase.core.importing.ExportKind
import com.alexisgordr.cellcase.core.importing.ImportPipeline
import com.alexisgordr.cellcase.core.importing.ImportState
import com.alexisgordr.cellcase.core.importing.ImportedData
import com.alexisgordr.cellcase.core.importing.backupParts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.time.Instant
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/**
 * ICdetector 3.2.0 (CellCase 1.0.0): copia de esquema 27, que añade `rf_settled` a `history`. Las muestras salen de
 * tools/synth/generate_icd32.py: la base de 3.1.0 actualizada con el `SchemaV27` de ICdetector 3.2.0 (el ALTER y sus dos
 * reparaciones, copiados tal cual) y filas de 3.2.0 con los motivos nuevos.
 */
class Icd32CompatTest {
    private val at = Instant.parse("2026-12-29T09:15:30.250Z").toEpochMilli()
    private val backup = TestSupport.sample("icd32/SYNTHETIC_icd32.icdbackup")
    private val csv = TestSupport.sample("icd32/SYNTHETIC_icd32_history.csv")
    private fun tmp() = Files.createTempDirectory("b32").toFile()

    private fun db(source: File = backup, f: (SqliteFile) -> Unit) {
        val tmp = File.createTempFile("icd32-", ".db"); tmp.deleteOnExit()
        ZipFile(source).use { z -> z.getInputStream(z.getEntry("icdetector_history.db")).use { i -> tmp.outputStream().use { o -> i.copyTo(o) } } }
        SqliteFile(tmp).use(f)
    }

    private fun same(path: String, actual: ByteArray?) {
        val e = TestSupport.sample("icd32/expected/$path").readBytes()
        if (actual == null || !e.contentEquals(actual)) {
            val a = String(actual ?: ByteArray(0)).lines(); val x = String(e).lines()
            val i = x.indices.firstOrNull { it >= a.size || a[it] != x[it] } ?: a.size
            throw AssertionError("$path difiere en la línea ${i + 1}:\n esperado: ${x.getOrNull(i)}\n obtenido: ${a.getOrNull(i)}")
        }
    }

    private fun entries(): LinkedHashMap<String, ByteArray> = ZipFile(backup).use { z ->
        LinkedHashMap<String, ByteArray>().also { m -> z.entries().asSequence().forEach { e -> m[e.name] = z.getInputStream(e).readBytes() } }
    }

    private fun zip(e: Map<String, ByteArray>): ByteArray = ByteArrayOutputStream().also { bo ->
        ZipOutputStream(bo).use { z -> e.forEach { (n, b) -> z.putNextEntry(ZipEntry(n)); z.write(b); z.closeEntry() } }
    }.toByteArray()

    // ── 1. Copia de esquema 27 ──

    @Test fun schema27IsTheNewestAndTheOlderOnesAreStillRead() {
        assertEquals(27, IcdBackupFormat.SCHEMA)
        assertEquals(setOf(25, 26, 27), IcdBackupFormat.SUPPORTED_SCHEMAS)
    }

    @Test fun backupOf320IsImportedWithEveryPart() {
        val r = IcdBackupReader.read(backup, "c.icdbackup", "c", TestSupport.MADRID, tempDir = tmp())
        assertEquals(ImportState.IMPORTED, r.state)
        val info = (r.data as ImportedData.Backup).info
        assertEquals(27, info.schemaVersion); assertEquals(27, info.userVersion)
        assertEquals("3.2.0+7ed48c7", info.appVersion)
        assertTrue(info.integrityVerified)
        assertTrue(r.issues.none { it.code == "BACKUP_USER_VERSION" })
        assertTrue(r.backupParts.all { it.imported })
        assertEquals(setOf(ExportKind.HISTORY, ExportKind.SERVICE_STATE, ExportKind.TOPOLOGY, ExportKind.GEOMETRY, ExportKind.STABLE_SITE, ExportKind.FORENSIC_CASE),
            r.backupParts.map { it.kind }.toSet())
        assertEquals(info.tables.getValue("history").toInt(), r.counts.getValue("rows"))
    }

    @Test fun aSchemaNewerThan27IsStillRejectedAndSaysWhich() {
        val e = entries()
        e["manifest.json"] = String(e.getValue("manifest.json")).replace("\"schemaVersion\": 27", "\"schemaVersion\": 28").toByteArray()
        val r = ImportPipeline.process(zip(e), "copia.icdbackup", "imp", TestSupport.MADRID)
        assertEquals(ImportState.INCOMPATIBLE, r.state)
        assertTrue(r.messageText.toString().contains("28"))
        assertTrue(r.messageText.toString().contains("3.2.0"))
    }

    @Test fun everyExportOfTheSchema27DatabaseIsByteIdenticalToTheReference() {
        db { d ->
            val ex = Icd30Exports(d, "3.2.0+7ed48c7", at)
            same("history.csv", ex.historyCsv())
            same("service_state.csv", ex.serviceStateCsv())
            ex.topology()!!.forEach { (n, b) -> same("topology/$n", b) }
            ex.geometry()!!.forEach { (n, b) -> same("geometry/$n", b) }
            ex.stableSite()!!.forEach { (n, b) -> same("stable_site/$n", b) }
            val cases = ex.forensicCases()!!
            assertEquals(File(TestSupport.sample("icd32/expected"), "forensic").listFiles()!!.size, cases.size)
            cases.forEach { c -> c.files.forEach { (n, b) -> same("forensic/${c.caseCode}/$n", b) } }
        }
    }

    @Test fun rfSettledIsNotExportedSoTheHistoryKeepsThe57ColumnsOf31() {
        db { d ->
            assertTrue(d.table("history")!!.has(Icd30Exports.RF_SETTLED_COLUMN))
            val head = String(Icd30Exports(d, "3.2.0+7ed48c7", at).historyCsv()!!).lineSequence().first()
            assertEquals(Icd30Exports.HISTORY_HEADER_31, head)
            assertEquals(57, head.split(",").size)
            assertFalse(head.contains("rf_settled", ignoreCase = true))
        }
        assertEquals(String(csv.readBytes()).lineSequence().first(), Icd30Exports.HISTORY_HEADER_31)
    }

    @Test fun versionCodesOfEveryPublished31xAnd320() {
        assertEquals(listOf(43L, 44L, 45L, 46L, 47L, 48L), (3..8).map { Icd30Exports.knownVersionCode("3.1.$it") })
        assertEquals(48L, Icd30Exports.knownVersionCode("3.1.8+fb8f175"))
        assertEquals(49L, Icd30Exports.knownVersionCode("3.2.0+7ed48c7"))
        assertEquals(0L, Icd30Exports.knownVersionCode("3.2.1"))
    }

    // ── 2. rf_settled ──

    @Test fun rfSettledCountsSettledUnsettledAndRowsFromBefore320() {
        db { d ->
            val s = RfSettledCounts.of(d)!!
            // 49 filas de 3.2.0 (41 asentadas y 8 sin asentar) y 1.090 anteriores que la actualización no marcó
            assertEquals(RfSettledCounts(settled = 41, unsettled = 8, before = 1090), s)
            assertEquals(d.count(d.table("history")!!).toInt(), s.total)
        }
    }

    @Test fun rfSettledIsNullForDatabasesWithoutTheColumn() {
        db(TestSupport.sample("icd31/SYNTHETIC_icd31.icdbackup")) { d -> assertNull(RfSettledCounts.of(d)) }
        db(TestSupport.sample("icd30/SYNTHETIC_icd30_fresh.icdbackup")) { d -> assertNull(RfSettledCounts.of(d)) }
    }

    @Test fun unsettledRowsAreReportedOnceAsInformationAndOnlyForSchema27() {
        val r = IcdBackupReader.read(backup, "c.icdbackup", "c", TestSupport.MADRID, tempDir = tmp())
        val issue = r.issues.single { it.code == "BACKUP_RF_UNSETTLED" }
        assertEquals(com.alexisgordr.cellcase.core.model.Severity.INFO, issue.severity)
        assertTrue(issue.text.toString().contains("8"))
        assertTrue(r.issues.none { it.code == "BACKUP_RF_SETTLED_UNKNOWN" })
        assertNotNull((r.data as ImportedData.Backup).info.rfSettled)
        val old = IcdBackupReader.read(TestSupport.sample("icd31/SYNTHETIC_icd31.icdbackup"), "c.icdbackup", "c", TestSupport.MADRID, tempDir = tmp())
        assertTrue(old.issues.none { it.code == "BACKUP_RF_UNSETTLED" })
        assertNull((old.data as ImportedData.Backup).info.rfSettled)
    }

    // ── 3. Análisis e informe ──

    @Test fun backupAndItsExportsGiveTheSameHistoryAndEpisodes() {
        val fromBackup = IcdBackupReader.read(backup, "c.icdbackup", "c", TestSupport.MADRID, tempDir = tmp())
        val parts = TestSupport.sample("icd32").listFiles()!!.filter { it.isFile && !it.name.endsWith(".icdbackup") }.sortedBy { it.name }
            .map { ImportPipeline.processFile(it, it.name, it.name, TestSupport.MADRID) }
        assertTrue(parts.all { it.imported })
        val a = CaseAnalyzer.analyze(listOf(fromBackup), TestSupport.MADRID, null)
        val b = CaseAnalyzer.analyze(parts, TestSupport.MADRID, null)
        assertEquals(b.history!!.import.observations.size, a.history!!.import.observations.size)
        // La copia lleva además los casos forenses (aquí no hay ZIP de casos de 3.2.0: ver generate_icd32.py), así que
        // puede añadir episodios o ampliar uno; todo episodio de las exportaciones empieza igual en la copia.
        val fromExports = b.episodes.episodes.map { it.start to it.mainPattern }
        assertTrue(fromExports.isNotEmpty())
        assertTrue(a.episodes.episodes.map { it.start to it.mainPattern }.containsAll(fromExports))
    }

    @Test fun historyOf320KeepsTheNewAbstentionReasonsAsWritten() {
        val r = IcdBackupReader.read(backup, "c.icdbackup", "c", TestSupport.MADRID, tempDir = tmp())
        val obs = CaseAnalyzer.analyze(listOf(r), TestSupport.MADRID, null).history!!.import.observations
        val of320 = obs.filter { it.appVersion?.startsWith("3.2.0") == true }
        assertEquals(49, of320.size)
        val reasons = of320.mapNotNull { it.notEvaluatedHeuristics }.joinToString(";")
        listOf("H13(handover_sin_asentar)", "H14(rf_sin_asentar)", "H15(handover_sin_asentar)", "H11(fix_sin_confirmar)").forEach { assertTrue(it, reasons.contains(it)) }
    }

    @Test fun reportShowsTheRadioReadingsOfTheBackupInBothLanguages() {
        val r = IcdBackupReader.read(backup, "c.icdbackup", "c", TestSupport.MADRID, tempDir = tmp())
        val a = CaseAnalyzer.analyze(listOf(r), TestSupport.MADRID, null)
        fun text(lang: Language): String {
            val ctx = TextContext(CaseInfo("x", "Copia", Instant.EPOCH, "Sintético", TestSupport.MADRID, DataOrigin.SYNTHETIC, null, null), listOf(r),
                ReportOptions(generatedAt = Instant.EPOCH, appVersion = "t", mode = ReportMode.FULL))
            val builder = ReportBuilder(reportTexts(lang))
            builder.writePdf(ctx, a, ByteArrayOutputStream())
            return builder.build(ctx, a).blocks.joinToString("\n") { it.toString() }
        }
        val es = text(Language.ES); val en = text(Language.EN)
        // Los millares siguen el formato de cada idioma (y en español no se agrupan por debajo de 10.000)
        assertTrue(es, Regex("41 asentadas · 8 sin asentar · 1\\.?090 anteriores a 3\\.2\\.0").containsMatchIn(es))
        assertTrue(en, Regex("41 settled · 8 unsettled · 1,?090 from before 3\\.2\\.0").containsMatchIn(en))
        assertTrue(es.contains("backup-icd/1.3.0"))
        assertFalse(Regex("\\b(import\\.backup|backup\\.report)\\.\\w").containsMatchIn(es + en))
    }
}
