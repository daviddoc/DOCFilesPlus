#!/usr/bin/env python3
"""Convierte los iconos de Breeze (KDE) que usa la app en dibujos vectoriales de Android.

    breeze.py CARPETA_ICONS

CARPETA_ICONS es icons/ de https://github.com/KDE/breeze-icons. Necesita picosvg. Los iconos son LGPL-3.0 o posterior.
"""
import re
import sys
from pathlib import Path

from picosvg.svg import SVG

RAIZ = Path(__file__).resolve().parent.parent
SALIDA = RAIZ / "app/src/main/res/drawable"

# Nombre en la app: icono de Breeze.
TIPOS = {
    "word": "application-vnd.openxmlformats-officedocument.wordprocessingml.document",
    "excel": "application-vnd.openxmlformats-officedocument.spreadsheetml.sheet",
    "powerpoint": "x-office-presentation",
    "pdf": "application-pdf",
    "text": "text-plain",
    "log": "text-x-log",
    "markdown": "text-markdown",
    "csv": "text-csv",
    "book": "application-epub+zip",
    "html": "text-html",
    "css": "text-css",
    "javascript": "application-javascript",
    "json": "application-json",
    "xml": "application-xml",
    "script": "text-x-script",
    "shell": "application-x-shellscript",
    "python": "text-x-python",
    "java": "text-x-java",
    "sql": "application-sql",
    "database": "application-vnd.sqlite3",
    "image": "image-x-generic",
    "svg": "image-svg+xml",
    "video": "video-x-generic",
    "audio": "audio-x-generic",
    "zip": "application-zip",
    "sevenzip": "application-x-7z-compressed",
    "rar": "application-x-rar",
    "tar": "application-x-tar",
    "apk": "application-vnd.android.package-archive",
    "windows": "application-x-ms-dos-executable",
    "disk": "application-x-cd-image",
    "font": "font-ttf",
    "key": "application-certificate",
    "calendar": "text-calendar",
    "contact": "text-x-vcard",
    "mail": "message-rfc822",
    "torrent": "application-x-bittorrent",
    "subtitles": "application-x-subrip",
    "unknown": "application-octet-stream",
}
# Dibujo que llevan las carpetas especiales.
CARPETAS = {"download": "folder-download", "documents": "folder-documents", "pictures": "folder-pictures", "music": "folder-music", "videos": "folder-videos"}

# Los botones y menús de la app: icono de Breeze de 16 px, de un solo color.
ACCIONES = {
    "archive": "mimetypes/16/application-zip",
    "all": "actions/16/edit-select-all", "apps": "actions/16/view-grid", "check": "actions/16/checkmark", "close": "actions/16/window-close",
    "copy": "actions/16/edit-copy", "cut": "actions/16/edit-cut", "delete": "places/16/user-trash", "device": "devices/16/smartphone",
    "download": "actions/16/download", "enter": "actions/16/document-open-folder", "eye": "actions/16/view-visible", "filter": "actions/16/view-filter",
    "history": "actions/16/view-history", "left": "actions/16/go-previous", "right": "actions/16/go-next", "more": "actions/16/overflow-menu",
    "paste": "actions/16/edit-paste", "pause": "actions/16/media-playback-pause", "play": "actions/16/media-playback-start", "plus": "actions/16/list-add",
    "rename": "actions/16/edit-rename", "search": "actions/16/edit-find", "settings": "actions/16/configure",
    "share": "actions/16/document-share", "sort": "actions/16/view-sort", "star": "actions/16/draw-star", "tab": "actions/16/tab-duplicate",
    "unzip": "actions/16/archive-extract", "up": "actions/16/go-up", "upload": "actions/16/document-open", "view_big": "actions/16/view-list-icons",
    "view_details": "actions/16/view-list-details", "view_list": "actions/16/view-list-text", "zip": "actions/16/archive-insert", "cloud": "places/16/folder-cloud",
}
# Los que Breeze no tiene, o tiene mucho más gruesos: líneas de 1 px y esquinas rectas, como los suyos. Con «cloud», dentro de su nube.
PROPIOS = {
    "menu": ("", "M2,3.5H14M2,8H14M2,12.5H14"),
    "drag": ("", "M3,5.5H13M3,8H13M3,10.5H13"),
    "box": ("", "M2.5,2.5H13.5V13.5H2.5Z"),
    "box_part": ("", "M2.5,2.5H13.5V13.5H2.5ZM5,8H11"),
    "box_all": ("", "M2.5,2.5H13.5V13.5H2.5ZM4.8,8.2L7,10.4L11.2,6"),
    "server": ("", "M2.5,2.5H13.5V13.5H2.5ZM2.5,6.2H13.5M2.5,9.8H13.5M10,4.35H12M10,8H12M10,11.65H12"),
    "cloud_ok": ("cloud", "M5.4,8.9L7.3,10.6L10.6,7"),
    "cloud_up": ("cloud", "M8,11V6M5.9,8.1L8,6L10.1,8.1"),
    "cloud_wait": ("cloud", "M7.5,5.6V9H10.6"),
    "cloud_alert": ("cloud", "M7.8,5V8.6M7.8,9.7V10.9"),
}
# Breeze dibuja con líneas de 1 de 16, que a 24 dp son 1,5. Con este borde quedan en 1,8, como los iconos que había.
GROSOR = 0.2


