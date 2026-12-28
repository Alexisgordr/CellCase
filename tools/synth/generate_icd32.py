#!/usr/bin/env python3
"""
Muestras SINTÉTICAS de ICdetector 3.2.0: la base de generate_icd31.py (3.0.0 actualizada a 3.1.0) actualizada a 3.2.0
(esquema 27), su copia de seguridad `.icdbackup` y las exportaciones que haría ICdetector 3.2.0 con esa base. Todo es
inventado (PLMN 001-01, posiciones cerca de (0, 0), prefijo SYNTHETIC_).

Lo que cambia en 3.2.0, leído del código de ICdetector v3.2.0 (versionCode 49, commit 7ed48c7):
- `SchemaV27`: una columna al final de `history`, `rf_settled` (1 = lectura asentada, 0 = sin asentar, NULL = fila
  anterior a 3.2.0), y dos reparaciones únicas al actualizar, copiadas aquí tal cual: `FLAG_LEGACY_MIXED` (marca con 0
  las filas antiguas con lectura mezclada tras un cambio de celda) y `NULL_ISOLATED_POSITIONS` (quita las coordenadas
  de posiciones GPS aisladas imposibles).
- Filas de 3.2.0: `rf_settled` 1 o 0 y los motivos nuevos de `NotEvaluatedHeuristics`: `H13/H14/H15(handover_sin_asentar)`,
  `(rf_sin_asentar)` y `H11(fix_sin_confirmar)`.
- El historial CSV NO cambia (57 columnas, como 3.1.0): `rf_settled` no se exporta.
- Topología, geometría y Stable-Site: mismo formato que 3.1.0.

LÍMITES DE ESTA MUESTRA
- Casos forenses: 3.2.0 añade `terminal_en.log` y columnas en inglés a su ZIP. CellCase reconstruye los casos de una
  copia con el formato de 3.1.0 (sin esos añadidos), y eso es lo que guarda `expected/forensic`. Por eso aquí no se
  escriben ZIP de casos «exportados por 3.2.0».
- En un teléfono real con 3.2.0, la PLMN de pruebas 001-01 haría fallar H3 en todas las filas. Las filas sintéticas no
  lo reflejan para que la muestra siga siendo un historial corriente.

Uso: python3 tools/synth/generate_icd32.py [carpeta]   (por defecto samples/synthetic/icd32)
Determinista: misma salida en cada ejecución.
"""
import os
import random
import sqlite3
import sys
import tempfile
from datetime import datetime, timedelta, timezone

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
_argv = sys.argv[:]
sys.argv = sys.argv[:1]          # generate_icd30/31 leen la carpeta de salida de argv al importarse
import generate_icd31 as g31     # noqa: E402
sys.argv = _argv
g = g31.g

OUT = os.path.abspath(sys.argv[1] if len(sys.argv) > 1 else os.path.join(g.ROOT, "samples", "synthetic", "icd32"))
APP_VERSION_32 = "3.2.0+7ed48c7"      # AppBuildId de la 3.2.0 (commit de la etiqueta v3.2.0)
APP_VERSION_CODE_32 = 49
SCHEMA_32 = 27
BACKUP_AT = datetime(2026, 12, 29, 9, 15, 30, 250000, tzinfo=timezone.utc)
EXPORT_AT = datetime(2026, 12, 29, 9, 20, 0, 0, tzinfo=timezone.utc)
EXPORT_DEVICE = ("SYNTHETIC Phone 3", "16 (API 36)")

