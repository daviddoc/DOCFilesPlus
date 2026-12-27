"""Prueba los scripts de publicar en una copia del repositorio, con un gh de mentira."""
import json, os, shutil, subprocess, sys, tempfile
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
GH = """#!/usr/bin/env python3
import json, os, shutil, sys
from pathlib import Path
a = sys.argv[1:]; store = Path(os.environ["TIENDA"])
if a[:2] == ["release", "view"]:
    print(json.dumps({"isDraft": os.environ.get("PUBLICADA") != "1", "assets": [{"name": f.name, "size": f.stat().st_size} for f in store.iterdir()]}))
elif a[:2] == ["release", "upload"]:
    for f in a[3:]:
        if f != "--clobber": shutil.copy(f, store)
elif a[:2] == ["release", "download"]:
    shutil.copy(store / a[a.index("--pattern") + 1], a[a.index("--dir") + 1])
else: sys.exit("gh: " + " ".join(a))
"""
with tempfile.TemporaryDirectory() as d:
    repo, bin_, store = Path(d, "repo"), Path(d, "bin"), Path(d, "tienda")
    bin_.mkdir(); store.mkdir()
    (repo / "scripts").mkdir(parents=True)
    for f in ["version.properties", "CHANGELOG.md", "scripts/version.py", "scripts/publicar.py"]:
        shutil.copy(ROOT / f, repo / f)
    (bin_ / "gh").write_text(GH); (bin_ / "gh").chmod(0o755)
    env = {**os.environ, "PATH": f"{bin_}:{os.environ['PATH']}", "TIENDA": str(store), "GITHUB_RUN_NUMBER": "3"}

    def run(*a, good=True, **more):
        r = subprocess.run([sys.executable if a[0].endswith(".py") else a[0], *(["scripts/" + a[0]] if a[0].endswith(".py") else []), *a[1:]],
                           cwd=repo, env={**env, **more}, capture_output=True, text=True)
        assert (r.returncode == 0) == good, (a, r.stdout, r.stderr)
        return r.stdout.strip()

    git = lambda *a: run("git", "-c", "user.name=p", "-c", "user.email=p@p", *a)
    (repo / "version.properties").write_text("version=1.2.12\n")
    (repo / "CHANGELOG.md").write_text("# Cambios\n\n## [Sin publicar]\n\n### Mejoras\n\n- Una cosa.\n\n## [1.2.12] - 2026-12-26\n\nAntes.\n")
    git("init", "-q"); git("add", "-A"); git("commit", "-qm", "inicio")
    assert run("version.py", "actual") == "1.2.12"
    assert run("version.py", "subir", "menor").split() == ["version=1.3.0", "tag=v1.3.0"]
    assert run("version.py", "actual") == "1.3.0" and run("version.py", "codigo", "1.3.0") == "1030000"
    assert run("version.py", "notas", "1.3.0") == "### Mejoras\n\n- Una cosa."
    assert (repo / "CHANGELOG.md").read_text().count("## [Sin publicar]\n\n## [1.3.0] - 20") == 1
    git("commit", "-qam", "Versión 1.3.0"); git("tag", "-a", "v1.3.0", "-m", "x")
    apk = Path(d, "app.apk"); apk.write_bytes(os.urandom(5000))
    run("publicar.py", "comprobar", "v1.3.0", good=False)
    run("publicar.py", "subir", str(apk), "android", "arm64", "v1.3.1", good=False)
    run("publicar.py", "subir", str(apk), "windows", "x64", "v1.3.0", good=False)
    run("publicar.py", "subir", str(apk), "android", "arm64", "v1.3.0", good=False, PUBLICADA="1")
    assert not list(store.iterdir())
    run("publicar.py", "subir", str(apk), "android", "arm64", "v1.3.0", GITHUB_SHA="0" * 40)
    m = json.loads((store / "DOCFilesPlus-android-arm64.json").read_text())
    assert m["commit"] == git("rev-parse", "--short=7", "HEAD") and m["archivo"] == "DOCFilesPlus-1.3.0-android-arm64.apk" and m["version_code"] == 1030000, m
    run("publicar.py", "comprobar", "v1.3.0")
    (store / m["archivo"]).write_bytes(b"x" * 5000)
    run("publicar.py", "comprobar", "v1.3.0", good=False)
    assert run("version.py", "subir", "parche").endswith("v1.3.1") and run("version.py", "subir", "mayor").endswith("v2.0.0")
    git("commit", "-qam", "Sin notas")
    assert "- Sin notas" in run("version.py", "notas", "2.0.0"), run("version.py", "notas", "2.0.0")
print("scripts de publicar: bien")