def leer(archivo):
    for _ in range(5):
        texto = archivo.read_text(encoding="utf-8")
        if texto.lstrip().startswith("<"):
            return texto
        archivo = archivo.parent / texto.strip()
    raise SystemExit(f"Demasiados enlaces: {archivo}")


def color(valor, opacidad):
    valor = valor.strip().lower()
    valor = {"black": "#000000", "white": "#ffffff"}.get(valor, valor)
    m = re.fullmatch(r"#([0-9a-f])([0-9a-f])([0-9a-f])", valor)
    if m:
        valor = "#" + "".join(c * 2 for c in m.groups())
    if not re.fullmatch(r"#[0-9a-f]{6}", valor):
        raise SystemExit(f"Color desconocido: {valor}")
    return f"#{round(max(0, min(1, opacidad)) * 255):02X}{valor[1:].upper()}"


def preparar(texto):
    """Resuelve lo que picosvg no entiende: las clases de color de KDE."""
    clases = dict(re.findall(r"\.(ColorScheme-\w+)\s*\{\s*color:\s*(#[0-9a-fA-F]+)", texto))
    texto = re.sub(r"<style.*?</style>", "", texto, flags=re.S)
    # «matrix(1-1 0…)» es válido, pero picosvg quiere separadores.
    texto = re.sub(r'(ransform=")([^"]*)"', lambda m: m[1] + re.sub(r"(?<=[\d.])-", " -", m[2]) + '"', texto)

    def elemento(m):
        e = m[0]
        clase = re.search(r'class="(ColorScheme-\w+)"', e)
        tono = clases.get(clase[1]) if clase else None
        tono = tono or (re.search(r'\bcolor[=:]"?\s*(#[0-9a-fA-F]+)', e) or [None, "#232629"])[1]
        e = e.replace("currentColor", tono)
        return re.sub(r'\sclass="[^"]*"', "", e)

    texto = re.sub(r"<(?!/|!|\?)[^>]*>", elemento, texto, flags=re.S)
    texto = re.sub(r'(["\':;\s])(-?[\d.]+)px(?=["\';\s])', r"\1\2", texto)
    sobra = r"(?:metadata|title|desc|sodipodi:[\w-]+|inkscape:[\w-]+)"
    texto = re.sub(rf"<({sobra})\b(?:[^>]*[^/>])?>.*?</\1\s*>", "", texto, flags=re.S)
    return re.sub(rf"<{sobra}\b[^>]*/>", "", texto)