# SchemaV27.STATEMENTS de ICdetector 3.2.0
V27 = ["ALTER TABLE history ADD COLUMN rf_settled INTEGER"]
# SchemaV27.FLAG_LEGACY_MIXED de ICdetector 3.2.0, tal cual
FLAG_LEGACY_MIXED = """    WITH ordered AS (
    SELECT id, cid, pci, arfcn, cid || '|' || mnc || '|' || tac || '|' || mcc || '|' || COALESCE(radio, '') AS ident,
           LAG(cid || '|' || mnc || '|' || tac || '|' || mcc || '|' || COALESCE(radio, '')) OVER w AS prev_ident, LAG(pci) OVER w AS prev_pci, LAG(arfcn) OVER w AS prev_arfcn
    FROM history
    WHERE observed_at_ms IS NOT NULL AND cid IS NOT NULL AND cid <> 'N/A'
    WINDOW w AS (ORDER BY observed_at_ms, id)
),
    own_pairs AS (
        SELECT DISTINCT ident, arfcn, pci FROM ordered
        WHERE prev_ident = ident AND pci IS NOT NULL AND arfcn IS NOT NULL
    )
    UPDATE history SET rf_settled = 0
    WHERE rf_settled IS NULL AND id IN (
        SELECT o.id FROM ordered o
        WHERE o.prev_ident IS NOT NULL AND o.prev_ident <> o.ident
          AND o.pci IS NOT NULL AND o.arfcn IS NOT NULL
          AND o.pci = o.prev_pci AND o.arfcn = o.prev_arfcn
          AND NOT EXISTS (SELECT 1 FROM own_pairs p WHERE p.ident = o.ident AND p.arfcn = o.arfcn AND p.pci = o.pci)
    )"""
# SchemaV27.NULL_ISOLATED_POSITIONS de ICdetector 3.2.0, tal cual
NULL_ISOLATED_POSITIONS = """WITH located AS (
    SELECT id, cid, mnc, tac, mcc, lat, lon,
           LAG(lat) OVER w AS p1lat, LAG(lon) OVER w AS p1lon,
           LAG(lat, 2) OVER w AS p2lat, LAG(lon, 2) OVER w AS p2lon,
           LEAD(lat) OVER w AS n1lat, LEAD(lon) OVER w AS n1lon,
           LEAD(lat, 2) OVER w AS n2lat, LEAD(lon, 2) OVER w AS n2lon
    FROM history
    WHERE lat IS NOT NULL AND lon IS NOT NULL AND observed_at_ms IS NOT NULL
    WINDOW w AS (ORDER BY observed_at_ms, id)
),
odd AS (
    SELECT id, cid, mnc, tac, mcc, p1lat AS alat, p1lon AS alon FROM located
    WHERE (ABS(lat - p1lat) > 0.05 OR ABS(lon - p1lon) > 0.05) AND (ABS(lat - n1lat) > 0.05 OR ABS(lon - n1lon) > 0.05)
      AND (ABS(p1lat - n1lat) <= 0.02 AND ABS(p1lon - n1lon) <= 0.02)
    UNION ALL
    SELECT id, cid, mnc, tac, mcc, p1lat, p1lon FROM located
    WHERE (ABS(lat - p1lat) > 0.05 OR ABS(lon - p1lon) > 0.05) AND (ABS(lat - n1lat) <= 0.02 AND ABS(lon - n1lon) <= 0.02)
      AND (ABS(lat - n2lat) > 0.05 OR ABS(lon - n2lon) > 0.05)
      AND (ABS(p1lat - n2lat) <= 0.02 AND ABS(p1lon - n2lon) <= 0.02)
    UNION ALL
    SELECT id, cid, mnc, tac, mcc, p2lat, p2lon FROM located
    WHERE (ABS(lat - p1lat) <= 0.02 AND ABS(lon - p1lon) <= 0.02) AND (ABS(lat - p2lat) > 0.05 OR ABS(lon - p2lon) > 0.05)
      AND (ABS(lat - n1lat) > 0.05 OR ABS(lon - n1lon) > 0.05)
      AND (ABS(p2lat - n1lat) <= 0.02 AND ABS(p2lon - n1lon) <= 0.02)
)
UPDATE history SET lat = NULL, lon = NULL, gps_accuracy_m = NULL
WHERE id IN (
    SELECT o.id FROM odd o
    WHERE (SELECT COUNT(*) FROM history h
           WHERE h.cid = o.cid AND h.mnc = o.mnc AND h.tac = o.tac AND h.mcc = o.mcc
             AND h.lat IS NOT NULL AND h.lon IS NOT NULL
             AND (ABS(h.lat - o.alat) <= 0.02 AND ABS(h.lon - o.alon) <= 0.02)) >= 3
)"""

