#!/usr/bin/env python3
"""Archivos de cada release. Lo usan los flujos android.yml y publicar.yml.

    publicar.py subir ARCHIVO PLATAFORMA ARQUITECTURA TAG
        Copia el archivo con su nombre de versión, escribe su manifiesto y sube los dos.
    publicar.py comprobar TAG
        Comprueba que están todas las plataformas y que cada archivo es el que dice su manifiesto.

La release tiene que estar en borrador: una versión publicada no se cambia nunca, se publica otra.
Necesita gh y GH_TOKEN con permiso de escritura.
"""
import datetime
import hashlib
import json
import os
import shutil
import subprocess
import sys
import tempfile
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import version as V  # noqa: E402

APP = "DOCFilesPlus"
PLATAFORMAS = {("android", "arm64"): ".apk"}


def gh(*orden):
    r = subprocess.run(["gh", *orden], stdout=subprocess.PIPE, text=True)
    if r.returncode:
        sys.exit(f"Ha fallado: gh {' '.join(orden)}")
    return r.stdout


def borrador(tag):
    release = json.loads(gh("release", "view", tag, "--json", "isDraft,assets"))
    if not release["isDraft"]:
        sys.exit(f"{tag} ya está publicada: no se cambia. Publica otra versión.")
    return {a["name"]: a["size"] for a in release["assets"]}


def revisar(tag):
    version = tag.removeprefix("v")
    if tag != f"v{V.actual()}":
        sys.exit(f"La etiqueta {tag} no es la del código ({V.actual()})")
    return version


def nombres(version, plataforma, arq):
    extension = PLATAFORMAS.get((plataforma, arq))
    if extension is None:
        sys.exit(f"Plataforma desconocida: {plataforma} {arq}")
    return f"{APP}-{version}-{plataforma}-{arq}{extension}", f"{APP}-{plataforma}-{arq}.json"


def huella(archivo):
    h = hashlib.sha256()
    with open(archivo, "rb") as f:
        for trozo in iter(lambda: f.read(1 << 20), b""):
            h.update(trozo)
    return h.hexdigest()


def subir(archivo, plataforma, arq, tag):
    version = revisar(tag)
    borrador(tag)
    nombre, manifiesto = nombres(version, plataforma, arq)
    with tempfile.TemporaryDirectory() as d:
        binario, ficha = Path(d, nombre), Path(d, manifiesto)
        shutil.copyfile(archivo, binario)
        # El commit de la etiqueta. GITHUB_SHA sería el de antes del cambio de versión.
        commit = subprocess.run(["git", "rev-parse", "--short=7", "HEAD"], cwd=V.RAIZ, check=True, capture_output=True, text=True).stdout.strip()
        ficha.write_text(json.dumps({
            "version": version,
            "compilacion": int(os.environ["GITHUB_RUN_NUMBER"]),
            "commit": commit,
            "fecha": datetime.datetime.now(datetime.timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ"),
            "plataforma": plataforma,
            "arquitectura": arq,
            "canal": "estable",
            "archivo": nombre,
            "tamano": binario.stat().st_size,
            "sha256": huella(binario),
            "tag": tag,
            "version_code": V.codigo(version),
        }, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")
        print(ficha.read_text(encoding="utf-8"))
        gh("release", "upload", tag, str(binario), str(ficha), "--clobber")


def comprobar(tag):
    version = revisar(tag)
    archivos = borrador(tag)
    for plataforma, arq in PLATAFORMAS:
        nombre, manifiesto = nombres(version, plataforma, arq)
        faltan = [n for n in (nombre, manifiesto) if n not in archivos]
        if faltan:
            sys.exit(f"Faltan en {tag}: {', '.join(faltan)}")
        with tempfile.TemporaryDirectory() as d:
            for n in (nombre, manifiesto):
                gh("release", "download", tag, "--pattern", n, "--dir", d)
            m = json.loads(Path(d, manifiesto).read_text(encoding="utf-8"))
            binario = Path(d, nombre)
            if (m["version"], m["tag"], m["archivo"], m["tamano"], m["sha256"], m["version_code"]) != \
                    (version, tag, nombre, binario.stat().st_size, huella(binario), V.codigo(version)):
                sys.exit(f"{nombre} no es el que dice {manifiesto}")
    print(f"{tag}: completa")


if __name__ == "__main__":
    ordenes = {"subir": (subir, 4), "comprobar": (comprobar, 1)}
    if len(sys.argv) < 2 or sys.argv[1] not in ordenes or len(sys.argv) - 2 != ordenes[sys.argv[1]][1]:
        sys.exit(__doc__)
    ordenes[sys.argv[1]][0](*sys.argv[2:])