def trazos(texto, lado=64):
    """Lista de (datos, relleno, regla) con todo resuelto: formas a trazos, grupos, transformaciones y degradados."""
    svg = SVG.fromstring(preparar(texto)).topicosvg(allow_text=False)
    raiz = svg.svg_root
    vb = [float(x) for x in raiz.get("viewBox").split()]
    assert abs(vb[2] - vb[3]) < 0.01, vb
    # Algunos empiezan más abajo o están en milímetros: se llevan a su sitio y a su tamaño.
    if vb != [0, 0, lado, lado]:
        svg = SVG.fromstring(re.sub(r"<svg\b([^>]*)>(.*)</svg>", rf'<svg\1><g transform="scale({lado / vb[2]:.8g}) translate({-vb[0]:g} {-vb[1]:g})">\2</g></svg>',
                                    re.sub(r'viewBox="[^"]*"', 'viewBox="0 0 %d %d"' % (lado, lado), preparar(texto)), flags=re.S)).topicosvg(allow_text=False)
        raiz = svg.svg_root
    degradados = {g.get("id"): g for g in raiz.iter() if str(g.tag).endswith("Gradient")}
    lista = []

    def visitar(nodo, opacidad):
        for h in nodo:
            etiqueta = str(h.tag).split("}")[-1]
            propia = opacidad * float(h.get("opacity", 1))
            if etiqueta == "g":
                visitar(h, propia)
            elif etiqueta == "path":
                propia *= float(h.get("fill-opacity", 1))
                relleno = h.get("fill", "#000000")
                if relleno == "none" or propia <= 0:
                    continue
                m = re.fullmatch(r"url\(#(.+)\)", relleno)
                if m:
                    relleno = degradado(degradados[m[1]], propia)
                    if relleno is None:
                        continue
                else:
                    relleno = color(relleno, propia)
                lista.append((h.get("d"), relleno, h.get("fill-rule", "nonzero")))

    visitar(raiz, 1.0)
    return lista


def degradado(g, opacidad):
    paradas = []
    for p in g:
        estilo = dict(x.split(":", 1) for x in (p.get("style") or "").split(";") if ":" in x)
        tono = p.get("stop-color") or estilo.get("stop-color", "#000000")
        o = float(p.get("stop-opacity") or estilo.get("stop-opacity", 1))
        pos = p.get("offset", "0")
        paradas.append((float(pos[:-1]) / 100 if pos.endswith("%") else float(pos), color(tono, o * opacidad)))
    if not paradas:
        return None
    matriz = [float(x) for x in re.findall(r"-?[\d.]+(?:e-?\d+)?", g.get("gradientTransform") or "")] or [1, 0, 0, 1, 0, 0]
    a, b, c, d, e, f = matriz

    def punto(x, y):
        return f"{a * x + c * y + e:.4g}", f"{b * x + d * y + f:.4g}"

    v = lambda n, por=0: float(g.get(n, por))
    if str(g.tag).endswith("linearGradient"):
        x1, y1 = punto(v("x1"), v("y1"))
        x2, y2 = punto(v("x2"), v("y2"))
        donde = f'android:type="linear" android:startX="{x1}" android:startY="{y1}" android:endX="{x2}" android:endY="{y2}"'
    else:
        cx, cy = punto(v("cx"), v("cy"))
        donde = f'android:type="radial" android:centerX="{cx}" android:centerY="{cy}" android:gradientRadius="{v("r") * abs(a * d - b * c) ** 0.5:.4g}"'
    return donde, paradas