BASE_NE = "H9;H12(retirada);H17(sombra)"
# (rf_settled, NotEvaluatedHeuristics) de las filas de 3.2.0: asentada, primera lectura tras cambio de celda, cambio de
# PCI/canal en la misma celda y posición sin confirmar.
KINDS_32 = [
    (1, BASE_NE),
    (0, "H9;H12(retirada);H13(handover_sin_asentar);H14(handover_sin_asentar);H15(handover_sin_asentar);H17(sombra)"),
    (0, "H9;H12(retirada);H13(rf_sin_asentar);H14(rf_sin_asentar);H15(rf_sin_asentar);H17(sombra)"),
    (1, "H9;H11(fix_sin_confirmar);H12(retirada);H17(sombra)"),
]


def rows_32():
    """Filas grabadas por 3.2.0 tras actualizar (28-29/12): la mayoría asentadas y una de cada clase nueva."""
    rng = random.Random(20261228)
    out = []
    t = datetime(2026, 12, 28, 17, 30, 2, 500000, tzinfo=timezone.utc)
    end = datetime(2026, 12, 29, 9, 0, tzinfo=timezone.utc)
    day = ["1000980", "1000071", "1000542", "1000544", "1000069"]
    prev = None
    i = 0
    while t < end:
        lh = t.astimezone(g.TZ).hour
        cid = "1000070" if (lh < 8 or lh >= 21 or rng.random() < 0.5) else rng.choice(day)
        tac, e, p0, d0, _ = g.CELLS[cid]
        gnss = rng.random() < 0.9 or i == 11      # la fila 11 lleva posición: es la de `fix_sin_confirmar`
        changed = prev is not None and prev != cid
        # Primera lectura tras un cambio de celda: sin asentar una de cada dos veces; además una fila de cada clase fija
        half = rng.random() < 0.5
        kind = 2 if i == 7 else 3 if i == 11 else 1 if (changed and half) else 0
        settled, not_evaluated = KINDS_32[kind]
        motion = "UNKNOWN" if not gnss else rng.choice(["STILL", "STILL", "STILL", "MOVING"])
        cells = rng.randint(1, 2) if motion == "STILL" else rng.randint(1, 4)
        r = dict(timestamp=g.local_text(g.ms(t)), net_type="4G", cid=cid, mnc="01", tac=tac, mcc="001", dbm=d0 + rng.randint(-6, 6),
                 verified="PENDING", score=100, failed_heuristics="OK",
                 lat=round(0.010 + rng.uniform(-0.002, 0.002), 6) if gnss else None, lon=round(0.020 + rng.uniform(-0.002, 0.002), 6) if gnss else None,
                 pci=p0, arfcn=e, rsrq=rng.randint(-14, -7), sinr=rng.randint(0, 20), threat_prob=0.0,
                 api_lat=None, api_lon=None, ta=0, ta_unit="STUB_ZERO", radio="LTE", conn_status="PRIMARY_SERVING",
                 bandwidth_khz=10000 if e == 6300 else 20000, bands=g.BAND.get(e, ""), additional_plmns=None, csg_indicator=None, csg_identity=None,
                 csg_name=None, secondary_carriers=None, service_state="IN_SERVICE", network_operator="00101", sim_operator="00101", network_roaming=0,
                 observed_at_ms=g.ms(t), not_evaluated_heuristics=not_evaluated,
                 gps_accuracy_m=round(rng.uniform(3, 60), 1) if gnss else None, app_version=APP_VERSION_32, location_mode="CONTINUOUS",
                 observation_id=g.uuid(rng), churn_cells_15m=cells, churn_changes_15m=cells - 1 + rng.randint(0, 1), churn_motion=motion,
                 rf_settled=settled)
        out.append(r)
        prev = cid
        i += 1
        t += timedelta(minutes=rng.choice([10, 15, 20, 30]), seconds=rng.randint(0, 50), milliseconds=rng.randint(0, 999))
    return out


