#!/usr/bin/env python3
"""Versión de DOCFiles+. La única fuente es version.properties; de ahí la leen Gradle y los scripts.

    version.py actual          1.3.0
    version.py subir TIPO      parche (1.3.0 → 1.3.1), menor (→ 1.4.0) o mayor (→ 2.0.0)
    version.py notas X.Y.Z     sus notas en CHANGELOG.md o, si no hay, los commits desde la anterior
    version.py codigo X.Y.Z    versionCode de Android: 1.3.0 → 1030000

«subir» pasa «Sin publicar» de CHANGELOG.md a la versión nueva, con la fecha, y deja otro vacío encima.
Escribe version= y tag= para $GITHUB_OUTPUT.
"""
import datetime
import re
import subprocess
import sys
from pathlib import Path

RAIZ = Path(__file__).resolve().parent.parent
FUENTE = RAIZ / "version.properties"
CAMBIOS = RAIZ / "CHANGELOG.md"
SIN_PUBLICAR = "## [Sin publicar]"


def partes(version):
    m = re.fullmatch(r"(0|[1-9]\d*)\.(0|[1-9]\d?)\.(0|[1-9]\d?)", version)
    if not m:
        sys.exit(f"Versión no válida: {version}")
    return tuple(map(int, m.groups()))


def actual():
    m = re.search(r"(?m)^version=(\S+)$", FUENTE.read_text(encoding="utf-8"))
    if not m:
        sys.exit(f"No hay versión en {FUENTE.name}")
    partes(m[1])
    return m[1]


def siguiente(version, tipo):
    mayor, menor, parche = partes(version)
    nuevas = {"parche": (mayor, menor, parche + 1), "menor": (mayor, menor + 1, 0), "mayor": (mayor + 1, 0, 0)}
    if tipo not in nuevas:
        sys.exit(f"Tipo desconocido: {tipo} (parche, menor o mayor)")
    nueva = ".".join(map(str, nuevas[tipo]))
    partes(nueva)
    return nueva


def codigo(version):
    """Siempre crece. Hasta la 1.2.12 era el número de compilación, que no pasó de 12."""
    mayor, menor, parche = partes(version)
    return mayor * 1_000_000 + menor * 10_000 + parche * 100


def subir(tipo):
    nueva = siguiente(actual(), tipo)
    cambios = CAMBIOS.read_text(encoding="utf-8")
    if cambios.count(SIN_PUBLICAR) != 1:
        sys.exit(f"En {CAMBIOS.name} tiene que haber un apartado «Sin publicar»")
    FUENTE.write_text(re.sub(r"(?m)^version=\S+$", f"version={nueva}", FUENTE.read_text(encoding="utf-8")), encoding="utf-8")
    hoy = datetime.date.today().isoformat()
    CAMBIOS.write_text(cambios.replace(SIN_PUBLICAR, f"{SIN_PUBLICAR}\n\n## [{nueva}] - {hoy}"), encoding="utf-8")
    print(f"version={nueva}\ntag=v{nueva}")


def notas(version):
    m = re.search(rf"(?ms)^## \[{re.escape(version)}\][^\n]*\n(.*?)(?=^## \[|\Z)", CAMBIOS.read_text(encoding="utf-8"))
    if m and m[1].strip():
        return m[1].strip()

    def git(*orden):
        r = subprocess.run(["git", *orden], cwd=RAIZ, capture_output=True, text=True)
        return r.stdout.strip() if r.returncode == 0 else ""

    fin = f"v{version}" if git("rev-parse", "-q", "--verify", f"refs/tags/v{version}") else "HEAD"
    anterior = git("describe", "--tags", "--abbrev=0", "--match", "v*", f"{fin}^")
    return "### Cambios\n\n" + git("log", "--format=- %s", f"{anterior}..{fin}" if anterior else fin)


if __name__ == "__main__":
    ordenes = {"actual": actual, "subir": subir, "notas": notas, "codigo": codigo}
    if len(sys.argv) < 2 or sys.argv[1] not in ordenes or len(sys.argv) != (2 if sys.argv[1] == "actual" else 3):
        sys.exit(__doc__)
    salida = ordenes[sys.argv[1]](*sys.argv[2:])
    if salida is not None:
        print(salida)