def dibujo(lista, nota):
    degradados = any(isinstance(r, tuple) for _, r, _ in lista)
    aapt = ' xmlns:aapt="http://schemas.android.com/aapt"' if degradados else ""
    s = f'<?xml version="1.0" encoding="utf-8"?>\n<!-- {nota} -->\n<vector xmlns:android="http://schemas.android.com/apk/res/android"{aapt}\n' \
        '    android:width="64dp" android:height="64dp" android:viewportWidth="64" android:viewportHeight="64">\n'
    for d, relleno, regla in lista:
        par = ' android:fillType="evenOdd"' if regla == "evenodd" else ""
        if isinstance(relleno, str):
            s += f'    <path android:pathData="{d}" android:fillColor="{relleno}"{par} />\n'
        else:
            donde, paradas = relleno
            s += f'    <path android:pathData="{d}"{par}>\n        <aapt:attr name="android:fillColor">\n            <gradient {donde}>\n'
            s += "".join(f'                <item android:offset="{o:g}" android:color="{c}" />\n' for o, c in paradas)
            s += "            </gradient>\n        </aapt:attr>\n    </path>\n"
    return s + "</vector>\n"


def main(icons):
    icons = Path(icons)
    credito = "De Breeze Icons, de KDE (LGPL-3.0 o posterior), convertido con scripts/breeze.py: "
    for nombre, origen in TIPOS.items():
        (SALIDA / f"bz_{nombre}.xml").write_text(dibujo(trazos(leer(icons / "mimetypes/64" / f"{origen}.svg")), credito + origen), encoding="utf-8")
    # La carpeta va en dos partes: el fondo, que se pinta del color elegido, y las sombras de encima.
    base = trazos(leer(icons / "places/64/folder-blue.svg"))
    (SALIDA / "bz_folder.xml").write_text(dibujo([(base[0][0], "#FFFFFFFF", base[0][2])], credito + "folder"), encoding="utf-8")
    (SALIDA / "bz_folder_shade.xml").write_text(dibujo(base[1:], credito + "folder"), encoding="utf-8")
    for nombre, origen in CARPETAS.items():
        todo = trazos(leer(icons / "places/64" / f"{origen}.svg"))
        (SALIDA / f"bz_folder_{nombre}.xml").write_text(dibujo(todo[len(base):], credito + origen), encoding="utf-8")
    for nombre, origen in ACCIONES.items():
        # Lo que es medio transparente es un relleno de adorno: en un solo color taparía el dibujo.
        datos = [(d, regla) for d, tono, regla in trazos(leer(icons / f"{origen}.svg"), 16) if tono.startswith("#FF")]
        (SALIDA / f"ic_{nombre}.xml").write_text(accion(datos, "", credito + origen.split("/")[-1]), encoding="utf-8")
    for nombre, (dentro, linea) in PROPIOS.items():
        datos = [(d, regla) for d, _, regla in trazos(leer(icons / f"{ACCIONES[dentro]}.svg"), 16)] if dentro else []
        (SALIDA / f"ic_{nombre}.xml").write_text(accion(datos, linea, "Dibujo propio con el estilo de Breeze. Lo escribe scripts/breeze.py"), encoding="utf-8")


def accion(rellenos, linea, nota):
    """Un icono de botón, blanco: el color lo pone la app."""
    s = f'<?xml version="1.0" encoding="utf-8"?>\n<!-- {nota} -->\n<vector xmlns:android="http://schemas.android.com/apk/res/android" android:width="24dp" android:height="24dp"\n' \
        '    android:viewportWidth="16" android:viewportHeight="16">\n'
    for d, regla in rellenos:
        par = ' android:fillType="evenOdd"' if regla == "evenodd" else ""
        s += f'    <path android:pathData="{d}" android:fillColor="#FFFFFF" android:strokeColor="#FFFFFF" android:strokeWidth="{GROSOR}"{par} />\n'
    if linea:
        s += f'    <path android:pathData="{linea}" android:strokeColor="#FFFFFF" android:strokeWidth="{1 + GROSOR}" />\n'
    return s + "</vector>\n"


if __name__ == "__main__":
    if len(sys.argv) != 2:
        sys.exit(__doc__)
    main(sys.argv[1])
