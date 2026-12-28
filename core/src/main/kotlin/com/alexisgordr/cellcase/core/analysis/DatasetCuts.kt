package com.alexisgordr.cellcase.core.analysis

import com.alexisgordr.cellcase.core.importing.IcdVersion
import com.alexisgordr.cellcase.core.model.HistoryObservation
import java.time.Instant

/**
 * Cortes de dataset de ICdetector: cambios de una versión que hacen que un mismo campo no signifique lo mismo antes y
 * después (CHANGELOG de ICdetector, marcas «Dataset cut»). CellCase no los corrige: avisa cuando un expediente mezcla
 * filas de los dos lados, sin cambiar episodios, prioridades ni la valoración.
 */
object DatasetCuts {
    /**
     * ICdetector 3.1.0 (CHANGELOG, sección 3.1.0): reglas y campos marcados como corte de dataset.
     * - H6: N/A en GSM (`ta_gsm`), mientras el TA no tiene veredicto (`ta_sin_verificar`) y con un módem sin TA (`ta_stub`).
     * - H11: necesita una precisión conocida de 100 m o mejor (`fix_impreciso`).
     * - H12: retirada (antes podía restar 20 puntos con la detección de latencia activada).
     * - H14: conserva la banda anterior también en lecturas sin canal.
     * - TAUnit: la detección de `STUB_ZERO` usa una ventana de 200 lecturas.
     * - SecurityScore y AnomalyConfidence: cambian a través de las reglas anteriores (y H1 en la confianza).
     * - Confianza local de celda: compara el PCI con todos los aprendidos (una celda madura puede pasar a CHANGED) y, con
     *   ella, las alarmas.
     */
    val ICD_3_1_0: List<String> = listOf("H6", "H11", "H12", "H14", "TAUnit", "SecurityScore", "AnomalyConfidence", "LOCAL_CELL_TRUST")

    /**
     * ICdetector 3.1.8 (Status.md, «Dataset cuts in 3.1.8»).
     * - H15: no cuenta como alternancia un PCI que es portadora secundaria de la misma lectura (`agregacion`) ni el que
     *   el módem da también a otro sector de la misma estación (`emparejamiento_modem`).
     * - H1: solo se evalúa cuando se sabe que el módem informa de vecinas (`sin_vecinas_modem`, `vecinas_sin_verificar`).
     * - Episodios de varias señales (y con ellos las alarmas): necesitan una regla fuerte distinta de H15 y una confianza
     *   de anomalía del 5 % o más.
     */
    val ICD_3_1_8: List<String> = listOf("H1", "H15", "SecurityScore", "AnomalyConfidence", "ALARMS")

    /**
     * ICdetector 3.2.0 (Status.md, «Dataset cuts in 3.2.0»). Cierra la etapa de datos que empezó con 3.1.0.
     * - SecurityScore y alarmas: dentro de cada grupo de reglas solo resta la de más peso, y ninguna regla ni grupo cruza
     *   el umbral en solitario. Antes restaba cada regla que fallaba.
     * - H11: tope de 30 puntos; N/A con una posición sin otra anterior con que contrastarla (`fix_sin_confirmar`).
     * - H13, H14 y H15: no juzgan la primera lectura tras un cambio de celda, de PCI o de canal (`handover_sin_asentar`,
     *   `rf_sin_asentar`); el historial de potencia de H13 es por canal.
     * - H3: falla con un MCC de pruebas o no asignado (antes se abstenía por roaming o frontera).
     * - Coordenadas guardadas: se descartan los saltos de posición imposibles.
     * - ChurnMotion: sale del desplazamiento en la ventana de 15 minutos, no de la velocidad del último fix.
     * - Confianza local de celda: no aprende de lecturas sin asentar.
     */
    val ICD_3_2_0: List<String> = listOf("H3", "H11", "H13", "H14", "H15", "COORDINATES", "ChurnMotion", "SecurityScore", "AnomalyConfidence",
        "LOCAL_CELL_TRUST")

    /** Cortes posteriores a 3.1.0, en orden. El de 3.1.0 conserva su propio tipo ([VersionSplit31]). */
    val LATER: List<DatasetCut> = listOf(DatasetCut("3.1.8", 3, 1, 8, ICD_3_1_8), DatasetCut("3.2.0", 3, 2, 0, ICD_3_2_0))
}

/** Un corte de dataset: la versión de ICdetector desde la que cambia y los campos que dejan de ser comparables. */
data class DatasetCut(val version: String, val major: Int, val minor: Int, val patch: Int, val fields: List<String>) {
    /** Clave de los textos del corte en el catálogo: `dataset_cut.3_2_0.title`… */
    val key: String get() = version.replace('.', '_')
}

/**
 * Filas anteriores y posteriores a un corte en el mismo historial (por `AppVersion`; sin ella, anteriores).
 * [mixed]: el historial tiene filas de los dos lados, que es cuando el aviso tiene sentido.
 */
data class VersionSplit(val cut: DatasetCut, val rowsBefore: Int, val rowsFrom: Int, val firstFrom: Instant?, val lastBefore: Instant?) {
    val mixed: Boolean get() = rowsBefore > 0 && rowsFrom > 0

    companion object {
        fun of(cut: DatasetCut, rows: List<HistoryObservation>): VersionSplit {
            val (from, before) = rows.partition { IcdVersion.atLeast(it.appVersion, cut.major, cut.minor, cut.patch) }
            return VersionSplit(cut, before.size, from.size, from.mapNotNull { it.time.instantOrNull }.minOrNull(), before.mapNotNull { it.time.instantOrNull }.maxOrNull())
        }

        /** Un reparto por cada corte posterior a 3.1.0 ([DatasetCuts.LATER]), en orden. */
        fun later(rows: List<HistoryObservation>): List<VersionSplit> = DatasetCuts.LATER.map { of(it, rows) }
    }
}

/** Filas anteriores y posteriores a ICdetector 3.1.0 en el mismo historial (por `AppVersion`; sin ella, anteriores). */
data class VersionSplit31(val rowsBefore: Int, val rowsFrom31: Int, val firstFrom31: Instant?, val lastBefore: Instant?) {
    val mixed: Boolean get() = rowsBefore > 0 && rowsFrom31 > 0

    companion object {
        fun of(rows: List<HistoryObservation>): VersionSplit31 {
            val (from, before) = rows.partition { IcdVersion.atLeast(it.appVersion, 3, 1, 0) }
            return VersionSplit31(before.size, from.size, from.mapNotNull { it.time.instantOrNull }.minOrNull(), before.mapNotNull { it.time.instantOrNull }.maxOrNull())
        }
    }
}