def create_db32(path):
    """Base de 3.1.0 (generate_icd31) actualizada a 3.2.0: ALTER del esquema 27, sus dos reparaciones y filas nuevas."""
    g31.create_db31(path)
    db = sqlite3.connect(path, isolation_level=None)
    db.execute("BEGIN")
    for s in V27:
        db.execute(s)
    db.execute(FLAG_LEGACY_MIXED)
    db.execute(NULL_ISOLATED_POSITIONS)
    rows = rows_32()
    cols = list(rows[0])
    for r in rows:
        db.execute(f"INSERT INTO history ({','.join(cols)}) VALUES ({','.join('?' * len(cols))})", [r[c] for c in cols])
    db.execute("INSERT INTO profile_mode_events (at_ms, mode, app_version) VALUES (?,?,?)",
               (g.ms(datetime(2026, 12, 28, 17, 29, tzinfo=timezone.utc)), "SHADOW", APP_VERSION_32))
    db.execute("COMMIT")
    db.execute(f"PRAGMA user_version={SCHEMA_32}")
    db.close()


def export_all32(db_path, device, at_ms):
    """Exportaciones de 3.2.0. El historial es el de 3.1.0 (57 columnas): `rf_settled` no se exporta."""
    con = sqlite3.connect(db_path)
    try:
        return dict(history=g31.history_csv31(con, device), service=g.service_csv(con),
                    topology=g.topology(con, APP_VERSION_32, APP_VERSION_CODE_32, at_ms),
                    geometry=g.geometry(con, APP_VERSION_32, APP_VERSION_CODE_32, at_ms), stable_site=g.stable_site(con),
                    # Formato de 3.1.0: lo que CellCase reconstruye (ver «Límites» arriba)
                    forensic=g.forensic(con, APP_VERSION_32, APP_VERSION_CODE_32))
    finally:
        con.close()


def backup32(db_path):
    data = open(db_path, "rb").read()
    manifest = dict(format=1, appId="com.alexisgordr.icdetector", appVersion=APP_VERSION_32, schemaVersion=SCHEMA_32,
                    createdAtUtc=g.instant_ms(g.ms(BACKUP_AT)), databaseSha256=g.sha(data), databaseBytes=len(data))
    settings = dict(app_language="es", location_mode="CONTINUOUS", legacy_network_alert_mode="NOTIFY", stable_site_silent_notices=True,
                    resume_after_boot=False)
    return g.zip_bytes({"manifest.json": g.j_dump(manifest).encode(), "icdetector_history.db": data, "settings.json": g.j_dump(settings).encode()}, g.ms(BACKUP_AT))


def main():
    os.makedirs(OUT, exist_ok=True)
    tmp = tempfile.mkdtemp()
    db = os.path.join(tmp, "icd32.db")
    create_db32(db)
    g.write(os.path.join(OUT, "SYNTHETIC_icd32.icdbackup"), backup32(db))
    g.write_expected(os.path.join(OUT, "expected"), export_all32(db, ("", ""), g.ms(BACKUP_AT)))
    ex = export_all32(db, EXPORT_DEVICE, g.ms(EXPORT_AT))
    at = g.ms(EXPORT_AT)
    prefix = os.path.join(OUT, "SYNTHETIC_icd32")
    g.write(f"{prefix}_history.csv", ex["history"])
    g.write(f"{prefix}_service_state.csv", ex["service"])
    g.write(f"{prefix}_topology.zip", g.zip_bytes(ex["topology"], at))
    g.write(f"{prefix}_geometry.zip", g.zip_bytes(ex["geometry"], at))
    g.write(f"{prefix}_stable_site.zip", g.zip_bytes(ex["stable_site"], at))
    print("Muestras de ICdetector 3.2.0 escritas en", OUT)


if __name__ == "__main__":
    main()
