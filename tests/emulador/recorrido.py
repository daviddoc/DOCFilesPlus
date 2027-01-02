"""Recorre la app en un emulador, comprueba los archivos por fuera y guarda capturas."""
import base64, hashlib, http.server, io, json, os, re, subprocess, sys, threading, time
import xml.etree.ElementTree as ET

from PIL import Image

APP = "es.doc.docfilesplus"
BASE = "/sdcard/Download/DOCFiles-pruebas"
OUT = "capturas"
os.makedirs(OUT, exist_ok=True)
failed = []
n = 0


def adb(*a, check=False):
    return subprocess.run(["adb", *a], capture_output=True, text=True, check=check).stdout


def sh(cmd):
    return adb("shell", cmd).strip()


def shot(name):
    global n
    n += 1
    png = subprocess.run(["adb", "exec-out", "screencap", "-p"], capture_output=True).stdout
    open(f"{OUT}/{n:02}-{name}.png", "wb").write(png)
    # En pequeño también en el registro, para verlas sin descargar nada.
    image = Image.open(io.BytesIO(png)).convert("RGB")
    image.thumbnail((900, 900))
    data = io.BytesIO()
    image.save(data, "JPEG", quality=55)
    text = base64.b64encode(data.getvalue()).decode()
    for i in range(0, len(text), 4000):
        print(f"@@{n:02}-{name}@{text[i:i + 4000]}", flush=True)


def nodes():
    for _ in range(5):
        # Si la pantalla no para de cambiar no se puede leer, y valdría la lectura anterior.
        sh("rm -f /sdcard/ui.xml; uiautomator dump /sdcard/ui.xml")
        text = adb("exec-out", "cat", "/sdcard/ui.xml")
        try:
            found = [e.attrib for e in ET.fromstring(text).iter("node")]
            wait = [e for e in found if e["text"] == "Wait"]
            # El aviso de que otra app del emulador no responde. Los nuestros saldrían en el registro.
            if wait and not any("DOCFiles" in e["text"] for e in found if "responding" in e["text"]):
                x1, y1, x2, y2 = map(int, re.findall(r"\d+", wait[0]["bounds"]))
                sh(f"input tap {(x1 + x2) // 2} {(y1 + y2) // 2}")
                time.sleep(2)
                continue
            return found
        except ET.ParseError:
            time.sleep(1)
    return []


def find(label, part=False, wait=12, last=False):
    end = time.time() + wait
    while True:
        hits = [a for a in nodes() for v in (a["text"], a["content-desc"])
                if v and (label.lower() in v.lower() if part else v.lower() == label.lower())]
        if hits:
            return hits[-1 if last else 0]
        if time.time() > end:
            return None
        time.sleep(0.5)


def tap(label, long=False, **k):
    a = find(label, **k)
    if a is None:
        raise RuntimeError(f"no aparece «{label}»; se ve: {[x['text'] or x['content-desc'] for x in nodes() if x['text'] or x['content-desc']]}")
    x1, y1, x2, y2 = map(int, re.findall(r"\d+", a["bounds"]))
    x, y = (x1 + x2) // 2, (y1 + y2) // 2
    sh(f"input swipe {x} {y} {x} {y} 800" if long else f"input tap {x} {y}")
    time.sleep(0.8)


def down():
    """Baja del todo una pantalla más larga que el móvil."""
    for _ in range(3):
        sh("input swipe 500 1500 500 400 300")
    time.sleep(1)


def write(text):
    sh(f"input text '{text}'")
    time.sleep(0.4)


def close_keyboard():
    if "mInputShown=true" in sh("dumpsys input_method | grep mInputShown"):
        sh("input keyevent 4")
        time.sleep(1)


def ok(what, value, detail=""):
    print(("ok     " if value else "FALLO  ") + what, "" if value else detail, flush=True)
    if not value:
        failed.append(what)


# Para repetir solo algunos pasos: SOLO="rar,docpdf". Los dos primeros preparan la app.
SOLO = {s.strip() for s in os.environ.get("SOLO", "").split(",") if s.strip()}


def step(name):
    def run(f):
        if SOLO and name not in SOLO | {"inicio-sin-conectar", "sin-permiso"}:
            return
        try:
            f()
            shot(name)
        except Exception as e:
            shot("fallo-" + name)
            ok(name, False, str(e))
            home()
    return run


def home():
    sh(f"am force-stop {APP}")
    sh(f"am start -W -n {APP}/.MainActivity")
    time.sleep(3)


def pruebas():
    home()
    tap("Barra lateral")
    tap("Móvil")
    tap("Download")
    tap("DOCFiles-pruebas")
    assert find("carpeta")


def until(test, wait=20):
    end = time.time() + wait
    while time.time() < end:
        if test():
            return True
        time.sleep(0.5)
    return False


exists = lambda p: sh(f"[ -e '{BASE}/{p}' ] && echo si") == "si"
read = lambda p: sh(f"cat '{BASE}/{p}'")

apk = sys.argv[1]
print(adb("install", "-r", apk))
print(adb("install", "-r", "tests/emulador/oficina/build/outputs/apk/debug/oficina-debug.apk"))
sh("appops set com.microsoft.office.word MANAGE_EXTERNAL_STORAGE allow")
adb("root")
time.sleep(4)
adb("wait-for-device")
adb("logcat", "-c")
# El lanzador del emulador a veces se bloquea y su aviso taparía la app. Los nuestros se ven en el registro.
sh("settings put global hide_error_dialogs 1; input keyevent 4")
time.sleep(20)
sh(f"rm -rf {BASE}; mkdir -p {BASE}/carpeta/dentro {BASE}/destino")
for name, text in [("uno.md", "contenido uno"), ("dos.md", "contenido dos"), ("Tres.TXT", "contenido tres"),
                   ("carpeta/cuatro.md", "contenido cuatro"), ("carpeta/dentro/cinco.md", "contenido cinco")]:
    sh(f"echo '{text}' > {BASE}/{name}")
adb("push", os.path.join(os.path.dirname(__file__), "cifrado.rar"), f"{BASE}/cifrado.rar")
home()


@step("inicio-sin-conectar")
def _():
    ok("arranca y ofrece conectar OneDrive", find("Conectar", wait=30))


@step("sin-permiso")
def _():
    tap("Barra lateral")
    shot("barra-lateral")
    tap("Móvil")
    ok("pide permiso para ver el móvil", find("Dar permiso"))


sh(f"appops set {APP} MANAGE_EXTERNAL_STORAGE allow")
sh(f"pm grant {APP} android.permission.POST_NOTIFICATIONS")


@step("carpeta")
def _():
    pruebas()


@step("comprimir")
def _():
    pruebas()
    tap("carpeta", long=True)
    tap("uno.md", long=True)
    shot("seleccion")
    shot("barra-con-comprimir")
    tap("Más opciones", last=True)
    tap("Comprimir…")
    tap("Contraseña (opcional)")
    write("clave")
    shot("dialogo-comprimir")
    tap("Comprimir", last=True)
    ok("crea el ZIP", until(lambda: exists("DOCFiles-pruebas.zip")))
    ok("el ZIP está cifrado y completo", "cinco" in sh(f"unzip -l {BASE}/DOCFiles-pruebas.zip"))


@step("extraer")
def _():
    tap("DOCFiles-pruebas.zip")
    ok("pide la contraseña", find("Contraseña"))
    tap("Contraseña")
    write("mala")
    tap("Entrar")
    ok("avisa si la contraseña está mal", find("no es correcta", part=True))
    shot("mala")
    tap("Contraseña")
    write("clave")
    tap("Entrar")
    ok("entra en el ZIP como en una carpeta", find("carpeta") and find("uno.md") and find("DOCFiles-pruebas.zip"))
    shot("dentro-del-zip")
    tap("carpeta")
    tap("dentro")
    tap("cinco.md")
    ok("dentro se ve sin sacarlo", find("contenido cinco", part=True, wait=15), str([x["text"] for x in nodes()]))
    shot("vista-desde-zip")
    tap("Cerrar la vista previa")
    tap("cinco.md", long=True)
    tap("Extraer")
    ok("saca solo un archivo", until(lambda: exists("cinco.md")) and read("cinco.md") == "contenido cinco")
    sh(f"rm {BASE}/cinco.md")
    tap("Subir una carpeta")
    tap("Subir una carpeta")
    tap("Extraer todo")
    ok("trae varios elementos sueltos y lo pregunta", find("sueltos", part=True, wait=20))
    tap("En una carpeta")
    ok("extrae con la contraseña", until(lambda: exists("DOCFiles-pruebas/carpeta/dentro/cinco.md")))
    ok("contenido intacto", read("DOCFiles-pruebas/carpeta/dentro/cinco.md") == "contenido cinco")


@step("7z")
def _():
    pruebas()
    tap("dos.md", long=True)
    tap("Más opciones", last=True)
    tap("Comprimir…")
    tap("7Z")
    tap("Contraseña (opcional)")
    write("abc")
    tap("Comprimir", last=True)
    ok("crea el 7Z", until(lambda: exists("dos.7z")))
    sh(f"rm {BASE}/dos.md")
    pruebas()
    tap("dos.7z")
    tap("Contraseña")
    write("abc")
    tap("Entrar")
    ok("entra en el 7Z", find("dos.md") and find("Extraer todo"))
    tap("Extraer todo")
    ok("extrae el 7Z", until(lambda: exists("dos.md")) and read("dos.md") == "contenido dos")


@step("partes")
def _():
    sh(f"mkdir -p {BASE}/troceado; head -c 2500000 /dev/urandom > {BASE}/troceado/datos.bin")
    total = sh(f"md5sum {BASE}/troceado/datos.bin").split()[0]
    pruebas()
    tap("troceado", long=True)
    tap("Más opciones", last=True)
    tap("Comprimir…")
    tap("Normal")
    tap("Máximo")
    tap("En un solo archivo")
    tap("Otro tamaño…")
    tap("Tamaño de cada parte, en MB")
    write("1")
    close_keyboard()
    shot("dialogo-partes")
    tap("Comprimir", last=True)
    ok("crea las tres partes", until(lambda: exists("troceado.zip.003"), 40), sh(f"ls {BASE}"))
    ok("ninguna pasa de 1 MB", sh(f"stat -c %s {BASE}/troceado.zip.001") == "1048576", sh(f"ls -l {BASE}"))
    ok("sin restos", until(lambda: not sh(f"find {BASE} -name '.docfiles-parte*'"), 10))
    for n in (1, 2, 3):
        adb("pull", f"{BASE}/troceado.zip.00{n}", f"/tmp/troceado.zip.00{n}")
    sh(f"rm -r {BASE}/troceado")
    pruebas()
    tap("troceado.zip.002")
    ok("entra tocando cualquier parte", find("Extraer todo", wait=20))
    tap("Extraer todo")
    ok("extrae de las partes", until(lambda: exists("troceado/datos.bin"), 40), sh(f"ls {BASE}"))
    ok("contenido intacto", sh(f"md5sum {BASE}/troceado/datos.bin").split()[0] == total)
    sh(f"rm -r {BASE}/troceado {BASE}/troceado.zip.*")


@step("rar")
def _():
    pruebas()
    before = set(sh(f"ls {BASE}").split())
    tap("cifrado.rar")
    ok("el RAR pide contraseña", find("Contraseña"))
    tap("Contraseña")
    write("password")
    tap("Entrar")
    ok("entra en el RAR", find("Extraer todo"))
    shot("dentro-del-rar")
    tap("Extraer todo")
    ok("trae varios elementos sueltos y lo pregunta", find("sueltos", part=True, wait=20))
    tap("En una carpeta")
    ok("extrae el RAR", until(lambda: set(sh(f"ls {BASE}").split()) - before), sh(f"ls -R {BASE}"))


def at(a):
    x1, y1, x2, y2 = map(int, re.findall(r"\d+", a["bounds"]))
    return (x1 + x2) // 2, (y1 + y2) // 2


@step("tar")
def _():
    os.makedirs("/tmp/tar/fotos", exist_ok=True)
    open("/tmp/tar/fotos/leeme.md", "w").write("hola tar")
    for name, how in [("copia.tar", "cf"), ("copia2.tar.gz", "czf")]:
        subprocess.run(["tar", how, "/tmp/" + name, "-C", "/tmp/tar", "."], check=True)
        adb("push", "/tmp/" + name, f"{BASE}/{name}")
        pruebas()
        tap(name)
        ok(f"entra en {name}", find("Extraer todo"))
        tap("fotos")
        tap("leeme.md")
        ok(f"{name}: se ve lo que hay dentro", find("hola tar", part=True, wait=15))
        tap("Cerrar la vista previa")
        tap("Subir una carpeta")
        tap("Extraer todo")
        ok(f"{name}: se extrae", until(lambda: exists("fotos/leeme.md")), sh(f"ls {BASE}"))
        sh(f"rm -r {BASE}/fotos {BASE}/{name}")


@step("targz-zst-y-comprobar")
def _():
    os.makedirs("/tmp/mas/album", exist_ok=True)
    open("/tmp/mas/album/nota.md", "w").write("hola zst")
    subprocess.run("tar -C /tmp/mas -cf - album | zstd -qf -o /tmp/mas.tar.zst", shell=True, check=True)
    subprocess.run(["tar", "cJf", "/tmp/mas.tar.xz", "-C", "/tmp/mas", "album"], check=True)
    for name in ["mas.tar.zst", "mas.tar.xz"]:
        adb("push", "/tmp/" + name, f"{BASE}/{name}")
        pruebas()
        tap(name)
        ok(f"entra en {name}", find("Extraer todo", wait=20))
        tap("Extraer todo")
        ok(f"{name}: se extrae", until(lambda: exists("album/nota.md"), 40) and read("album/nota.md") == "hola zst", sh(f"ls {BASE}"))
        sh(f"rm -r {BASE}/album {BASE}/{name}")
    sh(f"mkdir -p {BASE}/album; echo 'hola tgz' > {BASE}/album/nota.md")
    pruebas()
    tap("album", long=True)
    tap("Más opciones", last=True)
    tap("Comprimir…")
    tap("TAR.GZ")
    ok("el TAR.GZ no ofrece contraseña ni partes", find("Contraseña (opcional)", wait=1) is None and find("En un solo archivo", wait=1) is None)
    shot("dialogo-targz")
    tap("Comprimir", last=True)
    ok("crea el TAR.GZ", until(lambda: exists("album.tar.gz"), 40), sh(f"ls {BASE}"))

    def check(name, password=None):
        pruebas()
        tap(name, long=True)
        tap("Más opciones", last=True)
        tap("Comprobar")
        if password:
            tap("Contraseña", wait=20)
            write(password)
            tap("Comprobar", last=True)

    check("album.tar.gz")
    ok("comprueba el TAR.GZ", find("está bien", part=True, wait=30))
    shot("comprobado")
    sh(f"head -c 40 {BASE}/album.tar.gz > {BASE}/roto.tar.gz")
    check("roto.tar.gz")
    ok("avisa de que está roto", find("No se ha podido hacer", wait=30))
    check("cifrado.rar", "password")
    ok("comprueba un RAR con contraseña", find("está bien", part=True, wait=30))
    sh(f"rm -r {BASE}/album {BASE}/album.tar.gz {BASE}/roto.tar.gz")


def patched(source, target):
    """DOCPDF con dos arreglos solo para la prueba: pide el complemento como lo ofrece Capacitor y se deja leer el archivo recibido."""
    import zipfile
    with zipfile.ZipFile(source) as a, zipfile.ZipFile("/tmp/sin-firmar.apk", "w") as b:
        for info in a.infolist():
            data = a.read(info)
            if info.filename.startswith("META-INF/") and info.filename.endswith((".SF", ".RSA", ".MF")):
                continue
            if info.filename == "assets/public/index.html":
                page = data.decode()
                assert page.count('C.registerPlugin ? C.registerPlugin("OpenWith") : null') == 1 and page.count("connect-src https") == 1
                page = page.replace('C.registerPlugin ? C.registerPlugin("OpenWith") : null', "C.Plugins && C.Plugins.OpenWith")
                data = page.replace("connect-src https", "connect-src 'self' https").encode()
            b.writestr(info, data, info.compress_type)
    tools = sorted(__import__("glob").glob(os.environ["ANDROID_HOME"] + "/build-tools/*"))[-1]
    subprocess.run([tools + "/zipalign", "-f", "-p", "4", "/tmp/sin-firmar.apk", target], check=True)
    key = "/tmp/prueba.jks"
    subprocess.run(["keytool", "-genkeypair", "-keystore", key, "-storepass", "prueba1", "-keypass", "prueba1", "-alias", "a", "-dname", "CN=a", "-keyalg", "RSA"], check=True, capture_output=True)
    subprocess.run([tools + "/apksigner", "sign", "--ks", key, "--ks-pass", "pass:prueba1", target], check=True)


@step("docpdf")
def _():
    if "docpdf" not in SOLO:
        return  # Depende de otra app: solo si se pide.
    subprocess.run("curl -sSL -o /tmp/docpdf.apk https://github.com/daviddoc/DOCA_PDF_Editor/releases/download/latest/DOCPDF.apk", shell=True, check=True)
    for i in range(1, 4):
        Image.new("RGB", (600, 800), "#dbeafe").save(f"/tmp/informe{i}.pdf")
        adb("push", f"/tmp/informe{i}.pdf", f"{BASE}/informe{i}.pdf")
        sh(f"am broadcast -a android.intent.action.MEDIA_SCANNER_SCAN_FILE -d file://{BASE}/informe{i}.pdf")
    sh("content call --uri content://media --method scan_volume --arg external_primary")

    def result(what, name):
        time.sleep(14)
        shot("docpdf-" + what)
        seen = [x["text"] or x["content-desc"] for x in nodes()]
        ok(f"DOCPDF abre el archivo ({what})", not any("Choose a PDF" == s for s in seen) and any(name in s for s in seen), str([s for s in seen if s])[:300])
        log = adb("logcat", "-d", "-t", "3000")
        print("\n".join(l[:300] for l in log.splitlines() if re.search(r"Capacitor|chromium|UriGrants|act=android.intent.action.VIEW", l))[-5000:])
        sh("logcat -c")

    for version in ["publicado", "corregido"]:
        apk = "/tmp/docpdf.apk"
        if version == "corregido":
            adb("uninstall", "es.doc.docpdf")
            patched(apk, "/tmp/docpdf2.apk")
            apk = "/tmp/docpdf2.apk"
        print(adb("install", "-r", apk))
        # Control: el mismo archivo, entregado por Android y no por DOCFiles+.
        found = re.search(r"_id=(\d+)", sh("content query --uri content://media/external/file --projection _id:_display_name --where \"_display_name='informe1.pdf'\""))
        print(found)
        if found:
            print(sh(f"am start -a android.intent.action.VIEW -t application/pdf -d content://media/external/file/{found[1]} --grant-read-uri-permission -n es.doc.docpdf/.MainActivity"))
            result(version + ", desde Android", "informe1")
        sh("am force-stop es.doc.docpdf")
        pruebas()
        if version == "publicado":
            tap("informe2.pdf")
            tap("DOCPDF")
            if find("Just once", wait=3):
                tap("Just once")
        else:
            tap("informe2.pdf")
        result(version + ", desde DOCFiles+", "informe2")
        pruebas()
        tap("informe3.pdf")
        result(version + ", ya abierto", "informe3")


@step("ruta-deslizable")
def _():
    pruebas()
    tap("carpeta")
    tap("dentro")
    ok("entra en una subcarpeta", find("cinco.md"))
    shot("ruta")
    tap("DOCFiles-pruebas")
    ok("tocar la ruta sube varias carpetas de una vez", find("destino"))


@step("copiar-con-menu-de-carpetas")
def _():
    pruebas()
    tap("destino")
    tap("Subir una carpeta")
    tap("uno.md", long=True)
    shot("barra-seleccion")
    tap("Copiar", long=True)
    ok("sale el menú con pestañas e historial", find("Historial"))
    shot("menu-carpetas")
    tap("destino", last=True)
    ok("copia en la carpeta elegida", until(lambda: exists("destino/uno.md")) and exists("uno.md"))
    tap("Deshacer")
    ok("deshacer quita la copia", until(lambda: not exists("destino/uno.md")))


@step("icono-de-pegar")
def _():
    pruebas()
    tap("uno.md", long=True)
    tap("Copiar")
    tap("Tres.TXT", long=True)
    tap("Cortar")
    ok("el icono cuenta lo que lleva", find("Pegar: 2 elementos"))
    tap("destino")
    tap("Pegar: 2 elementos")
    shot("panel-pegar")
    tap("uno.md", last=True)
    ok("pega solo el tocado", until(lambda: exists("destino/uno.md")) and exists("Tres.TXT"))
    if find("Vaciar", wait=2):
        sh("input keyevent 4")
    tap("Pegar: 1 elemento", long=True)
    ok("la pulsación larga pega el resto", until(lambda: exists("destino/Tres.TXT") and not exists("Tres.TXT")))
    ok("al terminar, el icono desaparece", find("Pegar", part=True, wait=2) is None)
    sh(f"rm {BASE}/destino/uno.md")


@step("favoritos-arrastrar")
def _():
    home()
    tap("Barra lateral")
    tap("Móvil")
    tap("Más opciones")
    tap("Añadir a favoritos")
    home()
    tap("Barra lateral")
    stars = lambda: [x for x in nodes() if x["text"] in ("Móvil", "Download")]
    first = stars()
    x, y = at(first[0])
    x2, y2 = at(first[1])
    right = int(max(int(re.findall(r"\d+", a["bounds"])[2]) for a in nodes() if a["text"] == "Historial")) - 20
    sh(f"input swipe {right} {y} {right} {y2 + 10} 1200")
    time.sleep(1)
    after = stars()
    ok("arrastrar cambia el orden de los favoritos", after[0]["text"] == first[1]["text"], str([a["text"] for a in after]))
    x, y = at(after[0])
    x2, y2 = at(after[1])
    sh(f"input swipe {right} {y} {right} {y2 + 10} 1200")


@step("favoritos-menu")
def _():
    home()
    tap("Barra lateral")
    star = find("Download")
    tap("Download", long=True)
    option = find("Quitar de favoritos")
    ok("el menú sale junto al favorito", star and option and abs(at(star)[1] - at(option)[1]) < 500, str((star, option)))
    shot("menu-favorito")
    tap("Abrir en pestaña nueva")
    ok("se abre en una pestaña nueva", find("DOCFiles-pruebas"))
    tap("Barra lateral")
    tap("Cerrar la pestaña", last=True)
    tap("Download", long=True)
    tap("Cambiar el nombre del favorito")
    write("Bajadas")
    tap("Guardar")
    ok("el favorito cambia de nombre", find("Bajadas"))
    shot("favorito-renombrado")
    tap("Bajadas", long=True)
    tap("Cambiar el nombre del favorito")
    tap("El de la carpeta")
    tap("Download", long=True)
    tap("Quitar de favoritos")
    ok("se quita de favoritos", until(lambda: find("Download", wait=1) is None, 5))
    sh("input keyevent 4")
    home()
    tap("Barra lateral")
    tap("Móvil")
    tap("Download")
    tap("Más opciones")
    tap("Añadir a favoritos")


@step("borrar-para-siempre")
def _():
    sh(f"mkdir -p {BASE}/fuera/dentro; echo x > {BASE}/fuera/dentro/a.md; echo y > {BASE}/fuera.md")
    pruebas()
    tap("fuera", long=True)
    tap("Borrar", long=True)
    ok("pregunta antes", find("¿Borrar para siempre?") and exists("fuera/dentro/a.md"))
    shot("para-siempre")
    tap("Cancelar")
    ok("cancelar no borra", exists("fuera/dentro/a.md"))
    tap("Borrar", long=True)
    tap("Borrar", last=True)
    ok("borra la carpeta entera", until(lambda: not exists("fuera")))
    ok("y nada más", exists("fuera.md"))
    tap("Barra lateral")
    tap("Papelera")
    ok("no pasa por la papelera", find("fuera", wait=3) is None)
    sh(f"rm {BASE}/fuera.md")


@step("ayuda")
def _():
    pruebas()
    tap("Más opciones")
    tap("Ajustes")
    down()
    tap("Ayuda")
    ok("enseña los temas", find("Primeros pasos") and find("Pulsaciones largas"))
    shot("ayuda-temas")
    tap("Buscar en la ayuda")
    write("versiones")
    ok("encuentra el apartado", find("Cuando hay dos versiones"))
    shot("ayuda-buscar")
    tap("Cuando hay dos versiones")
    ok("abre su página por ese apartado", find("Cuando hay dos versiones", wait=20) and find("Editar y subir"))
    time.sleep(2)
    shot("ayuda-pagina")
    sh("input keyevent 4")
    ok("atrás vuelve a los temas", find("Buscar en la ayuda", part=True) or find("versiones"))


@step("renombrar-varios")
def _():
    pruebas()
    tap("uno.md", long=True)
    tap("dos.md", long=True)
    tap("Cambiar el nombre")
    tap("Añadir paso")
    tap("Plantilla")
    tap("Número 001")
    time.sleep(1)
    shot("vista-previa")
    tap("Cambiar 2")
    names = lambda: sorted(x for x in sh(f"ls {BASE}").split() if x.endswith(".md"))
    ok("cambia varios nombres", until(lambda: "dos.md" not in names() and "uno.md" not in names()), str(names()))
    shot("renombrados")
    tap("Deshacer")
    ok("deshacer devuelve los nombres", until(lambda: {"uno.md", "dos.md"} <= set(names())), str(names()))


@step("borrar-y-recuperar")
def _():
    pruebas()
    tap("uno.md", long=True)
    tap("Borrar")
    ok("va a la papelera", until(lambda: not exists("uno.md")))
    tap("Barra lateral")
    tap("Papelera")
    shot("papelera")
    tap("uno.md")
    tap("Recuperar")
    ok("se recupera intacto", until(lambda: exists("uno.md")) and read("uno.md") == "contenido uno")


@step("abrir-local")
def _():
    sh(f"echo 'texto de prueba' > {BASE}/nota.txt")
    pruebas()
    tap("nota.txt")
    time.sleep(3)
    shot("abriendo")
    texts = [x["text"] for x in nodes()]
    ok("pregunta con qué app y cuántas veces", all(any(w in t for t in texts) for w in ["Editor de prueba", "HTML Viewer", "Solo una vez", "Siempre"]), str(texts))
    tap("Editor de prueba")
    tap("Solo una vez")
    ok("otra app abre el archivo", find("Editor: texto de prueba", part=True), sh("dumpsys activity activities | grep -m1 ResumedActivity"))
    pruebas()
    tap("nota.txt")
    ok("solo una vez: vuelve a preguntar", find("Siempre"))
    shot("siempre-o-una-vez")
    tap("HTML Viewer")
    tap("Siempre")
    front = lambda: next((l for l in sh("dumpsys activity activities").splitlines() if "ResumedActivity" in l), "")
    ok("abre con la elegida", until(lambda: "htmlviewer" in front(), 10) and find("texto de prueba", part=True), front())
    shot("elegida-siempre")
    pruebas()
    tap("nota.txt")
    ok("siempre: ya no pregunta", until(lambda: "htmlviewer" in front(), 10), front())
    shot("sin-preguntar")
    pruebas()
    tap("nota.txt", long=True)
    tap("Más opciones")
    tap("Abrir con…")
    ok("se puede cambiar", find("Solo una vez") and find("Editor de prueba"))


@step("recibir")
def _():
    """Lo que llega con «Abrir con» desde un navegador: uno a la vista en Descargas y otro privado suyo."""
    sh(f"rm -rf /sdcard/Download/material* '/sdcard/Download/Material del curso'*")
    import zipfile
    with zipfile.ZipFile("/tmp/material.zip", "w") as z:
        z.writestr("uno.txt", "del material"); z.writestr("dos.txt", "dos")
    adb("push", "/tmp/material.zip", "/sdcard/Download/material.zip")
    offers = sh("cmd package query-activities --brief -a android.intent.action.VIEW -c android.intent.category.DEFAULT -t application/zip -d content://x/1")
    ok("sale en «Abrir con» de los comprimidos", APP in offers, offers)
    pictures = sh("cmd package query-activities --brief -a android.intent.action.VIEW -c android.intent.category.DEFAULT -t image/png -d content://x/1")
    ok("y no en el de las fotos", APP not in pictures, pictures)
    ok("y sale una sola vez", offers.count(APP + "/") == 1, offers)
    sh("content call --uri content://media --method scan_volume --arg external_primary")
    until(lambda: "material.zip" in sh("content query --uri content://media/external/file --projection _id:_display_name --where \"_display_name='material.zip'\""))
    number = re.search(r"_id=(\d+)", sh("content query --uri content://media/external/file --projection _id:_display_name --where \"_display_name='material.zip'\""))[1]
    send = lambda: sh(f"am start -a android.intent.action.VIEW -t application/zip -d content://media/external/file/{number} -n {APP}/.MainActivity")
    home()
    send()
    ok("pregunta qué hacer", find("Explorar") and find("Extraer en «Download»") and find("Copiar a…") and find("Ver en su carpeta"))
    shot("recibido")
    tap("Explorar")
    ok("se explora sin extraerlo", find("uno.txt") and not sh("ls -d /sdcard/Download/material 2>/dev/null"))
    tap("Subir una carpeta")
    ok("subir lleva a su carpeta", find("material.zip"))
    send()
    tap("Extraer en «Download»")
    ok("dice que solo trae archivos sueltos", find("«material.zip» solo trae archivos sueltos", wait=15))
    tap("En una carpeta")
    ok("se extrae en su carpeta", until(lambda: sh("cat /sdcard/Download/material/uno.txt") == "del material"))
    sh("rm -r /sdcard/Download/material")
    pruebas()
    tap("destino")
    send()
    tap("Extraer en…")
    ok("ofrece carpetas", find("Extraer 1 archivo") and find("En otra carpeta") and find("Historial"))
    shot("extraer-en")
    tap("Extraer aquí: destino")
    tap("En una carpeta", wait=15)
    ok("se extrae en la elegida", until(lambda: exists("destino/material/dos.txt")), sh(f"ls {BASE}/destino"))
    # Uno que solo puede leer la otra app: no se ve en el dispositivo y hay que copiarlo.
    home()
    sh("am start -n com.microsoft.office.word/es.doc.oficina.Navegador")
    ok("recibe uno privado de la otra app", find("Material del curso.zip", part=True) and find("Ver en su carpeta", wait=1) is None)
    tap("Explorar")
    tap("leeme.txt")
    ok("se ve lo que hay dentro", find("desde el navegador", part=True, wait=15))
    pruebas()
    tap("destino")
    sh("am start -n com.microsoft.office.word/es.doc.oficina.Navegador")
    tap("Copiar a…")
    tap("Pegar aquí: destino")
    ok("se copia a la carpeta elegida", until(lambda: exists("destino/Material del curso.zip")), sh(f"ls {BASE}/destino"))
    sh("am start -n com.microsoft.office.word/es.doc.oficina.Navegador")
    tap("Extraer en…")
    sh("input keyevent 4")
    tap("Subir una carpeta")
    tap("carpeta")
    tap("Por extraer", part=True, long=True)
    tap("En una carpeta", wait=15)
    ok("o se extrae en cualquier otra con el icono de extraer", until(lambda: exists("carpeta/Material del curso/leeme.txt")), sh(f"ls {BASE}/carpeta"))
    # Una dirección que apunta dentro de DOCFiles+ no se abre.
    home()
    sh(f"am start -a android.intent.action.VIEW -t application/zip -d file:///data/data/{APP}/shared_prefs/ajustes.xml -n {APP}/.MainActivity")
    ok("no se puede pedir algo privado de la app", find("No se puede abrir esa dirección", part=True) and find("Copiar a…", wait=1) is None)
    tap("Aceptar")
    sh(f"rm -rf /sdcard/Download/material* {BASE}/destino/* '{BASE}/carpeta/Material del curso'")


@step("compartir")
def _():
    share = lambda mode: sh(f"am start -n com.microsoft.office.word/es.doc.oficina.Navegador --es modo {mode}")
    sh("rm -f /sdcard/Download/Foto* '/sdcard/Download/Una nota'* '/sdcard/Download/Un libro'*")
    for kind in ["text/plain", "image/jpeg", "application/epub+zip"]:
        offers = sh(f"cmd package query-activities --brief -a android.intent.action.SEND -c android.intent.category.DEFAULT -t {kind}")
        ok(f"sale en Compartir: {kind}", APP in offers, offers)
    pruebas()
    tap("destino")
    share("texto")
    ok("propone la primera línea como nombre", find("Una nota desde otra app.txt") and find("segunda línea", part=True))
    shot("texto-compartido")
    tap("Guardar en…")
    ok("ofrece carpetas", find("Copiar 1 elemento") and find("En otra carpeta"))
    tap("Pegar aquí: destino")
    ok("guarda el texto entero", until(lambda: read("destino/Una nota desde otra app.txt") == "Una nota desde otra app\nsegunda línea"), sh(f"ls {BASE}/destino"))
    share("texto")
    tap("En «Download»")
    ok("o en Descargas, a un toque", until(lambda: "segunda" in sh("cat '/sdcard/Download/Una nota desde otra app.txt'")))
    share("texto")
    tap("En «Download»")
    ok("no pisa el que ya había", find("Conservar los dos"))
    tap("Conservar los dos")
    ok("se guardan los dos", until(lambda: len(sh("ls /sdcard/Download | grep 'Una nota'").splitlines()) == 2), sh("ls /sdcard/Download"))
    share("libro")
    ok("un libro se puede guardar", find("Un libro.epub", part=True) and find("Guardar en «Download»") and find("Explorar", wait=1) is None)
    shot("libro-compartido")
    tap("Guardar en «Download»")
    ok("llega entero", until(lambda: sh("cat '/sdcard/Download/Un libro.epub'") == "un libro"))
    pruebas()
    tap("destino")
    share("fotos")
    ok("cuenta las fotos", find("3 archivos", part=True))
    tap("Copiar a…")
    tap("Pegar aquí: destino")
    ok("se copian todas, aunque se llamen igual", until(lambda: len(sh(f"ls {BASE}/destino | grep '^Foto.*jpg$'").splitlines()) == 3), sh(f"ls {BASE}/destino"))
    ok("con su contenido", sorted(sh(f"cat {BASE}/destino/Foto*").replace("foto ", "")) == ["1", "2", "3"], sh(f"cat {BASE}/destino/Foto*"))
    # El ajuste de «Abrir con».
    books = lambda: sh("cmd package query-activities --brief -a android.intent.action.VIEW -c android.intent.category.DEFAULT -t application/epub+zip -d content://x/1")
    zips = lambda: sh("cmd package query-activities --brief -a android.intent.action.VIEW -c android.intent.category.DEFAULT -t application/zip -d content://x/1")
    ok("al principio no sale con un libro", APP not in books(), books())
    pruebas()
    tap("Más opciones")
    tap("Ajustes")
    tap("Aparecer en «Abrir con» para todos los archivos")
    shot("ajuste-abrir-con")
    ok("con el ajuste, sí", until(lambda: APP in books(), 10), books())
    ok("y con los comprimidos, una sola vez", zips().count(APP + "/") == 1, zips())
    pruebas()
    tap("destino")
    share("abrir-libro")
    tap("Copiar a…")
    tap("Pegar aquí: destino")
    ok("se copia desde «Abrir con»", until(lambda: exists("destino/Un libro.epub")), sh(f"ls {BASE}/destino"))
    pruebas()
    tap("Más opciones")
    tap("Ajustes")
    tap("Aparecer en «Abrir con» para todos los archivos")
    ok("se puede volver a solo comprimidos", until(lambda: APP not in books() and APP in zips(), 10))
    sh(f"rm -f /sdcard/Download/Foto* '/sdcard/Download/Una nota'* '/sdcard/Download/Un libro'*; rm -rf {BASE}/destino/*")


@step("filtro")
def _():
    pruebas()
    tap("Filtrar y buscar")
    write("cinco")
    sh("input keyevent 66")
    ok("busca en las subcarpetas", find("cinco.md"))


@step("filtro-por-datos")
def _():
    sh(f"mkdir -p {BASE}/vistas/dentro; cd {BASE}/vistas; echo a > hoy.md; echo b > viejo.md; echo c > ayer.txt; echo d > dentro/hondo.md; head -c 3000000 /dev/zero > grande.bin")
    for name, ago in [("viejo.md", 400), ("ayer.txt", 1), ("grande.bin", 3)]:
        sh(f"touch -d @$(( $(date +%s) - {ago} * 86400 )) {BASE}/vistas/{name}")
    pruebas()
    tap("vistas")
    seen = lambda: {n for n in ["hoy.md", "viejo.md", "ayer.txt", "grande.bin", "dentro"] if n in [x["text"] for x in nodes()]}
    tap("Filtrar y buscar")
    shot("filtro-datos")
    tap(":hoy")
    ok(":hoy a un toque", seen() == {"hoy.md", "dentro"}, str(seen()))
    tap(":ayer")
    ok("dos fechas suman", seen() == {"hoy.md", "dentro", "ayer.txt"}, str(seen()))
    tap(":hoy")
    tap(":ayer")
    ok("otro toque lo quita", len(seen()) == 5, str(seen()))
    write(">1mb")
    ok(">1mb escrito", seen() == {"grande.bin"}, str(seen()))
    tap("Cerrar el filtro")
    tap("Filtrar y buscar")
    write("ho :doc")
    sh("input keyevent 66")
    ok("busca en las subcarpetas por nombre y tipo", find("hondo.md") and seen() == {"hoy.md"}, str(seen()))
    shot("busqueda-datos")


@step("tirar-para-actualizar")
def _():
    pruebas()
    tap("vistas")
    sh(f"echo x > {BASE}/vistas/nuevo.md")
    ok("aún no se ve", find("nuevo.md", wait=1) is None)
    x, y = at(find("hoy.md"))
    sh(f"input swipe {x} {y} {x} {y + 900} 500")
    ok("al tirar hacia abajo se actualiza", find("nuevo.md", wait=6))
    ok("y no abre ni selecciona nada", find("vistas") and find("seleccionado", part=True, wait=1) is None)


def pull():
    """Tira de la lista hacia abajo."""
    w, h = map(int, re.findall(r"(\d+)x(\d+)", sh("wm size"))[-1])
    sh(f"input swipe {w // 2} {h // 3} {w // 2} {h * 3 // 4} 500")


@step("carpeta-borrada-fuera")
def _():
    """Otro programa borra la carpeta abierta y la que la contiene."""
    sh(f"mkdir -p {BASE}/fuera1/fuera2/fuera3; echo x > {BASE}/fuera1/fuera2/fuera3/dentro.md")
    pruebas()
    for n in ["fuera1", "fuera2", "fuera3"]:
        tap(n)
    assert find("dentro.md")
    sh(f"rm -r {BASE}/fuera1/fuera2")
    pull()
    ok("dice qué carpeta falta", find("«fuera2» ya no existe", part=True, wait=10), str([x["text"] for x in nodes() if x["text"]]))
    ok("ya no enseña lo borrado", find("dentro.md", wait=1) is None)
    shot("carpeta-borrada-fuera-aviso")
    sh(f"rm -r {BASE}/fuera1")


@step("ordenar-y-agrupar")
def _():
    pruebas()
    tap("vistas")
    tap("Ordenar")
    shot("panel-orden")
    texts = [x["text"] for x in nodes()]
    ok("un botón por cada sentido", all(o in texts for o in ["Nombre A-Z", "Nombre Z-A", "Fecha: recientes", "Fecha: antiguos", "Tamaño: mayor", "Tamaño: menor", "Tipo A-Z", "Tipo Z-A"]), str(texts))
    order = lambda: [x["text"] for x in sorted((n for n in nodes() if n["text"] in ("hoy.md", "viejo.md", "ayer.txt", "grande.bin", "nuevo.md")), key=lambda n: at(n)[1])]
    tap("Nombre Z-A")
    ok("Z-A", order() == ["viejo.md", "nuevo.md", "hoy.md", "grande.bin", "ayer.txt"], str(order()))
    tap("Ordenar")
    tap("Agrupar esta carpeta por fecha")
    texts = [x["text"] for x in nodes()]
    ok("agrupa por día", all(g in texts for g in ["Carpetas", "Hoy", "Ayer"]) and ("Esta semana" in texts or "La semana pasada" in texts), str(texts))
    shot("agrupado")
    tap("Ordenar")
    tap("Nombre Z-A")
    ok("agrupada, el orden va por dentro de cada grupo", find("Hoy") and find("Ayer"))
    tap("Ordenar")
    tap("Fecha: recientes")
    tap("Seleccionar: Hoy")
    ok("elige un grupo entero", find("2 seleccionados", part=True))
    sh("input keyevent 4")


@step("vistas")
def _():
    for i, color in enumerate(["#c0392b", "#27ae60", "#2980b9"]):
        Image.new("RGB", (800, 600), color).save(f"/tmp/foto{i}.png")
        adb("push", f"/tmp/foto{i}.png", f"{BASE}/vistas/foto{i}.png")
    pruebas()
    tap("vistas")
    for label in ["Iconos grandes", "Lista", "Iconos"]:
        tap("Ordenar")
        tap(label)
        ok(f"vista {label}", find("foto1.png"))
        time.sleep(1)
        shot("vista-" + label.replace(" ", "-"))
    tap("Seleccionar foto1.png")
    ok("el círculo selecciona", find("1 seleccionado", part=True))
    shot("iconos-seleccion")
    sh("input keyevent 4")
    pruebas()
    ok("las demás carpetas siguen como estaban", (find("Hace ", part=True) or find("Ahora mismo") or find("/", part=True)) and find("Hoy", wait=1) is None)
    tap("vistas")
    ok("cada carpeta recuerda la suya", find("Hoy") and find("Seleccionar foto1.png"))
    tap("dentro")
    ok("en iconos, tocar abre", find("hondo.md"))
    home()
    pruebas()
    tap("vistas")
    tap("Ordenar")
    tap("Detallada")
    tap("Ordenar")
    tap("Agrupar esta carpeta por fecha")
    tap("Ordenar")
    tap("Nombre A-Z")
    ok("vuelve a la detallada", find("Hoy", wait=1) is None and find("foto1.png"))
    sh(f"rm -r {BASE}/vistas")


@step("casilla-del-grupo")
def _():
    sh(f"mkdir -p {BASE}/muchos; cd {BASE}/muchos; for i in $(seq 10 80); do echo x > a$i.txt; done; for i in $(seq 10 40); do echo x > b$i.txt; touch -d @$(( $(date +%s) - 86400 )) b$i.txt; done")
    pruebas()
    tap("muchos")
    tap("Ordenar")
    tap("Agrupar esta carpeta por fecha")
    box = find("Seleccionar: Hoy")
    first = next(x["text"] for x in nodes() if re.fullmatch(r"a\d+.txt", x["text"]))
    name = find(first)
    ok("la casilla está a la izquierda", at(box)[0] < at(name)[0], str(box))
    tap("Seleccionar: Hoy")
    ok("en una lista larga elige el grupo entero", find("71 seleccionados", part=True))
    ok("y la lista no se mueve", find(first, wait=2) and at(find(first)) == at(name))
    tap(first, long=True)
    ok("con parte del grupo, la casilla sigue disponible", find("70 seleccionados", part=True) and find("Seleccionar: Hoy"))
    shot("casilla-a-medias")
    sh("input keyevent 4")
    tap("Ordenar")
    tap("Agrupar esta carpeta por fecha")
    tap("Ordenar")
    tap("Nombre A-Z")
    sh(f"rm -r {BASE}/muchos")


@step("vista-previa")
def _():
    sh(f"mkdir -p {BASE}/ver")
    for name in os.listdir("tests/muestras"):
        adb("push", "tests/muestras/" + name, f"{BASE}/ver/{name}")
    pages = [Image.new("RGB", (600, 800), c) for c in ("#ffffff", "#dbeafe", "#fee2e2")]
    pages[0].save("/tmp/papel.pdf", save_all=True, append_images=pages[1:])
    Image.effect_mandelbrot((1600, 1000), (-2, -1.2, 1, 1.2), 60).save("/tmp/foto.png")
    import wave
    with wave.open("/tmp/tono.wav", "wb") as f:
        f.setnchannels(1); f.setsampwidth(2); f.setframerate(8000); f.writeframes(b"\0\0" * 160000)
    open("/tmp/nota.md", "w").write("# Título\n\n- [x] hecho\n- pendiente **ya**\n\n|a|b|\n|-|-|\n|1|2|\n\n<script>alert(1)</script>\n")
    open("/tmp/viejo.txt", "wb").write("año y niño".encode("cp1252"))
    for name in ["papel.pdf", "foto.png", "tono.wav", "nota.md", "viejo.txt"]:
        adb("push", "/tmp/" + name, f"{BASE}/ver/{name}")
    pruebas()
    tap("ver")
    def view(name, *texts):
        tap(name, long=True)
        tap("Vista previa")
        for text in texts:
            ok(f"{name}: se ve «{text}»", find(text, part=True, wait=15), str([x["text"] or x["content-desc"] for x in nodes()])[:500])
        time.sleep(1)
        shot("ver-" + name.replace(".", "-"))
    view("acta.docx", "Acta <uno>", "negrita", "punto a")
    sh("input keyevent 4")
    time.sleep(2)
    sh("input keyevent 4")
    view("horas.xlsx", "Ana & Eva", "24/12/2026")
    tap("Archivo anterior")
    ok("pasa al anterior", find("foto.png"))
    tap("Cerrar la vista previa")
    sh("input keyevent 4")
    for name, texts in [("charla.pptx", ["Portada", "Primera idea"]), ("papel.pdf", ["Página 1 de 3"]), ("foto.png", []), ("nota.md", ["Título", "<script>"]), ("viejo.txt", ["año y niño"]), ("tono.wav", ["tono.wav"])]:
        view(name, *texts)
        if name == "papel.pdf":
            tap("Página 1 de 3")
            write("3")
            tap("Ir")
            ok("salta a una página", find("Página 3 de 3", wait=5))
        if name == "tono.wav":
            time.sleep(3)
            sh("input tap 500 1000")
            ok("el audio se pausa al tocar", find("Reproducir", wait=8) and find(" / 0:20", part=True), str([x["text"] or x["content-desc"] for x in nodes()]))
            shot("audio-en-pausa")
        if name == "nota.md":
            tap("Abrir")
            ok("«Abrir» va al editor de siempre", until(lambda: "ResolverActivity" in sh("dumpsys activity activities | grep -i resumed") or "Chooser" in sh("dumpsys activity activities | grep -i resumed") or find("Solo una vez", wait=1) or "docfilesplus/.PreviewActivity" not in sh("dumpsys activity activities | grep -i topResumed"), 10))
            home()
            pruebas()
            tap("ver")
            continue
        tap("Cerrar la vista previa")
        sh("input keyevent 4")
    sh(f"rm -r {BASE}/ver")


@step("portapapeles-y-deshacer")
def _():
    pruebas()
    tap("uno.md", long=True)
    tap("Más opciones")
    tap("Copiar ruta")
    # Android enseña lo copiado unos segundos encima de la barra.
    time.sleep(10)
    sh("input keyevent 4")
    tap("Crear")
    shot("crear-con-portapapeles")
    tap("Pegar lo copiado")
    made = lambda: sh(f"cat {BASE}/pegado*.txt")
    ok("crea un archivo con el texto copiado", until(lambda: "uno.md" in made()), made())
    time.sleep(8)
    tap("Más opciones")
    shot("menu-deshacer")
    tap("Deshacer:", part=True)
    ok("se deshace aunque el aviso ya no esté", until(lambda: "No such file" in made() or not made()), made())


@step("comprimir-con-avance")
def _():
    # Lo que dejaron otros pasos, para que lo de este se vea sin bajar.
    sh(f"rm -rf {BASE}/cifrado* {BASE}/DOCFiles-pruebas* {BASE}/dos.7z {BASE}/ver {BASE}/pos {BASE}/ruta {BASE}/nueva")
    sh(f"mkdir -p {BASE}/pesado; head -c 700000000 /dev/urandom > {BASE}/pesado/datos.bin")
    pruebas()
    tap("pesado", long=True)
    tap("Más opciones", last=True)
    tap("Comprimir…")
    time.sleep(1)
    tap("Comprimir", last=True)
    ok("comprimir enseña su avance", find("Comprimidos en marcha", wait=8))
    shot("comprimiendo")
    tap("Comprimidos en marcha")
    time.sleep(1)
    shot("panel-comprimiendo")
    sh("input keyevent 4")
    part = lambda: sh(f"stat -c %s {BASE}/.docfiles-parte*")
    tap("Comprimidos en marcha")
    w, h = map(int, re.findall(r"(\d+)x(\d+)", sh("wm size"))[-1])
    # Mientras avanza no se puede leer la pantalla: el botón se busca por su sitio.
    sh(f"input tap {int(w * .17)} {int(h * .256)}")
    ok("se puede pausar", find("Seguir", wait=8) and find("En pausa", part=True))
    shot("pausado")
    before = part()
    time.sleep(3)
    ok("en pausa no avanza", before and before == part(), before)
    tap("Seguir")
    sh("input keyevent 4")
    ok("la pulsación larga crea el ZIP sin preguntar", until(lambda: exists("pesado.zip"), 150))
    ok("sin restos", until(lambda: not sh(f"find {BASE} -name '.docfiles-parte*'"), 10))
    tap("pesado.zip")
    tap("Extraer todo")
    ok("extraer enseña su avance", find("Comprimidos en marcha", wait=8))
    ok("como ya existe esa carpeta, pregunta", find("«pesado» ya existe en", part=True, wait=60) or find("ya existe en", part=True, wait=60))
    tap("Conservar las dos")
    ok("y sale igual", until(lambda: exists("pesado (2)/datos.bin") or exists("pesado (2)/pesado/datos.bin"), 150), sh(f"ls {BASE}"))
    sh(f"rm -rf {BASE}/pesado*")


@step("menu-de-pestanas")
def _():
    pruebas()
    # Con una sola pestaña no hay tira: sus opciones están en la barra lateral.
    tap("Barra lateral")
    tap("DOCFiles-pruebas", long=True)
    ok("las opciones de una pestaña", find("Duplicar") and find("Pestaña nueva") and find("Cerrar", wait=1) is None)
    tap("Duplicar")
    tap("destino")
    tap("destino", last=True, long=True)
    ok("con dos se puede cerrar", find("Cerrar"))
    shot("menu-de-pestana")
    tap("Cerrar")
    ok("se cierra", find("destino", last=True) and find("Subir una carpeta") and find("0 carpetas", part=True, wait=1) is None)
    tap("Barra lateral")
    tap("DOCFiles-pruebas", long=True)
    ok("ofrece reabrir la última", find("Reabrir «destino»"))
    tap("Reabrir «destino»")
    ok("vuelve donde estaba", find("0 carpetas", part=True))
    tap("Barra lateral")
    tap("destino", long=True)
    ok("en la barra lateral, sin cerrar", find("Duplicar") and find("Pestaña nueva") and find("Cerrar", wait=1) is None)
    shot("menu-de-pestana-lateral")
    tap("Pestaña nueva")
    ok("la nueva se abre en la carpeta de inicio", find("Conecta tu OneDrive", part=True))
    for _ in range(2):
        tap("Barra lateral")
        tap("Cerrar la pestaña", last=True)
        sh("input keyevent 4")


@step("repetidos")
def _():
    """Lo que ya existe en el destino: pregunta antes de escribir y no pierde nada."""
    R = f"{BASE}/rep"
    def fresh():
        sh(f"rm -rf {R}; mkdir -p {R}/de/fotos {R}/a/fotos; cd {R}; "
           "printf nueva > de/acta.txt; printf vieja > a/acta.txt; touch -d '2026-01-02 10:00' a/acta.txt; "
           "printf igual > de/igual.txt; printf igual > a/igual.txt; printf 111 > de/gemelo.txt; printf 222 > a/gemelo.txt; touch -d '2026-01-02 10:00' de/gemelo.txt a/gemelo.txt; touch -d '2026-01-02 10:00' de/igual.txt a/igual.txt; "
           "printf uno2 > de/fotos/uno.txt; printf uno1 > a/fotos/uno.txt; touch -d '2026-01-02 10:00' a/fotos/uno.txt; printf dos > de/fotos/dos.txt")
        pruebas()
        tap("rep")
    text = lambda p: sh(f"cat '{R}/{p}' 2>/dev/null")
    names = lambda p: sorted(sh(f"ls {R}/{p}").split("\n"))

    def carry(what, how="Copiar"):
        fresh()
        tap("de")
        for n in what:
            tap("Seleccionar " + n)
        tap(how)
        tap("Subir una carpeta")
        tap("a")
        tap("Pegar:", part=True, long=True)

    A = ["acta.txt", "fotos", "gemelo.txt", "igual.txt"]
    carry(["acta.txt"])
    ok("con uno solo, cuatro botones y sin casilla", find("«acta.txt» ya existe en a") and all(find(b) for b in ["Conservar los dos", "Omitir", "Sobrescribir", "Solo si es más nuevo"]) and find("Aplicar a", part=True, wait=1) is None)
    ok("dice cuál es más nuevo y adónde va el anterior", find("Más nuevo") and find("Lo que se sobrescribe va a la papelera."))
    shot("repetido-uno")
    tap("Cancelar")
    ok("al cancelar no cambia nada y sigue en el icono", text("a/acta.txt") == "vieja" and names("a") == A and find("Pegar: 1 elemento"))
    tap("Pegar: 1 elemento", long=True)
    time.sleep(1)
    tap("Sobrescribir")
    ok("sobrescribe", until(lambda: text("a/acta.txt") == "nueva") and names("a") == A, str(names("a")))
    ok("lo cuenta", find("1 sobrescrito", part=True))
    tap("Deshacer")
    ok("deshacer recupera el anterior", until(lambda: text("a/acta.txt") == "vieja") and text("de/acta.txt") == "nueva" and names("a") == A, str(names("a")))

    carry(["igual.txt", "gemelo.txt"])
    seen = {}
    for _ in range(2):
        time.sleep(1)
        name = find("ya existe en a", part=True)["text"]
        seen[name.split("»")[0][1:]] = bool(find("Parecen iguales", wait=1))
        tap("Omitir")
    ok("compara el contenido: solo dice iguales los que lo son", seen == {"igual.txt": True, "gemelo.txt": False}, str(seen))
    ok("omitir no cambia nada", find("No se ha cambiado nada", part=True) and names("a") == A)

    carry(["acta.txt", "igual.txt", "fotos"])
    ok("una pregunta cada vez", find("1 de 4") and find("Aplicar a", part=True))
    shot("repetidos")
    asked = []
    for _ in range(4):
        time.sleep(1)
        q = find("ya existe en", part=True, wait=3)
        if not q: break
        asked.append(q["text"])
        tap("Combinar" if "La carpeta" in q["text"] else "Conservar los dos")
    ok("pregunta también por la carpeta y por lo de dentro", "La carpeta «fotos» ya existe en a" in asked and "«fotos/uno.txt» ya existe en a" in asked and len(asked) == 4, str(asked))
    ok("conserva los dos", until(lambda: text("a/acta (2).txt") == "nueva" and text("a/fotos/uno (2).txt") == "uno2" and text("a/fotos/dos.txt") == "dos" and text("a/igual (2).txt") == "igual"), str(names("a")))
    ok("sin tocar lo que había", text("a/acta.txt") == "vieja" and text("a/fotos/uno.txt") == "uno1")

    # Marcar la casilla y un toque: archivos por un lado, carpetas por otro.
    carry(["acta.txt", "igual.txt", "fotos"], "Cortar")
    for _ in range(2):
        time.sleep(1)
        folder = find("La carpeta", part=True, wait=1)
        if folder:
            shot("repetidos-carpeta")
            tap("Combinar")
        else:
            tap("Aplicar a", part=True)
            shot("repetidos-todos")
            tap("Sobrescribir")
    ok("mueve y sobrescribe todo", until(lambda: text("a/acta.txt") == "nueva" and text("a/fotos/uno.txt") == "uno2" and text("a/fotos/dos.txt") == "dos" and names("de") == ["gemelo.txt"]), str((names("a"), names("de"))))
    ok("sin restos", names("a") == A and names("a/fotos") == ["dos.txt", "uno.txt"], str((names("a"), names("a/fotos"))))
    tap("Deshacer")
    ok("deshacer lo devuelve todo", until(lambda: text("de/fotos/uno.txt") == "uno2" and text("a/fotos/uno.txt") == "uno1" and text("de/acta.txt") == "nueva" and text("a/acta.txt") == "vieja" and text("de/fotos/dos.txt") == "dos")
       and names("a/fotos") == ["uno.txt"], str((names("de"), names("a"), names("a/fotos"))))

    # Solo si es más nuevo.
    carry(["acta.txt", "gemelo.txt", "igual.txt"])
    time.sleep(1)
    tap("Aplicar a los 3")
    tap("Solo si es más nuevo")
    ok("solo si es más nuevo: cambia uno y omite dos", find("1 sobrescrito, 2 omitidos", part=True, wait=15) and text("a/acta.txt") == "nueva" and text("a/gemelo.txt") == "222" and names("a") == A, str(names("a")))

    # El caso de David: sobrescribir varios archivos con los que vienen sueltos en un ZIP.
    import zipfile
    fresh()
    with zipfile.ZipFile("/tmp/cambios.zip", "w") as z:
        z.writestr("acta.txt", "del zip"); z.writestr("igual.txt", "otro"); z.writestr("nuevo.txt", "nuevo")
    adb("push", "/tmp/cambios.zip", f"{R}/a/cambios.zip")
    tap("a")
    tap("Seleccionar cambios.zip")
    tap("Más opciones", last=True)
    tap("Extraer aquí")
    ok("avisa de que trae archivos sueltos", find("«cambios.zip» solo trae archivos sueltos", wait=15) and find("3 archivos, sin una carpeta", part=True))
    shot("zip-suelto")
    ok("sin haber escrito nada", names("a") == ["acta.txt", "cambios.zip", "fotos", "gemelo.txt", "igual.txt"], str(names("a")))
    tap("Sueltos aquí")
    time.sleep(1)
    tap("Aplicar a los 2")
    tap("Sobrescribir")
    ok("sobrescribe ahí mismo, sin crear carpeta", until(lambda: text("a/acta.txt") == "del zip" and text("a/igual.txt") == "otro" and text("a/nuevo.txt") == "nuevo") and "cambios" not in names("a"), str(names("a")))
    ok("sin carpetas de paso tras extraer", until(lambda: not sh(f"find {BASE} -name '.docfiles-parte*'"), 10))
    tap("Deshacer")
    ok("y se puede deshacer", until(lambda: text("a/acta.txt") == "vieja" and text("a/igual.txt") == "igual" and "nuevo.txt" not in names("a")), str(names("a")))
    tap("Seleccionar cambios.zip")
    tap("Más opciones", last=True)
    tap("Extraer aquí")
    tap("Sueltos aquí", wait=15)
    time.sleep(1)
    tap("Cancelar")
    ok("cancelar en la segunda pregunta tampoco deja nada", until(lambda: not sh(f"find {BASE} -name '.docfiles-parte*'"), 10) and text("a/acta.txt") == "vieja" and "nuevo.txt" not in names("a"))

    # Extraer dos veces el mismo comprimido.
    fresh()
    with zipfile.ZipFile("/tmp/fotos.zip", "w") as z:
        z.writestr("fotos/uno.txt", "del zip"); z.writestr("fotos/tres.txt", "tres")
    adb("push", "/tmp/fotos.zip", f"{R}/a/fotos.zip")
    tap("a")
    tap("Seleccionar fotos.zip")
    tap("Más opciones", last=True)
    tap("Extraer aquí")
    ok("al extraer también pregunta", find("La carpeta «fotos» ya existe en a", wait=15) and find("Dentro se repite 1 archivo."))
    ok("sin haber escrito nada", names("a/fotos") == ["uno.txt"])
    tap("Cancelar")
    ok("cancelar no deja restos", until(lambda: not sh(f"find {BASE} -name '.docfiles-parte*'"), 10) and names("a/fotos") == ["uno.txt"])
    tap("Seleccionar fotos.zip")
    tap("Más opciones", last=True)
    tap("Extraer aquí")
    tap("Combinar", wait=15)
    time.sleep(1)
    tap("Sobrescribir")
    ok("extrae combinando", until(lambda: text("a/fotos/uno.txt") == "del zip" and text("a/fotos/tres.txt") == "tres") and names("a/fotos") == ["tres.txt", "uno.txt"], str(names("a/fotos")))
    ok("sin carpetas de paso", until(lambda: not sh(f"find {BASE} -name '.docfiles-parte*'"), 10))
    tap("Deshacer")
    ok("y se deshace", until(lambda: text("a/fotos/uno.txt") == "uno1" and names("a/fotos") == ["uno.txt"]), str(names("a/fotos")))
    sh(f"rm -rf {R}")


@step("letra-grande")
def _():
    """Con la letra grande y la pantalla estrecha de un móvil de verdad, las preguntas se leen enteras."""
    import zipfile
    R = f"{BASE}/grande"
    sh(f"rm -rf {R}; mkdir -p {R}/tres/dos; printf viejo > {R}/tres/dos/uno.xlsx; printf viejo > {R}/tres/dos/dos.xlsx; touch -d '2025-12-25 20:17' {R}/tres/dos/*")
    with zipfile.ZipFile("/tmp/tres.zip", "w") as z:
        z.writestr("tres/dos/uno.xlsx", "nuevo"); z.writestr("tres/dos/dos.xlsx", "nuevo")
    adb("push", "/tmp/tres.zip", f"{R}/tres.zip")
    sh("settings put system font_scale 1.3; wm density 480")
    try:
        time.sleep(2)
        pruebas()
        tap("grande")
        tap("tres.zip")
        time.sleep(1)
        shot("grande-comprimido")
        tap("tres")
        tap("dos")
        shot("grande-ruta")
        tap("Barra lateral")
        time.sleep(1)
        shot("grande-barra-lateral")
        pruebas()
        tap("grande")
        tap("Seleccionar tres.zip")
        shot("grande-seleccion")
        tap("Más opciones", last=True)
        shot("grande-menu")
        tap("Extraer aquí")
        ok("pregunta por la carpeta", find("La carpeta «tres» ya existe en grande", wait=15))
        shot("grande-carpeta")
        tap("Combinar")
        time.sleep(1)
        ok("la de dentro lleva su ruta", find("La carpeta «tres/dos» ya existe en grande"))
        tap("Combinar")
        time.sleep(1)
        ok("y el archivo, la suya entera", find("«tres/dos/dos.xlsx» ya existe en grande") or find("«tres/dos/uno.xlsx» ya existe en grande", wait=1))
        shot("grande-archivo")
        tap("Aplicar a los 2 que quedan")
        tap("Sobrescribir")
        ok("sobrescribe dentro", until(lambda: sh(f"cat {R}/tres/dos/uno.xlsx {R}/tres/dos/dos.xlsx") == "nuevonuevo"))
    finally:
        sh("settings put system font_scale 1.0; wm density reset")
        time.sleep(2)
        sh(f"rm -rf {R}")


def new(text):
    pruebas()
    tap("Crear")
    write(text)


@step("crear")
def _():
    new("nueva/")
    shot("crear-carpeta")
    tap("Crear", last=True)
    ok("crea una carpeta con la barra final", until(lambda: sh(f"[ -d {BASE}/nueva ] && echo si") == "si"))
    new("ruta/dentro/tres.md")
    shot("crear-ruta")
    tap("Crear", last=True)
    ok("crea la ruta entera y el archivo", until(lambda: exists("ruta/dentro/tres.md")))
    for name in ("acta.docx", "notas.xlsx", "charla.pptx"):
        new(name)
        tap("Crear", last=True)
        ok(f"crea {name}", until(lambda: exists(name)) and "[Content_Types].xml" in sh(f"unzip -l {BASE}/{name}"))
        sh(f"rm {BASE}/{name}")
    new("viejo.doc")
    ok("avisa del formato antiguo", find("Usa .docx", part=True))


@step("aplicaciones")
def _():
    home()
    tap("Barra lateral")
    tap("Aplicaciones")
    time.sleep(3)
    tap("Todas")
    time.sleep(4)
    ok("lista las aplicaciones", find("Seleccionar", part=True))
    # Guardar un APK: con fecha de hoy, con aviso y llevando hasta él.
    sh("rm -f /sdcard/Download/*.apk*")
    tap("Descargadas")
    tap("Seleccionar Word de prueba")
    tap("Guardar el APK en Descargas")
    ok("dice dónde lo ha guardado", find("Guardado en Descargas", wait=20) and find("Word de prueba", part=True))
    shot("apk-guardado")
    saved = sh("ls /sdcard/Download/*.apk")
    ok("está en Descargas", "Word de prueba" in saved, saved)
    age = int(sh("date +%s")) - int(sh("stat -c %Y /sdcard/Download/Word*.apk"))
    ok("con fecha de hoy", age < 120, str(age))
    tap("Ver en Descargas")
    ok("lleva a Descargas con el APK marcado", find("Quitar de la selección Word de prueba", part=True))
    shot("apk-en-descargas")
    # Saliendo de la pantalla antes de que acabe, lo dice la lista.
    sh("rm -f /sdcard/Download/*.apk*")
    home()
    tap("Barra lateral")
    tap("Aplicaciones")
    time.sleep(3)
    tap("Seleccionar DOCFiles+")
    x1, y1, x2, y2 = map(int, re.findall(r"\d+", find("Guardar el APK en Descargas")["bounds"]))
    sh(f"input tap {(x1 + x2) // 2} {(y1 + y2) // 2}; input keyevent 4")
    ok("avisa aunque se salga de Aplicaciones", find("Guardado en Descargas", wait=20))
    tap("Cerrar")
    ok("queda guardado", "DOCFiles+" in sh("ls /sdcard/Download/"))
    sh("rm -f /sdcard/Download/*.apk*")


@step("extraer-y-borrar")
def _():
    """El comprimido solo se va si ha salido todo."""
    import zipfile
    sh(f"rm -rf {BASE}/gastar; mkdir -p {BASE}/gastar")
    with zipfile.ZipFile("/tmp/entero.zip", "w") as z:
        z.writestr("curso/a.txt", "aaa"); z.writestr("curso/b.txt", "bbb")
    with zipfile.ZipFile("/tmp/sueltos.zip", "w") as z:
        z.writestr("s1.txt", "s1"); z.writestr("s2.txt", "s2")
    with zipfile.ZipFile("/tmp/raro.zip", "w") as z:
        z.writestr("raro/bien.txt", "bien"); z.writestr("../fuera.txt", "no")
        link = zipfile.ZipInfo("raro/enlace"); link.create_system = 3; link.external_attr = 0o120777 << 16; z.writestr(link, "/etc/hosts")
    for n in ["entero.zip", "sueltos.zip", "raro.zip"]:
        adb("push", f"/tmp/{n}", f"{BASE}/gastar/{n}")

    def discard(name):
        pruebas()
        tap("gastar")
        tap(f"Seleccionar {name}")
        tap("Más opciones", last=True)
        if name == "entero.zip":
            shot("menu-extraer-y-borrar")
        tap("Extraer aquí y borrar el comprimido")

    discard("entero.zip")
    tap("Deshacer", wait=15)
    ok("deshacer quita lo extraído", until(lambda: not exists("gastar/curso"), 20))
    ok("y el comprimido sigue", exists("gastar/entero.zip") and find("entero.zip"))
    discard("entero.zip")
    ok("dice que el comprimido va a la papelera", find("El comprimido va a la papelera", part=True, wait=15))
    shot("extraido-y-borrado")
    ok("al pasar el aviso se borra", until(lambda: not exists("gastar/entero.zip"), 30))
    time.sleep(2)
    tap("Más opciones")
    tap("Deshacer: ", part=True)
    ok("deshacer más tarde lo trae de la papelera", until(lambda: exists("gastar/entero.zip") and not exists("gastar/curso"), 20))
    discard("entero.zip")
    ok("y se puede repetir", until(lambda: not exists("gastar/entero.zip"), 30))
    ok("y lo extraído está entero", read("gastar/curso/a.txt") == "aaa" and read("gastar/curso/b.txt") == "bbb")
    discard("sueltos.zip")
    tap("Sueltos aquí", wait=15)
    ok("con elementos sueltos también", until(lambda: exists("gastar/s2.txt") and not exists("gastar/sueltos.zip"), 30))
    discard("raro.zip")
    ok("si algo se queda fuera lo dice", find("2 elementos se han quedado fuera", part=True, wait=15), str([x["text"] for x in nodes() if x["text"]]))
    shot("extraer-con-restos")
    ok("y el comprimido no se borra", find("El comprimido no se ha borrado", part=True))
    sh("input keyevent 4")
    time.sleep(8)
    ok("sigue ahí, con lo demás extraído", exists("gastar/raro.zip") and read("gastar/raro/bien.txt") == "bien" and not exists("gastar/raro/enlace"))
    sh(f"rm -rf {BASE}/gastar")


@step("agrupar-por-foto")
def _():
    sh(f"rm -rf {BASE}/fotos; mkdir -p {BASE}/fotos")
    for name, when in [("playa.jpg", "2024:07:01 10:00:00"), ("nieve.jpg", "2025:01:15 12:00:00"), ("captura.jpg", None)]:
        image = Image.new("RGB", (400, 300), "#2980b9")
        exif = image.getexif()
        if when:
            exif[306] = when
            exif.get_ifd(0x8769)[0x9003] = when
        image.save(f"/tmp/{name}", exif=exif)
        adb("push", f"/tmp/{name}", f"{BASE}/fotos/{name}")
    pruebas()
    tap("fotos")
    tap("Ordenar")
    shot("panel-orden-foto")
    tap("Agruparla por la fecha de la foto")
    ok("cada foto, en el mes en que se hizo", find("Julio de 2024", wait=15) and find("Enero de 2025"), str([x["text"] for x in nodes() if x["text"]]))
    ok("la que no lo dice, por la del archivo", find("Hoy"))
    shot("agrupado-por-foto")
    sh("am force-stop es.doc.docfilesplus")
    pruebas()
    tap("fotos")
    ok("se recuerda", find("Julio de 2024", wait=15))
    tap("Ordenar")
    tap("Agruparla por la fecha de la foto")
    ok("y se quita igual", find("playa.jpg") and find("Julio de 2024", wait=2) is None)
    sh(f"rm -rf {BASE}/fotos")


@step("extraer-varios")
def _():
    """Dos iconos: el de extraer y el de pegar, cada uno con lo suyo."""
    import zipfile, tarfile
    sh(f"rm -rf {BASE}/varios {BASE}/destino/*; mkdir -p {BASE}/varios")
    with zipfile.ZipFile("/tmp/actas.zip", "w") as z:
        z.writestr("a1.txt", "a1"); z.writestr("a2.txt", "a2")
    with tarfile.open("/tmp/fotos.tar.gz", "w:gz") as z:
        info = tarfile.TarInfo("fotos/f1.txt"); info.size = 2
        z.addfile(info, io.BytesIO(b"f1"))
    open("/tmp/roto.zip", "wb").write(b"PK esto no es un zip")
    open("/tmp/nota.md", "w").write("nota")
    for n in ["actas.zip", "fotos.tar.gz", "roto.zip", "nota.md"]:
        adb("push", f"/tmp/{n}", f"{BASE}/varios/{n}")
    adb("push", os.path.join(os.path.dirname(__file__), "cifrado.rar"), f"{BASE}/varios/secreto.rar")

    def inside():
        pruebas()
        tap("varios")

    inside()
    tap("Seleccionar actas.zip")
    tap("Seleccionar nota.md")
    tap("Más opciones", last=True)
    ok("con algo que no es un comprimido no se ofrece", find("Extraer aquí", wait=1) is None)
    inside()
    tap("Seleccionar actas.zip")
    tap("Seleccionar fotos.tar.gz")
    tap("Más opciones", last=True)
    ok("con varios comprimidos sí", find("Extraer aquí") and find("Extraer en…"))
    tap("Extraer aquí")
    ok("el que trae archivos sueltos pregunta", find("«actas.zip» solo trae archivos sueltos", wait=15) and find("2 archivos, sin una carpeta", part=True))
    shot("sueltos")
    tap("En una carpeta")
    ok("los extrae", until(lambda: exists("varios/actas/a2.txt") and exists("varios/fotos/f1.txt")))
    ok("extrae los dos, aunque sean de tipos distintos", read("varios/actas/a2.txt") == "a2" and read("varios/fotos/f1.txt") == "f1", sh(f"ls -R {BASE}/varios"))
    for left in ["fotos", "actas"]:
        time.sleep(7)
        tap("Más opciones", last=True)
        tap("Deshacer", part=True)
        time.sleep(2)
    ok("y se deshacen", until(lambda: not exists("varios/actas") and not exists("varios/fotos")), sh(f"ls {BASE}/varios"))

    # Uno copiado y dos por extraer: cada uno en su icono.
    inside()
    tap("Seleccionar nota.md")
    tap("Copiar")
    tap("Seleccionar actas.zip")
    tap("Seleccionar fotos.tar.gz")
    tap("Más opciones", last=True)
    tap("Extraer en…")
    ok("el panel de extraer solo tiene lo de extraer", find("Extraer 2 archivos") and find("Extraer aquí: varios") and find("Quitar actas.zip") and find("Quitar nota.md", wait=1) is None)
    shot("panel-extraer")
    tap("En otra carpeta")
    ok("se cierra para navegar", find("Extraer 2 archivos", wait=1) is None and find("Por extraer: 2 archivos"))
    shot("buscando-carpeta")
    ok("lo copiado sigue en el suyo", find("Pegar: 1 elemento"))
    tap("Subir una carpeta")
    tap("destino")
    tap("Pegar: 1 elemento")
    ok("el de pegar solo tiene lo de pegar", find("Copiar 1 elemento") and find("Pegar aquí: destino") and find("Quitar actas.zip", wait=1) is None)
    shot("panel-pegar-nuevo")
    sh("input keyevent 4")
    tap("Por extraer: 2 archivos", long=True)
    tap("En una carpeta", wait=15)
    ok("la pulsación larga los extrae ahí", until(lambda: exists("destino/actas/a1.txt") and exists("destino/fotos/f1.txt")), sh(f"ls {BASE}/destino"))
    ok("y no pega lo copiado", not exists("destino/nota.md") and find("Pegar: 1 elemento"))
    ok("el icono de extraer desaparece", find("Por extraer", part=True, wait=1) is None)
    tap("Pegar: 1 elemento")
    tap("Vaciar")
    ok("vaciar quita el icono", find("Pegar: 1 elemento", wait=1) is None)

    # Uno roto y uno con contraseña no paran a los demás.
    sh(f"rm -rf {BASE}/destino/*")
    inside()
    for n in ["actas.zip", "roto.zip", "secreto.rar"]:
        tap("Seleccionar " + n)
    tap("Más opciones", last=True)
    tap("Extraer en…")
    tap("destino", last=True)
    ok("pide la contraseña del que la lleva", find("secreto.rar") and find("Contraseña", wait=20))
    shot("extraer-con-fallos")
    # Salen tres avisos, en el orden en que los ponga Android.
    seen = ""
    for _ in range(6):
        if find("roto.zip:", part=True, wait=1): seen += "roto "
        b = find("En una carpeta", wait=1) or find("Aceptar", wait=1)
        if b: tap(b["text"])
        elif find("Contraseña", wait=1): tap("Cancelar")
        else: break
    ok("avisa del que no ha podido", "roto" in seen)
    ok("los demás se han extraído", exists("destino/actas/a1.txt"), sh(f"ls {BASE}/destino"))
    ok("los que faltan siguen en el icono", find("Por extraer: 2 archivos"))
    tap("Por extraer: 2 archivos")
    tap("Vaciar")
    # Lo que se saca de dentro tampoco deja nada en los iconos.
    inside()
    tap("actas.zip")
    tap("Seleccionar a1.txt")
    tap("Extraer")
    ok("se saca solo una parte", until(lambda: read("varios/a1.txt") == "a1"))
    ok("sin nada pendiente", find("Pegar", part=True, wait=1) is None and find("Por extraer", part=True, wait=1) is None)
    sh(f"rm -rf {BASE}/varios {BASE}/destino/*")


@step("ajustes")
def _():
    pruebas()
    tap("Más opciones")
    tap("Ajustes")


@step("aspecto")
def _():
    """Todas las pantallas en claro y en oscuro, con los iconos de siempre y con los de Breeze."""
    D = "/sdcard/Documents/Aspecto"
    names = ["Acta.docx", "Cuentas.xlsx", "Charla.pptx", "Libro.epub", "Datos.csv", "Informe.pdf", "Notas.md", "texto.txt", "registro.log", "web.html", "estilo.css", "app.js", "datos.json", "feed.xml",
             "motor.go", "script.sh", "x.py", "Main.kt", "consulta.sql", "base.db", "logo.svg", "video.mp4", "voz.mp3", "copia.zip", "copia.7z", "copia.rar", "copia.tar.gz", "app.apk", "setup.exe", "disco.iso",
             "letra.ttf", "clave.pem", "agenda.ics", "contacto.vcf", "correo.eml", "peli.torrent", "peli.srt", "sin extension"]
    sh(f"rm -rf {D}; mkdir -p {D}/Carpeta '{D}/Documentos' /sdcard/Documents/Muchos; cd {D}; touch " + " ".join(f"'{n}'" for n in names))
    for a, b in [("acta.docx", "Acta.docx"), ("horas.xlsx", "Cuentas.xlsx"), ("charla.pptx", "Charla.pptx")]:
        adb("push", f"tests/muestras/{a}", f"{D}/{b}")
    open("/tmp/Notas.md", "w").write("# Título\n\nTexto con **negrita**, `código` y [enlace](https://x.es) #etiqueta\n\n> Una cita\n\n- [ ] tarea\n- ==marca==\n\n| A | B |\n|---|---|\n| 1 | 2 |\n\n```\ncódigo\n```\n")
    adb("push", "/tmp/Notas.md", f"{D}/Notas.md")
    foto = Image.new("RGB", (600, 400), "#c0392b")
    foto.paste("#f1c40f", (150, 100, 450, 300))
    foto.save("/tmp/foto.jpg")
    foto.save("/tmp/Informe.pdf")
    adb("push", "/tmp/foto.jpg", f"{D}/foto.jpg")
    adb("push", "/tmp/Informe.pdf", f"{D}/Informe.pdf")
    sh("cd /sdcard/Documents/Muchos; for i in $(seq 1 1500); do for e in docx pdf xlsx md; do :; done; touch a$i.docx b$i.pdf; done; mkdir c1 c2 c3")

    def here(*path):
        home()
        tap("Barra lateral")
        tap("Móvil")
        for p in path:
            tap(p)

    def look(theme=None, color=None, icons=None):
        home()
        tap("Barra lateral")
        tap("Ajustes")
        for _ in range(3):
            sh("input swipe 500 1500 500 500 300")
        time.sleep(1)
        if color:
            tap(color, part=True)
        if icons:
            tap("Iconos de los archivos")
            tap(icons, part=True)
        if theme:
            tap("Tema")
            tap(theme)
        time.sleep(1)

    def pixel(x, y):
        png = subprocess.run(["adb", "exec-out", "screencap", "-p"], capture_output=True).stdout
        return Image.open(io.BytesIO(png)).convert("RGB").getpixel((x, y))

    def smooth(name):
        """Tirones al recorrer 3000 archivos."""
        here("Documents", "Muchos")
        sh("input swipe 500 1600 500 400 100")
        time.sleep(1)
        sh(f"dumpsys gfxinfo {APP} reset")
        for _ in range(12):
            sh("input swipe 500 1600 500 300 90")
        text = sh(f"dumpsys gfxinfo {APP}")
        print("fluidez", name, [l.strip() for l in text.splitlines() if re.search("Total frames|Janky frames:|50th|90th|95th", l)][:5], flush=True)

    home()
    tap("Barra lateral")
    tap("Ajustes")
    shot("ajustes-arriba")
    smooth("con la extensión")
    look("Claro")
    ok("los ajustes se vuelven claros al momento", min(pixel(20, 1200)) > 230, str(pixel(20, 1200)))
    ok("y la pantalla se queda donde estaba", find("Tema"))
    shot("claro-ajustes")
    tap("Tema")
    shot("claro-dialogo")
    tap("Cancelar")
    sh("input keyevent 4")
    time.sleep(2)
    ok("la lista también, sin cerrar la app", min(pixel(20, 1200)) > 230, str(pixel(20, 1200)))
    here("Documents", "Aspecto")
    shot("claro-extension")
    tap("Seleccionar Acta.docx")
    tap("Seleccionar Carpeta")
    shot("claro-seleccion")
    tap("Más opciones", last=True)
    shot("claro-menu")
    here("Documents", "Aspecto")
    tap("Barra lateral")
    shot("claro-barra")
    here("Documents", "Aspecto")
    tap("Orden", part=True)
    shot("claro-orden")
    here("Documents", "Aspecto")
    for name in ["Notas.md", "Acta.docx", "Informe.pdf", "foto.jpg"]:
        here("Documents", "Aspecto")
        tap("Seleccionar " + name) if find("Seleccionar " + name, wait=2) else (tap("Filtrar y buscar"), write(name[:4]), tap("Seleccionar " + name))
        tap("Vista previa")
        time.sleep(4)
        shot("claro-previa-" + name.split(".")[0])
    for name in ["Aplicaciones", "Papelera", "Añadir conexión", "Todo subido"]:
        home()
        tap("Barra lateral")
        try:
            tap(name, part=True, wait=5)
            time.sleep(2)
            shot("claro-" + name.split()[0])
        except RuntimeError as e:
            print("sin", name, str(e)[:300])
    for name in ["Ayuda", "Actualizaciones"]:
        look()
        for _ in range(2):
            sh("input swipe 500 1500 500 500 300")
        tap(name)
        time.sleep(2)
        shot("claro-" + name)
    tap("Navegar hacia arriba", part=True) if find("Navegar hacia arriba", wait=1) else None

    look(icons="Breeze")
    shot("claro-ajustes-breeze")
    ok("se reconoce la licencia de Breeze", find("LGPL", part=True))
    here("Documents", "Aspecto")
    shot("claro-breeze")
    sh("input swipe 500 1600 500 300 200")
    sh("input swipe 500 1600 500 300 200")
    time.sleep(1)
    shot("claro-breeze-2")
    here()
    shot("claro-breeze-raiz")
    look(color="Amarillo")
    here("Documents", "Aspecto")
    tap("Orden", part=True)
    tap("Iconos")
    time.sleep(1)
    shot("claro-breeze-iconos-amarillo")
    look("Oscuro", color="Gris")
    here("Documents", "Aspecto")
    shot("oscuro-breeze-iconos-gris")
    here()
    shot("oscuro-breeze-raiz-gris")
    look(color="Azul apagado")
    here()
    shot("oscuro-breeze-raiz-apagado")
    smooth("Breeze")
    look("Como el sistema", color="Azul", icons="Con la ext")
    here("Documents", "Aspecto")
    for night, dark in [("yes", True), ("no", False), ("yes", True)]:
        sh(f"cmd uimode night {night}")
        time.sleep(4)
        p = pixel(20, 1700)
        ok(f"sigue al sistema: noche {night}", (max(p) < 60) == dark, str(p))
        ok("sin salir de la carpeta", find("Documents", part=True))
    sh("cmd uimode night no")
    look("Oscuro")
    sh("rm -rf /sdcard/Documents/Aspecto /sdcard/Documents/Muchos")


@step("renombrar-por-posicion")
def _():
    sh(f"mkdir -p {BASE}/pos; echo 1 > {BASE}/pos/IMG_2026.txt; echo 2 > {BASE}/pos/IMG_2027.txt")
    pruebas()
    tap("pos")
    tap("Seleccionar todo")
    tap("Cambiar el nombre")
    tap("Añadir paso")
    tap("Quitar texto")
    tap("todas")
    write("4")
    close_keyboard()
    tap("Añadir paso")
    tap("Insertar texto")
    tap("Texto")
    write("Foto-")
    close_keyboard()
    time.sleep(1)
    shot("posicion")
    tap("Cambiar 2")
    ok("quita e inserta por posición", until(lambda: exists("pos/Foto-2026.txt") and exists("pos/Foto-2027.txt")), sh(f"ls {BASE}/pos"))


@step("renombrar-carpeta-y-guardados")
def _():
    sh(f"mkdir -p {BASE}/ren/dentro; echo 1 > {BASE}/ren/a.txt; echo 2 > {BASE}/ren/dentro/b.txt")
    pruebas()
    tap("ren")
    tap("Seleccionar todo")
    tap("Cambiar el nombre")
    tap("Lo de dentro de las carpetas")
    tap("Buscar y reemplazar", part=True)
    tap("Añadir paso")
    tap("Numerar")
    time.sleep(1)
    ok("enseña lo de dentro", find("b.txt", part=True), str([x["text"] for x in nodes()]))
    shot("pasos")
    tap("Guardados")
    tap("Guardar esta")
    write("Numerados")
    tap("Guardar")
    close_keyboard()
    tap("Cambiar 3")
    ok("cambia la carpeta y lo de dentro", until(lambda: exists("ren/a 3.txt") and exists("ren/dentro 1/b 2.txt")),
       sh(f"ls -R {BASE}/ren"))
    tap("Deshacer")
    ok("deshacer lo devuelve", until(lambda: exists("ren/a.txt") and exists("ren/dentro/b.txt")), sh(f"ls -R {BASE}/ren"))
    tap("Seleccionar todo")
    tap("Cambiar el nombre")
    tap("Guardados")
    tap("Numerados")
    ok("recupera la combinación", find("Numerar", part=True))
    sh(f"rm -r {BASE}/ren")


@step("propiedades-y-formatos")
def _():
    import zipfile
    sh(f"mkdir -p {BASE}/fmt/sub; echo abc > {BASE}/fmt/sub/x.txt")
    open("/tmp/lista.csv", "w").write("nombre;nota\nAna;7,5\nEva;9\n")
    open("/tmp/datos.json", "w").write('{"clave":"valor","lista":[1,2]}')
    with zipfile.ZipFile("/tmp/texto.odt", "w") as z:
        z.writestr("content.xml", '<office:document-content xmlns:office="o" xmlns:text="t"><office:body><office:text><text:h>Titular</text:h><text:p>Parrafo del documento</text:p></office:text></office:body></office:document-content>')
    with zipfile.ZipFile("/tmp/libro.epub", "w") as z:
        z.writestr("META-INF/container.xml", '<container><rootfiles><rootfile full-path="l.opf"/></rootfiles></container>')
        z.writestr("l.opf", '<package><manifest><item id="a" href="c.xhtml"/></manifest><spine><itemref idref="a"/></spine></package>')
        z.writestr("c.xhtml", "<html><body><h1>Capitulo primero</h1></body></html>")
    open("/tmp/carta.rtf", "w").write("{\\rtf1\\ansi Carta de prueba\\par}")
    for name in ["lista.csv", "datos.json", "texto.odt", "libro.epub", "carta.rtf"]:
        adb("push", "/tmp/" + name, f"{BASE}/fmt/{name}")
    pruebas()
    tap("fmt")
    for name, texts in [("lista.csv", ["Ana", "7,5"]), ("datos.json", ['"clave": "valor"']), ("texto.odt", ["Titular"]), ("libro.epub", ["Capitulo primero"]), ("carta.rtf", ["Carta de prueba"])]:
        tap(name, long=True)
        tap("Vista previa")
        for text in texts:
            ok(f"{name}: se ve «{text}»", find(text, part=True, wait=15), str([x["text"] for x in nodes()])[:500])
        shot("ver-" + name.replace(".", "-"))
        if name == "lista.csv":
            tap("Texto")
            ok("el CSV como texto", find("Ana;7,5", part=True, wait=10))
        tap("Cerrar la vista previa")
        sh("input keyevent 4")
    tap("lista.csv", long=True)
    tap("Más opciones")
    tap("Propiedades")
    ok("sumas del archivo", find("SHA-256", wait=15))
    shot("propiedades-archivo")
    sh("input keyevent 4")
    sh("input keyevent 4")
    tap("sub", long=True)
    tap("Más opciones")
    tap("Propiedades")
    ok("cuenta lo de la carpeta", find("1 archivo y 0 carpetas", wait=15), str([x["text"] for x in nodes()]))
    shot("propiedades-carpeta")
    sh(f"rm -r {BASE}/fmt")


def add(kind, port="", folder=""):
    """Crea una conexión con el equipo que ejecuta el emulador."""
    home()
    tap("Barra lateral")
    tap("Añadir conexión")
    tap("Equipo de la red (SMB o FTP)")
    time.sleep(1)
    tap(kind, last=True)
    for hint, text in [("Servidor: nombre o dirección", "10.0.2.2" + port + folder), ("Usuario (vacío: invitado)", "prueba"),
                       ("Contraseña", "clave%s1"), ("Nombre en DOCFiles+ (opcional)", "Mi" + kind + port[1:])]:
        tap(hint)
        write(text)
    sh("input keyevent 4")
    time.sleep(1)


def host(path):
    try:
        return open(path).read()
    except OSError:
        return None


def hostwrite(path, text):
    subprocess.run(["sudo", "-u", "prueba", "tee", path], input=text, text=True, stdout=subprocess.DEVNULL, check=True)


def edit(name, text):
    """Hace lo que haría un editor: escribir en la copia de trabajo de ese archivo."""
    root = f"/data/data/{APP}/files/trabajo"
    ids = sh(f"grep -l 'remotePath=.*{name}' {root}/*/datos.properties").split()
    fresh = [i for i in ids if "retired=true" not in sh(f"cat {i}")]
    f = fresh[-1].replace("datos.properties", "contenido")
    sh(f"printf '{text}' > {f}")


@step("smb-buscar")
def _():
    home()
    tap("Barra lateral")
    tap("Añadir conexión")
    tap("Equipo de la red (SMB o FTP)")
    ok("encuentra equipos en la red", find("10.0.2.2", part=True, wait=60))


@step("smb-clave-mala")
def _():
    add("SMB", folder="/pruebas")
    tap("Contraseña") if find("Contraseña", wait=1) else None
    a = [x for x in nodes() if x.get("password") == "true"][0]
    x1, y1, x2, y2 = map(int, re.findall(r"\d+", a["bounds"]))
    sh(f"input tap {(x1 + x2) // 2} {(y1 + y2) // 2}")
    write("mal")
    sh("input keyevent 4")
    tap("Conectar")
    ok("explica que la contraseña no vale", find("no acepta el usuario", part=True, wait=30))


@step("smb-conectar")
def _():
    hostwrite("/srv/smb/remoto.txt", "de la red")
    add("SMB", folder="/pruebas")
    shot("formulario")
    tap("Conectar")
    ok("conecta por SMB y enseña la carpeta", find("remoto.txt", wait=40))


def server(name):
    home()
    tap("Barra lateral")
    tap(name, last=True)


@step("partes-en-servidor")
def _():
    for n in (1, 2, 3):
        subprocess.run(["sudo", "install", "-o", "prueba", f"/tmp/troceado.zip.00{n}", "/srv/smb/"], check=True)
    server("MiSMB")
    tap("troceado.zip.001")
    ok("abre las partes guardadas en el servidor", find("Extraer todo", wait=60))
    tap("Extraer todo")
    ok("las extrae en el servidor", until(lambda: os.path.exists("/srv/smb/troceado/datos.bin") and os.path.getsize("/srv/smb/troceado/datos.bin") == 2500000, 90), str(os.listdir("/srv/smb")))
    subprocess.run("sudo rm -r /srv/smb/troceado /srv/smb/troceado.zip.002", shell=True, check=True)
    server("MiSMB")
    tap("troceado.zip.001")
    ok("si falta una parte, dice cuál", find("troceado.zip.002", part=True, wait=30))
    shot("falta-una-parte")
    subprocess.run("sudo rm /srv/smb/troceado.zip.*", shell=True, check=True)


@step("smb-editar")
def _():
    server("MiSMB")
    tap("remoto.txt")
    ok("abre un archivo del servidor con la app recordada", find("de la red", part=True, wait=30))
    edit("remoto.txt", "editado en el movil")
    sh(f"am start -n {APP}/.MainActivity")
    ok("el cambio llega al servidor", until(lambda: host("/srv/smb/remoto.txt") == "editado en el movil", 60), str(host("/srv/smb/remoto.txt")))
    ok("sin restos en el servidor", os.listdir("/srv/smb") == ["remoto.txt"], str(os.listdir("/srv/smb")))
    # Lo cambia otro equipo mientras se edita aquí.
    time.sleep(6)
    hostwrite("/srv/smb/remoto.txt", "del ordenador")
    edit("remoto.txt", "otra vez en el movil")
    # Durante la subida se ve un nombre provisional: cuenta lo que queda al final.
    state = lambda: {f: host("/srv/smb/" + f) for f in os.listdir("/srv/smb")}
    settled = until(lambda: len(state()) == 2 and not any(f.startswith("docfiles-parte") for f in state()), 60)
    time.sleep(3)
    now = state()
    ok("un conflicto conserva las dos versiones", settled and len(now) == 2, str(now))
    ok("el original tiene lo del ordenador", now.get("remoto.txt") == "del ordenador", str(now))
    ok("la copia tiene lo del movil", any("conflicto" in f and v == "otra vez en el movil" for f, v in now.items()), str(now))
    print("       ", now)
    home()
    ok("la cabecera avisa de las dos versiones", find("Hay dos versiones"))
    server("MiSMB")
    time.sleep(3)
    ok("y las dos se marcan en la lista", len([x for x in nodes() if "Hay dos versiones" in x["text"]]) == 2)
    shot("conflicto-en-la-lista")
    tap("Hay dos versiones")
    ok("los cambios ponen delante lo que necesita atención", find("Necesitan tu atención"))
    shot("cambios")
    tap("Ver las dos")
    shot("ver-las-dos")
    tap("Ya lo he revisado, no avisar más")
    ok("revisado, pasa a los subidos", until(lambda: find("Necesitan tu atención", wait=1) is None, 8) and find("Subidos"))
    home()
    ok("y ya no avisa", find("Hay dos versiones", wait=4) is None)


@step("estados")
def _():
    """Con el servidor parado, espera; al volver, sube y lo dice."""
    server("MiSMB")
    tap("remoto.txt")
    time.sleep(5)
    subprocess.run("sudo systemctl stop smbd", shell=True)
    edit("remoto.txt", "con el servidor parado")
    sh(f"am start -n {APP}/.MainActivity")
    ok("dice que el servidor no responde", find("El servidor no responde", part=True, wait=60))
    time.sleep(1)
    shot("esperando")
    tap("El servidor no responde. Se reintentará")
    ok("está en camino, no como fallo", find("En camino") and find("Necesitan tu atención", wait=1) is None)
    shot("cambios-esperando")
    subprocess.run("sudo systemctl start smbd", shell=True)
    time.sleep(2)
    tap("Reintentar")
    ok("reintentar lo sube", until(lambda: host("/srv/smb/remoto.txt") == "con el servidor parado", 60), str(host("/srv/smb/remoto.txt")))
    time.sleep(2)
    sh("input keyevent 4")
    ok("confirma que está subido", find("Subido: remoto.txt", wait=4))
    shot("subido")
    time.sleep(6)
    ok("y la confirmación se va sola", find("Subido: remoto.txt", wait=1) is None)


DOCX = """import io,sys,zipfile
b=io.BytesIO(); z=zipfile.ZipFile(b,"w"); z.writestr("[Content_Types].xml","<Types/>"); z.writestr("word/document.xml",sys.argv[1]); z.close()
sys.stdout.buffer.write(b.getvalue())"""


@step("office-en-servidor")
def _():
    # Lo que dejaron otros pasos, para que lo de este se vea sin bajar.
    sh(f"rm -rf {BASE}/cifrado* {BASE}/DOCFiles-pruebas* {BASE}/dos.7z {BASE}/ver {BASE}/pos {BASE}/ruta {BASE}/nueva {BASE}/pesado*")
    make = lambda text: subprocess.run([sys.executable, "-c", DOCX, text], capture_output=True).stdout
    open("/tmp/acta.docx", "wb").write(make("primera"))
    subprocess.run("sudo -u prueba cp /tmp/acta.docx /srv/smb/acta.docx", shell=True, check=True)
    open("/tmp/acta2.docx", "wb").write(make("cambiado en Office"))
    adb("push", "/tmp/acta2.docx", "/sdcard/acta2.docx")
    # La app de prueba ocupa el lugar de Word: escribe en lo que recibe solo si es una ruta.
    sh(f"cp /sdcard/acta2.docx {BASE}/local.docx; echo antes > {BASE}/local.docx")
    pruebas()
    tap("local.docx")
    shot("con-que-abrir")
    if find("Siempre", wait=3):
        tap("Word de prueba")
        tap("Siempre")
    ok("Word recibe la ruta de un archivo del móvil", find("Guardado en file:///storage/", part=True, wait=15), str([x["text"] for x in nodes()]))
    ok("y guarda en el propio archivo", sh(f"cmp /sdcard/acta2.docx {BASE}/local.docx && echo igual") == "igual")
    sh(f"rm {BASE}/local.docx")
    server("MiSMB")
    tap("acta.docx")
    ok("la segunda vez abre Word sin preguntar", find("Guardado en file:///storage/", part=True, wait=40), str([x["text"] for x in nodes()]))
    lent = lambda: sh(f"ls /sdcard/Android/media/{APP}/editar/*/acta.docx 2>/dev/null")
    ok("presta el documento a Office por su ruta", until(lambda: "acta.docx" in lent(), 40))
    path = lent().split()[0].replace("/sdcard", "/storage/emulated/0")
    told = sh(f"content query --uri content://{APP}.work{path}")
    ok("le dice la ruta real", f"_data={path}" in told, told)
    sh("input keyevent 4")
    same = lambda: subprocess.run("sudo cmp /tmp/acta2.docx /srv/smb/acta.docx", shell=True, capture_output=True).returncode == 0
    ok("lo guardado en esa copia llega al servidor", until(same, 60))
    subprocess.run("sudo rm /srv/smb/acta.docx", shell=True)


@step("copiar-movil-smb")
def _():
    server("MiSMB")
    pruebas()
    tap("carpeta", long=True)
    tap("Copiar", long=True)
    shot("menu-con-servidor")
    tap("MiSMB", last=True)
    ok("copia una carpeta al servidor", until(lambda: host("/srv/smb/carpeta/dentro/cinco.md") == "contenido cinco\n" and host("/srv/smb/carpeta/cuatro.md") == "contenido cuatro\n", 40), str(os.listdir("/srv/smb")))
    # Los archivos ya están, pero la app aún los comprueba: cerrarla ahora sería cortar la copia.
    until(lambda: not find("Trabajos en marcha", wait=1), 40)
    time.sleep(3)


@step("repetidos-smb")
def _():
    """En un servidor sin papelera."""
    subprocess.run("sudo rm -rf /srv/smb/rep; sudo -u prueba mkdir -p /srv/smb/rep", shell=True, check=True)
    hostwrite("/srv/smb/rep/acta.txt", "vieja")
    sh(f"rm -rf {BASE}/rep; mkdir -p {BASE}/rep; printf nueva > {BASE}/rep/acta.txt")
    def carry(how):
        pruebas()
        tap("rep")
        tap("Seleccionar acta.txt")
        tap(how)
        tap("Barra lateral")
        tap("MiSMB", last=True)
        tap("rep")
        tap("Pegar: 1 elemento", long=True)
    carry("Copiar")
    ok("avisa de que no hay papelera", find("no tiene papelera", part=True, wait=20))
    shot("repetido-smb")
    tap("Conservar los dos")
    ok("conserva los dos", until(lambda: host("/srv/smb/rep/acta (2).txt") == "nueva", 30) and host("/srv/smb/rep/acta.txt") == "vieja")
    carry("Cortar")
    tap("Sobrescribir", wait=20)
    ok("sustituye en el servidor", until(lambda: host("/srv/smb/rep/acta.txt") == "nueva" and not exists("rep/acta.txt"), 30), str(os.listdir("/srv/smb/rep")))
    ok("sin restos", until(lambda: sorted(os.listdir("/srv/smb/rep")) == ["acta (2).txt", "acta.txt"], 10), str(os.listdir("/srv/smb/rep")))
    ok("no ofrece deshacer lo que no puede", find("1 sobrescrito", part=True) and find("Deshacer", wait=1) is None)
    subprocess.run("sudo rm -rf /srv/smb/rep", shell=True)
    sh(f"rm -rf {BASE}/rep")


@step("progreso")
def _():
    subprocess.run("sudo truncate -s 1500M /srv/smb/grande.bin; sudo truncate -s 200M /srv/smb/mediano.bin; sudo chown prueba /srv/smb/*.bin", shell=True, check=True)
    server("MiSMB")
    tap("grande.bin", long=True)
    tap("Seleccionar mediano.bin")
    tap("Copiar")
    tap("Barra lateral")
    tap("Móvil", last=True)
    tap("Download")
    tap("DOCFiles-pruebas")
    tap("destino")
    tap("Pegar: 2 elementos", long=True)
    ok("el icono enseña el avance", find("Trabajos en marcha", wait=15))
    time.sleep(3)
    shot("cuadrado")
    tap("Trabajos en marcha")
    time.sleep(2)
    shot("panel-avance")
    # Con el servidor parado el avance se detiene y se puede leer la pantalla.
    subprocess.run("sudo pkill -STOP smbd", shell=True)
    time.sleep(6)
    seen = " ".join(x["text"] for x in nodes())
    ok("el panel da porcentaje y tamaño", "%" in seen and " de " in seen, seen[:300])
    subprocess.run("sudo pkill -CONT smbd", shell=True)
    sh("input keyevent 4")
    tap("Subir una carpeta")
    ok("se puede seguir usando la app", find("carpeta", wait=5))
    tap("carpeta", long=True)
    ok("mientras copia se puede seleccionar", find("1 seleccionado", part=True, wait=5))
    sh("input keyevent 4")
    if find("Trabajos en marcha", wait=2):
        tap("Trabajos en marcha")
        subprocess.run("sudo pkill -STOP smbd", shell=True)
        time.sleep(6)
        tap("Cancelar")
        subprocess.run("sudo pkill -CONT smbd", shell=True)
        ok("al cancelar, lo que falta vuelve al icono", find("Pegar", part=True, wait=40))
    ok("cancelar no deja archivos a medias", until(lambda: not sh(f"find {BASE}/destino -name '.docfiles-parte*'"), 20))
    # Android cierra la app a mitad de copia.
    tap("Subir una carpeta")
    tap("DOCFiles-pruebas")
    tap("destino")
    tap("Pegar", part=True, long=True)
    time.sleep(5)
    ok("hay una copia a medias", sh(f"find {BASE}/destino -name '.docfiles-parte*'"))
    home()
    ok("al volver avisa de que se cortó", find("Una copia se quedó a medias"))
    shot("copia-cortada")
    tap("Aceptar")
    ok("al volver quita lo que quedó a medias", until(lambda: not sh(f"find {BASE}/destino -name '.docfiles-parte*'"), 10))
    ok("el original sigue", os.path.getsize("/srv/smb/grande.bin") == 1500 * 1024 * 1024)
    subprocess.run("sudo rm /srv/smb/*.bin", shell=True)
    sh(f"rm -f {BASE}/destino/*.bin")


@step("ftps-conectar")
def _():
    add("FTP")
    tap("Conectar")
    ok("avisa del certificado", find("Confiar y conectar", wait=30))
    shot("certificado")
    tap("Confiar y conectar")
    ok("conecta por FTP cifrado", find("Carpeta vacía", wait=40))


@step("ftp-conectar")
def _():
    hostwrite("/srv/ftp2/plano.txt", "sin cifrar")
    add("FTP", port=":2121")
    tap("Conectar")
    ok("avisa de que no cifra", find("no cifra", part=True, wait=30))
    shot("sin-cifrar")
    tap("Conectar", last=True)
    ok("conecta por FTP sin cifrar", find("plano.txt", wait=40))


@step("ftp-editar")
def _():
    server("MiFTP2121")
    tap("plano.txt")
    ok("abre un archivo del FTP", find("sin cifrar", part=True, wait=30))
    edit("plano.txt", "editado por FTP")
    sh(f"am start -n {APP}/.MainActivity")
    ok("sube aunque el FTP no deje renombrar encima", until(lambda: host("/srv/ftp2/plano.txt") == "editado por FTP", 60), str(host("/srv/ftp2/plano.txt")))
    ok("sin restos en el FTP", until(lambda: os.listdir("/srv/ftp2") == ["plano.txt"], 10), str(os.listdir("/srv/ftp2")))


@step("mover-smb-ftp")
def _():
    server("MiFTP")
    server("MiSMB")
    tap("carpeta", long=True)
    tap("Cortar", long=True)
    tap("MiFTP", last=True)
    ok("mueve una carpeta de un servidor a otro", until(
        lambda: host("/srv/ftp/carpeta/dentro/cinco.md") == "contenido cinco\n" and not os.path.exists("/srv/smb/carpeta"), 60),
       str((os.listdir("/srv/ftp"), os.listdir("/srv/smb"))))


@step("borrar-en-servidor")
def _():
    server("MiFTP")
    tap("carpeta", long=True)
    tap("Borrar")
    ok("pregunta antes de borrar", find("¿Borrar para siempre?"))
    shot("borrar-para-siempre")
    ok("no borra sin confirmar", os.path.exists("/srv/ftp/carpeta/cuatro.md"))
    tap("Borrar", last=True)
    ok("borra al confirmar", until(lambda: os.listdir("/srv/ftp") == [], 40), str(os.listdir("/srv/ftp")))


@step("carpeta-borrada-en-servidor")
def _():
    for name, root in [("MiSMB", "/srv/smb"), ("MiFTP", "/srv/ftp")]:
        subprocess.run(f"sudo mkdir -p {root}/lejos1/lejos2/lejos3; sudo touch {root}/lejos1/lejos2/lejos3/dentro.md; sudo chown -R prueba {root}/lejos1", shell=True, check=True)
        server(name)
        for n in ["lejos1", "lejos2", "lejos3"]:
            tap(n, wait=20)
        assert find("dentro.md", wait=20)
        subprocess.run(f"sudo rm -r {root}/lejos1/lejos2", shell=True, check=True)
        pull()
        ok(f"{name}: sube a la primera que existe y lo dice", find("«lejos2» ya no existe", part=True, wait=30), str([x["text"] for x in nodes() if x["text"]]))
        ok(f"{name}: ya no enseña lo borrado", find("dentro.md", wait=1) is None)
        shot("carpeta-borrada-" + name)
        subprocess.run(f"sudo rm -r {root}/lejos1", shell=True, check=True)
    # Con el servidor apagado no se mueve de la carpeta.
    subprocess.run("sudo mkdir -p /srv/smb/lejos4; sudo touch /srv/smb/lejos4/dentro.md; sudo chown -R prueba /srv/smb/lejos4", shell=True, check=True)
    server("MiSMB")
    tap("lejos4", wait=20)
    assert find("dentro.md", wait=20)
    subprocess.run("sudo systemctl stop smbd", shell=True, check=True)
    pull()
    ok("sin red avisa de que la lista puede ser antigua", find("puede ser antigua", part=True, wait=30), str([x["text"] for x in nodes() if x["text"]]))
    shot("lista-antigua")
    ok("y no la da por borrada", find("ya no existe", part=True, wait=5) is None and find("lejos4") and find("dentro.md"))
    subprocess.run("sudo systemctl start smbd; sudo rm -r /srv/smb/lejos4", shell=True, check=True)


# Los casos en los que se podría perder algo: se provocan a mitad de la operación.
def cut(name, target):
    """Corta [name] en la carpeta abierta y lo pega en [target], de las pestañas e historial."""
    tap(name, long=True)
    tap("Cortar", long=True)
    tap(target, last=True)


def parts():
    return [f for f in os.listdir("/srv/smb") if f.startswith("docfiles-parte")]


@step("peligro-original-cambia")
def _():
    """Mientras se mueve una carpeta del servidor, otro equipo cambia un archivo ya copiado."""
    subprocess.run("sudo rm -rf /srv/smb/cambia; sudo mkdir /srv/smb/cambia; sudo truncate -s 500M /srv/smb/cambia/z.bin; "
                   "sudo chmod 777 /srv/smb/cambia; sudo chown -R prueba /srv/smb/cambia", shell=True, check=True)
    hostwrite("/srv/smb/cambia/a.txt", "antes")
    sh(f"rm -rf {BASE}/destino/*")
    pruebas()
    tap("destino")
    server("MiSMB")
    cut("cambia", "destino")
    assert until(lambda: exists("destino/cambia/a.txt"), 60), "no llega a.txt"
    ok("la copia grande sigue en marcha", not exists("destino/cambia/z.bin"))
    hostwrite("/srv/smb/cambia/a.txt", "cambiado por otro equipo")
    ok("acaba de mover", until(lambda: not os.path.exists("/srv/smb/cambia/z.bin"), 180))
    ok("el original cambiado se queda en el servidor", host("/srv/smb/cambia/a.txt") == "cambiado por otro equipo", str(host("/srv/smb/cambia/a.txt")))
    ok("y en el móvil está la copia de antes", read("destino/cambia/a.txt") == "antes", read("destino/cambia/a.txt"))
    ok("lo dice", find("ha cambiado en", part=True, wait=20), str([x["text"] for x in nodes() if x["text"]]))
    shot("peligro-original-cambia-aviso")
    subprocess.run("sudo rm -rf /srv/smb/cambia", shell=True, check=True)
    sh(f"rm -rf {BASE}/destino/*")


def big(name):
    sh(f"mkdir -p {BASE}/peligro; head -c 300000000 /dev/zero > {BASE}/peligro/{name}")
    subprocess.run(f"sudo rm -f /srv/smb/{name}", shell=True, check=True)
    server("MiSMB")
    pruebas()
    tap("peligro")
    cut(name, "MiSMB")
    assert until(parts, 60), "no empieza la subida"


@step("peligro-nombre-repetido")
def _():
    """Mientras sube, otro equipo crea un archivo con el mismo nombre."""
    big("grande.bin")
    hostwrite("/srv/smb/grande.bin", "del otro equipo")
    ok("termina", until(lambda: not parts(), 180), str(os.listdir("/srv/smb")))
    time.sleep(5)
    ok("no pisa el que ha aparecido", os.path.getsize("/srv/smb/grande.bin") == 15, str(os.path.getsize("/srv/smb/grande.bin")))
    ok("el original sigue en el móvil", exists("peligro/grande.bin"))
    shot("peligro-nombre-repetido-aviso")
    subprocess.run("sudo rm -f /srv/smb/grande.bin /srv/smb/docfiles-parte-*", shell=True, check=True)


@step("peligro-subida-cortada")
def _():
    """El servidor desaparece a mitad de la subida."""
    big("cortado.bin")
    time.sleep(1)
    subprocess.run(["sudo", "systemctl", "stop", "smbd"], check=True)
    stopped = time.time()
    time.sleep(40)
    tap("Trabajos en marcha")
    ok("avisa de que no avanza", find("Sin avanzar", part=True, wait=20), str([x["text"] for x in nodes() if x["text"]]))
    shot("peligro-sin-avanzar")
    sh("input keyevent 4")
    ok("avisa del fallo", find("No se ha podido con todo", wait=1200), "sigue sin avisar")
    print(f"ok     tardó en avisar {int(time.time() - stopped)} s", flush=True)
    left = os.listdir("/srv/smb")
    print("ok     tras el corte queda en el servidor:", [(f, os.path.getsize("/srv/smb/" + f)) for f in left], flush=True)
    ok("no queda con su nombre definitivo", "cortado.bin" not in left, str(left))
    ok("el original sigue en el móvil", sh(f"stat -c %s {BASE}/peligro/cortado.bin") == "300000000")
    shot("peligro-subida-cortada-aviso")
    tap("Aceptar") if find("Aceptar", wait=1) else None
    subprocess.run(["sudo", "systemctl", "start", "smbd"], check=True)
    if any(f.startswith("docfiles-parte") for f in os.listdir("/srv/smb")):
        server("MiSMB")
        ok("el resto de la subida cortada se ve", find("docfiles-parte", part=True, wait=20))
    subprocess.run("sudo rm -f /srv/smb/cortado.bin /srv/smb/docfiles-parte-*", shell=True, check=True)
    sh(f"rm -rf {BASE}/peligro")


@step("peligro-certificado")
def _():
    """El servidor FTP cifrado pasa a presentar otro certificado."""
    server("MiFTP")
    assert find("Ordenar", part=True), "no abre MiFTP"
    subprocess.run("sudo openssl req -x509 -newkey rsa:2048 -nodes -days 30 -subj /CN=otro -keyout /etc/ssl/private/ftp.key "
                   "-out /etc/ssl/certs/ftp.pem 2>/dev/null; sudo systemctl restart vsftpd", shell=True, check=True)
    time.sleep(3)
    server("MiFTP")
    ok("no entra con otro certificado", find("ha cambiado, así que no se envía nada", part=True, wait=30), str([x["text"] for x in nodes() if x["text"]]))
    shot("peligro-certificado-aviso")


@step("servidor-apagado")
def _():
    subprocess.run(["sudo", "systemctl", "stop", "vsftpd"], check=True)
    home()
    tap("Barra lateral")
    tap("MiFTP", last=True)
    ok("avisa pronto si el servidor no está", find("No se llega a", part=True, wait=15))


@step("barra-con-servidores")
def _():
    tap("Barra lateral")


def cloud(kind, page):
    sh("echo '_ --disable-fre --no-default-browser-check --no-first-run' > /data/local/tmp/chrome-command-line")
    sh("am set-debug-app --persistent com.android.chrome")
    home()
    tap("Barra lateral")
    tap("Añadir conexión")
    tap(kind)
    shot("formulario-" + kind.replace(" ", ""))
    tap("Iniciar sesión")
    if kind == "Google Drive":
        ok("avisa de que hace falta un identificador propio", find("Sin identificador propio"))
        tap("Probar igualmente")
    chrome = until(lambda: "chrome" in sh("dumpsys activity activities | grep -m1 ResumedActivity"), 40)
    ok(f"{kind}: abre el navegador", chrome)
    time.sleep(12)
    if find("No thanks", wait=2):
        tap("No thanks")
        time.sleep(2)
    shot("acceso-" + kind.replace(" ", ""))
    seen = " ".join(x["text"] for x in nodes())
    ok(f"{kind}: llega a su página de acceso", any(p in seen.lower() for p in page), seen[:400])
    sh(f"am start -n {APP}/.MainActivity")
    tap("Cancelar", wait=20)
    ok(f"{kind}: se puede cancelar", find("Has cancelado", part=True, wait=20))
    home()
    tap("Barra lateral")
    ok(f"{kind}: cancelar no deja una conexión a medias", find(kind, wait=2) is None)


@step("google-drive")
def _():
    cloud("Google Drive", ["accounts.google.com", "sign in", "email or phone"])


@step("kdrive")
def _():
    cloud("kDrive", ["infomaniak"])


@step("tableta-apaisada")
def _():
    pruebas()
    sh("settings put system accelerometer_rotation 0; settings put system user_rotation 1")
    time.sleep(3)
    ok("sigue en su carpeta al girar", find("destino"))
    shot("apaisado")
    sh("settings put system user_rotation 0")
    time.sleep(2)


class Release(http.server.BaseHTTPRequestHandler):
    """Hace de GitHub: la última versión, su manifiesto y el APK, que puede llegar mal o despacio."""
    build, bad, slow, asked, draft = 6, "", 0, 0, False

    def do_GET(self):
        data = open("app-6.apk", "rb").read()
        version = f"99.0.{Release.build}"
        base, file = f"http://10.0.2.2:8099/v{version}/", f"DOCFilesPlus-{version}-android-arm64.apk"
        if self.path == "/latest":
            Release.asked += 1
            data = json.dumps({"tag_name": "v" + version, "draft": False, "prerelease": Release.draft, "published_at": "2026-12-27T10:00:00Z",
                               "body": "### Mejoras\n\n- **Una cosa** nueva.\n- Otra con `código` y <b>etiqueta</b>.",
                               "assets": [{"name": file, "size": len(data), "browser_download_url": base + file},
                                          {"name": "DOCFilesPlus-android-arm64.json", "size": 1, "browser_download_url": base + "DOCFilesPlus-android-arm64.json"}]}).encode()
        elif self.path.endswith(".json"):
            data = json.dumps({"version": version, "compilacion": 6, "commit": "abcdef6", "fecha": "", "plataforma": "android", "arquitectura": "arm64",
                               "canal": "estable", "archivo": file, "tamano": len(data), "sha256": hashlib.sha256(data).hexdigest(),
                               "tag": "v" + version, "version_code": 99000000 + Release.build * 100}).encode()
        elif Release.bad == "tamaño":
            data = data[:-1000]
        elif Release.bad == "huella":
            data = data[:5000] + bytes([data[5000] ^ 1]) + data[5001:]
        self.send_response(200)
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        try:
            for i in range(0, len(data), 1 << 20):
                self.wfile.write(data[i:i + (1 << 20)])
                time.sleep(Release.slow)
        except OSError:
            pass

    def log_message(self, *a):
        pass


@step("actualizar")
def _():
    """La app instalada es la compilación 5 y se le ofrece la 6. Necesita los pasos smb-conectar y smb-editar."""
    version = lambda: re.search(r"versionName=(.*)", sh(f"dumpsys package {APP}"))[1]
    front = lambda: next((l for l in sh("dumpsys activity activities").splitlines() if "ResumedActivity" in l), "")
    installer = lambda: "packageinstaller" in front().lower()
    downloaded = lambda: sh(f"find /sdcard/Android/data/{APP} /data/data/{APP}/cache/compartir -name '*.apk'")

    def search():
        if find("Más opciones", wait=2) is None:
            tap("Barra lateral")
            tap("Móvil", last=True)
        tap("Más opciones")
        tap("Ajustes")
        down()
        tap("Actualizaciones")
        if find("Buscar actualizaciones", wait=3):
            tap("Buscar actualizaciones")

    home()
    ok("una compilación local no avisa", find("Descargar", wait=4) is None)
    search()
    ok("una compilación local lo dice", find("Es una compilación local", part=True))
    print(adb("install", "-r", "app-5.apk"))
    ok("instalada la 5", version().startswith("99.0.5 · compilación 5 · abcdef5"), version())

    home()
    ok("sin red no molesta", find("Descargar", wait=6) is None)
    search()
    ok("a mano dice que no ha podido", find("No se ha podido comprobar", part=True, wait=20))
    shot("sin-red")
    ok("enseña la versión instalada", find("99.0.5 · compilación 5", part=True))
    shot("version")

    web = http.server.ThreadingHTTPServer(("0.0.0.0", 8099), Release)
    threading.Thread(target=web.serve_forever, daemon=True).start()
    Release.build = 5
    home()
    ok("con la misma no avisa", find("Descargar", wait=5) is None and Release.asked > 0)
    search()
    ok("a mano dice que es la última", find("Tienes la última versión (99.0.5)", part=True))
    Release.build, Release.draft = 6, True
    home()
    ok("una versión de prueba no se ofrece", find("Descargar", wait=5) is None)
    Release.draft = False

    Release.build = 6
    home()
    ok("avisa de la nueva", find("Versión 99.0.6 disponible"))
    shot("aviso")
    asked = Release.asked
    sh("input keyevent 3")
    sh(f"am start -n {APP}/.MainActivity")
    time.sleep(3)
    ok("no pregunta más de una vez cada 5 minutos", Release.asked == asked, str(Release.asked - asked))
    tap("Ocultar hasta la siguiente versión")
    home()
    ok("la X la oculta", find("Descargar", wait=5) is None)
    search()
    ok("a mano sale aunque esté oculta", find("Versión 99.0.6 disponible"))
    ok("con su fecha y sus novedades", find("27 de diciembre de 2026", part=True) and find("Una cosa", part=True), str([x["text"] for x in nodes()]))
    time.sleep(1)
    shot("a-mano")
    sh(f"appops set {APP} REQUEST_INSTALL_PACKAGES default")
    tap("Descargar")
    time.sleep(2)
    ok("la primera vez abre el permiso", "settings" in front().lower(), front())
    shot("permiso")
    tap("Allow from this source", part=True)
    sh("input keyevent 4")
    time.sleep(1)
    ok("al volver lo explica", find("vuelve a pulsar", part=True), front())
    shot("vuelve-a-pulsar")

    for bad, words in [("huella", "no es lo publicado"), ("tamaño", "no ha llegado entera")]:
        Release.bad = bad
        tap("Descargar")
        ok(f"rechaza el APK con mal {bad}", find(words, part=True, wait=40) and not installer(), front())
        shot("mal-" + bad)
        ok(f"no se queda el APK con mal {bad}", not downloaded(), downloaded())
    Release.bad = ""

    Release.slow = 1
    tap("Descargar")
    ok("enseña el avance", find("Descargando", part=True, wait=15))
    shot("avance")
    tap("Cancelar la descarga")
    ok("se puede cancelar", find("Descargando", part=True, wait=2) is None)
    ok("cancelar no deja nada", until(lambda: not downloaded(), 10), downloaded())

    # Con una copia en marcha, el instalador espera.
    subprocess.run("sudo truncate -s 1500M /srv/smb/grande.bin; sudo chown prueba /srv/smb/grande.bin", shell=True, check=True)
    Release.slow = 0
    server("MiSMB")
    tap("grande.bin", long=True)
    tap("Copiar")
    tap("Barra lateral")
    tap("Móvil", last=True)
    tap("Download")
    tap("DOCFiles-pruebas")
    tap("destino")
    tap("Pegar", part=True, long=True)
    time.sleep(2)
    subprocess.run("sudo pkill -STOP smbd", shell=True)
    time.sleep(4)
    search()
    tap("Descargar")
    ok("con una copia en marcha espera", find("Se instalará al acabar", part=True, wait=40) and not installer(), front())
    shot("espera-a-la-copia")
    tap("Trabajos en marcha")
    tap("Cancelar", last=True)
    subprocess.run("sudo pkill -CONT smbd", shell=True)
    ok("al acabar la copia abre el instalador", until(installer, 40), front())
    shot("instalador")
    tap("Cancel")
    ok("si se cancela, sigue pudiéndose instalar", find("Instalar"))
    subprocess.run("sudo rm /srv/smb/grande.bin", shell=True)
    sh(f"rm -f {BASE}/destino/*.bin")

    # Con un cambio sin subir, pregunta.
    server("MiSMB")
    tap("remoto.txt")
    time.sleep(4)
    subprocess.run("sudo systemctl stop smbd", shell=True)
    edit("remoto.txt", "sin subir aun")
    sh(f"am start -n {APP}/.MainActivity")
    time.sleep(6)
    if find("Instalar", wait=2) is None:
        search()
        tap("Descargar")
    else:
        tap("Instalar")
    ok("avisa de los cambios sin subir", find("Hay cambios sin subir", wait=40))
    shot("sin-subir")
    tap("Actualizar ya")
    ok("abre el instalador", until(installer, 20), front())
    tap("Update")
    ok("queda instalada la 6", until(lambda: version().startswith("99.0.6 · "), 60), version())
    subprocess.run("sudo systemctl start smbd", shell=True)
    tap("Open", wait=60)
    time.sleep(3)
    ok("se abre actualizada", APP in front(), front())
    ok("tras actualizar ya no avisa", find("Descargar", wait=5) is None)
    ok("el cambio pendiente se sube después", until(lambda: host("/srv/smb/remoto.txt") == "sin subir aun", 90), str(host("/srv/smb/remoto.txt")))
    ok("no se queda el APK", until(lambda: not downloaded(), 10), downloaded())


@step("capturas")
def _():
    """Las de la ayuda, con archivos inventados y en español. Solo si se piden: SOLO="capturas"."""
    if "capturas" not in SOLO:
        return
    HOME = "/sdcard/Documents/Trabajo"
    sh("settings put global device_name 'Tableta de Ana'")
    import zipfile
    with zipfile.ZipFile("tests/muestras/acta.docx") as a, zipfile.ZipFile("/tmp/acta-ayuda.docx", "w") as b:
        for n in a.namelist():
            data = a.read(n)
            if n == "word/document.xml":
                text = re.sub(r"<w:drawing>.*?</w:drawing>", "", data.decode(), flags=re.S)
                for old, new in [("Acta &lt;uno&gt;", "Acta de la reunión"), ("Texto ", "Se aprueba el "), ("negrita", "calendario"), ("cursiva", "el horario"), ("punto a", "Excursión en mayo"),
                                 ("punto b", "Huerto escolar"), ("paso x", "Pedir presupuesto"), ("paso y", "Avisar a las familias"), ("A1", "Lunes"), ("B2", "10:00")]:
                    text = text.replace(old, new)
                data = text.encode()
            b.writestr(n, data)
    sh(f"cmd locale set-app-locales {APP} --locales es-ES")
    sh("settings put global sysui_demo_allowed 1")
    for c in ["enter", "clock -e hhmm 1000", "battery -e level 100 -e plugged false", "network -e wifi show -e level 4 -e mobile hide", "notifications -e visible false"]:
        sh(f"am broadcast -a com.android.systemui.demo -e command {c}")

    def take(name, box=None):
        png = subprocess.run(["adb", "exec-out", "screencap", "-p"], capture_output=True).stdout
        image = Image.open(io.BytesIO(png)).convert("RGB")
        if box:
            image = image.crop((0, int(image.height * box[0]), image.width, int(image.height * box[1])))
        image.thumbnail((540, 1200))
        data = io.BytesIO()
        image.save(data, "WEBP", quality=78, method=6)
        text = base64.b64encode(data.getvalue()).decode()
        for i in range(0, len(text), 4000):
            print(f"##{name}#{text[i:i + 4000]}", flush=True)

    def put(path, days, size=0, source=None):
        sh(f"mkdir -p '{os.path.dirname(path)}'")
        if source:
            adb("push", source, path)
        else:
            sh(f"head -c {size} /dev/urandom > '{path}'")
        sh(f"touch -d '{(time.strftime('%Y-%m-%d', time.localtime(time.time() - days * 86400)))} 09:30' '{path}'")

    sh(f"rm -rf {HOME} /sdcard/Download/DOCFiles-pruebas; mkdir -p {HOME}")
    put(f"{HOME}/Acta reunión.docx", 0, source="/tmp/acta-ayuda.docx")
    put(f"{HOME}/Horario.xlsx", 0, source="tests/muestras/horas.xlsx")
    put(f"{HOME}/Presentación.pptx", 1, source="tests/muestras/charla.pptx")
    for name, days, size in [("Presupuesto 2026.pdf", 1, 184000), ("Notas del curso.md", 3, 5200), ("Lista de clase.csv", 9, 2100), ("Vídeo resumen.mp4", 12, 48000000),
                             ("Fotos excursión/IMG_2041.jpg", 2, 3400000), ("Fotos excursión/IMG_2042.jpg", 2, 3100000), ("Fotos excursión/IMG_2043.jpg", 2, 2900000),
                             ("Plantillas/Carta.docx", 40, 22000), ("Proyectos/Huerto escolar/Plan.docx", 20, 31000)]:
        put(f"{HOME}/{name}", days, size)
    sh(f"cd {HOME}; touch -d '2026-12-20 09:30' 'Fotos excursión' Plantillas Proyectos")
    sh(f"am force-stop {APP}")

    def folder(*names):
        home()
        tap("Barra lateral")
        tap("Trabajo" if fav else "Móvil", last=not fav)
        for n in names if fav else ("Documents", "Trabajo", *names):
            tap(n)
    fav = False
    folder()
    tap("Más opciones")
    tap("Añadir a favoritos")
    fav = True
    folder()
    take("carpeta")
    tap("Barra lateral")
    take("barra-lateral")
    below = at(find("Download"))[1]
    x, y = min((at(n) for n in nodes() if n["text"] == "Trabajo" and at(n)[1] > below), key=lambda p: p[1])
    sh(f"input swipe {x} {y} {x} {y} 800")
    time.sleep(1)
    take("favorito", (0, .75))
    home()
    # Otras carpetas visitadas, para que haya destinos.
    for f in ["Plantillas", "Proyectos", "Fotos excursión"]:
        folder(f)
    folder()
    tap("Seleccionar Acta reunión.docx")
    tap("Seleccionar Horario.xlsx")
    take("seleccion")
    tap("Copiar", long=True)
    time.sleep(1)
    take("copiar-en")
    sh("input keyevent 4")
    with zipfile.ZipFile("/tmp/material.zip", "w") as z:
        z.writestr("Fichas/uno.txt", "uno")
    for n in ["Material del curso.zip", "Fichas de lectura.zip"]:
        put(f"{HOME}/{n}", 0, source="/tmp/material.zip")
    folder()
    tap("Seleccionar Fichas de lectura.zip")
    tap("Seleccionar Material del curso.zip")
    tap("Más opciones", last=True)
    tap("Extraer en…")
    time.sleep(1)
    take("extraer-en")
    sh("input keyevent 4")
    sh(f"rm {HOME}/*.zip")
    put(f"{HOME}/Proyectos/Acta reunión.docx", 6, source="tests/muestras/acta.docx")
    put(f"{HOME}/Proyectos/Horario.xlsx", 6, size=5400)
    folder()
    tap("Seleccionar Acta reunión.docx")
    tap("Seleccionar Horario.xlsx")
    tap("Copiar")
    tap("Proyectos")
    tap("Pegar: 2 elementos", long=True)
    find("Sobrescribir", wait=10)
    time.sleep(1)
    take("repetidos")
    tap("Cancelar")
    sh(f"rm {HOME}/Proyectos/*.docx {HOME}/Proyectos/*.xlsx")
    with zipfile.ZipFile("/tmp/fichas.zip", "w") as z:
        for n in range(1, 7): z.writestr(f"Ficha {n}.txt", "ficha")
    put(f"{HOME}/Fichas de lectura.zip", 0, source="/tmp/fichas.zip")
    folder()
    tap("Seleccionar Fichas de lectura.zip")
    tap("Más opciones", last=True)
    tap("Extraer aquí")
    find("Sueltos aquí", wait=10)
    time.sleep(1)
    take("sueltos")
    tap("Cancelar")
    sh(f"rm {HOME}/*.zip")
    folder()
    tap("Filtrar y buscar")
    write(":doc%s:mes%s")
    time.sleep(1)
    take("filtro")
    folder()
    tap("Ordenar")
    time.sleep(1)
    take("ordenar")
    tap("Agrupar esta carpeta por fecha")
    time.sleep(1)
    take("agrupada")
    tap("Ordenar")
    tap("Agrupar esta carpeta por fecha")
    folder("Fotos excursión")
    tap("Seleccionar todo")
    tap("Cambiar el nombre")
    tap("Buscar")
    write("IMG_")
    tap("Cambiar por")
    write("Excursion%s")
    sh("input keyevent 4") if "mInputShown=true" in sh("dumpsys input_method | grep mInputShown") else None
    time.sleep(1)
    take("renombrar")
    folder()
    tap("Seleccionar Acta reunión.docx")
    tap("Vista previa")
    find("Acta de la", part=True)
    time.sleep(1)
    take("vista-previa", (0, .7))
    folder()
    tap("Seleccionar Lista de clase.csv")
    tap("Borrar", long=True)
    time.sleep(1)
    take("borrar")
    folder()
    tap("Seleccionar Plantillas")
    tap("Seleccionar Proyectos")
    tap("Más opciones", last=True)
    tap("Comprimir…")
    time.sleep(1)
    tap("Comprimir", last=True)
    until(lambda: sh(f"ls {HOME}/*.zip"))
    folder()
    tap("Trabajo.zip")
    time.sleep(1)
    take("comprimido", (0, 1))
    folder()
    sh(f"cp '{HOME}/Notas del curso.md' '{HOME}/Ideas.txt'")
    folder()
    tap("Seleccionar Ideas.txt")
    tap("Más opciones")
    tap("Abrir con…")
    tap("Visor de HTML")
    time.sleep(1)
    take("abrir-con", (.2, .8))
    sh("input keyevent 4")
    sh(f"rm '{HOME}/Ideas.txt'")
    folder()
    sh("am start -n com.microsoft.office.word/es.doc.oficina.Navegador")
    find("Explorar")
    time.sleep(1)
    take("recibido", (.2, .8))
    folder()
    sh("am start -n com.microsoft.office.word/es.doc.oficina.Navegador --es modo texto")
    find("Guardar en…")
    time.sleep(1)
    take("compartir")
    # Un servidor, con los estados de las subidas.
    hostwrite("/srv/smb/Programación.txt", "versión del servidor")
    hostwrite("/srv/smb/Evaluación.txt", "versión del servidor")
    subprocess.run("sudo truncate -s 1500M '/srv/smb/Copia de seguridad.tar'; sudo truncate -s 400M '/srv/smb/Vídeos del curso.zip'; sudo chown prueba /srv/smb/*", shell=True, check=True)
    home()
    tap("Barra lateral")
    tap("Añadir conexión")
    tap("Equipo de la red (SMB o FTP)")
    time.sleep(1)
    tap("SMB", last=True)
    for hint, text in [("Servidor: nombre o dirección", "10.0.2.2/pruebas"), ("Usuario (vacío: invitado)", "prueba"), ("Contraseña", "clave%s1"), ("Nombre en DOCFiles+ (opcional)", "NAS%sde%scasa")]:
        tap(hint)
        write(text)
    sh("input keyevent 4")
    time.sleep(1)
    take("conexion")
    tap("Conectar")
    tap("Programación.txt", wait=40)
    time.sleep(4)
    sh("input keyevent 4")
    time.sleep(1)
    subprocess.run("sudo systemctl stop smbd", shell=True)
    edit("Programaci", "sin red")
    sh(f"am start -n {APP}/.MainActivity")
    find("El servidor no responde", part=True, wait=60)
    time.sleep(1)
    take("esperando")
    subprocess.run("sudo systemctl start smbd", shell=True)
    time.sleep(6)
    server("NAS de casa")
    tap("Evaluación.txt", wait=30)
    time.sleep(4)
    sh("input keyevent 4")
    time.sleep(1)
    hostwrite("/srv/smb/Evaluación.txt", "cambiado en el ordenador")
    edit("Evaluaci", "cambiado en el movil")
    sh(f"am start -n {APP}/.MainActivity")
    find("Hay dos versiones", wait=60)
    subprocess.run("sudo systemctl stop smbd", shell=True)
    edit("Programaci", "otra vez sin red")
    sh(f"am start -n {APP}/.MainActivity")
    tap("Hay dos versiones", wait=30)
    find("El servidor no responde", part=True, wait=60)
    time.sleep(1)
    take("cambios")
    tap("Ver las dos")
    time.sleep(1)
    take("conflicto")
    subprocess.run("sudo systemctl start smbd", shell=True)
    server("NAS de casa")
    tap("Seleccionar Copia de seguridad.tar", wait=30)
    tap("Seleccionar Vídeos del curso.zip")
    tap("Copiar")
    tap("Barra lateral")
    tap("Trabajo")
    tap("Pegar", part=True, long=True)
    time.sleep(4)
    tap("Trabajos en marcha")
    time.sleep(3)
    subprocess.run("sudo pkill -STOP smbd", shell=True)
    time.sleep(3)
    take("avance")
    subprocess.run("sudo pkill -CONT smbd", shell=True)


def box(a):
    return tuple(map(int, re.findall(r"\d+", a["bounds"])))


def centre(label, **k):
    a = find(label, **k)
    if a is None:
        raise RuntimeError(f"no aparece «{label}»")
    x1, y1, x2, y2 = box(a)
    return (x1 + x2) // 2, (y1 + y2) // 2


def drag(label, to):
    """Mantiene pulsado un archivo y lo suelta en otro punto."""
    x, y = centre(label)
    sh(f"input draganddrop {x} {y} {to[0]} {to[1]} 2000")
    time.sleep(1.5)


@step("dos-paneles")
def _():
    sh(f"rm -rf {BASE}/paneles; mkdir -p {BASE}/paneles/origen {BASE}/paneles/llegada")
    for name in ["uno", "dos", "tres", "cuatro"]:
        sh(f"echo '{name}' > {BASE}/paneles/origen/{name}.txt")
    there = lambda p: exists(f"paneles/{p}")
    try:
        # Una tableta en vertical: 800 x 1280 dp.
        sh("wm size 1600x2560; wm density 320")
        time.sleep(3)
        home()

        def open_in(folder):
            tap("Barra lateral")
            # La Tableta de «Conexiones»: en el historial de la barra y en la ruta de detrás salen otras.
            below = box(find("Conexiones"))[3]
            device = next(box(x) for x in nodes() if x["text"] == "Tableta" and box(x)[0] < 640 and box(x)[1] > below)
            sh(f"input tap {(device[0] + device[2]) // 2} {(device[1] + device[3]) // 2}")
            for label in ["Download", "DOCFiles-pruebas", "paneles", folder]:
                # Mientras no se lee la carpeta, ese nombre solo está en la ruta del otro panel.
                time.sleep(2)
                tap(label, last=True)

        def touch(pane):
            """Toca un hueco de la ruta de un panel, para pasar a él sin abrir nada."""
            ups = [box(a) for a in nodes() if a["content-desc"] == "Subir una carpeta"]
            sh(f"input tap 1200 {(ups[pane][1] + ups[pane][3]) // 2}")
            time.sleep(1)

        # En el borde: en el centro está el botón de conectar OneDrive.
        sh("input tap 200 500")
        time.sleep(1)
        open_in("origen")
        sh("input tap 200 1900")
        time.sleep(1)
        shot("paneles-segundo")
        open_in("llegada")
        ups = [box(a) for a in nodes() if a["content-desc"] == "Subir una carpeta"]
        ok("en vertical hay dos paneles, uno encima del otro", len(ups) == 2 and ups[1][1] > ups[0][1] + 500, str(ups))
        ok("cada uno en su carpeta", find("uno.txt") and find("Carpeta vacía"))
        shot("paneles-vertical")

        tap("uno.txt", long=True)
        ok("mantener pulsado sin mover elige", find("Copiar al otro panel"))
        shot("paneles-seleccion")
        tap("Copiar al otro panel")
        ok("copia al otro panel", until(lambda: there("llegada/uno.txt")) and there("origen/uno.txt"))

        tap("dos.txt", long=True)
        tap("Mover al otro panel")
        ok("mueve al otro panel", until(lambda: there("llegada/dos.txt") and not there("origen/dos.txt")))

        tap("tres.txt", long=True)
        tap("tres.txt", long=True)
        ok("otra pulsación larga lo suelta", find("Copiar al otro panel", wait=2) is None)

        drag("tres.txt", (800, 2000))
        ok("al soltar en el otro pregunta", find("Copiar aquí") and find("Mover aquí"))
        shot("paneles-soltar")
        ok("todavía no ha hecho nada", not there("llegada/tres.txt"))
        tap("Copiar aquí")
        ok("arrastrar y copiar", until(lambda: there("llegada/tres.txt")) and there("origen/tres.txt"))
        time.sleep(2)

        drag("cuatro.txt", (800, 2000))
        tap("Mover aquí")
        ok("arrastrar y mover", until(lambda: there("llegada/cuatro.txt") and not there("origen/cuatro.txt")))
        time.sleep(2)

        def asks():
            return find("ya existe en llegada", part=True, wait=15) and all(find(b) for b in ["Conservar los dos", "Omitir", "Sobrescribir", "Solo si es más nuevo"])

        # «uno.txt» ya está en los dos paneles.
        for way in ["copiar", "mover"]:
            tap("uno.txt", long=True)
            tap(f"{way.capitalize()} al otro panel")
            ok(f"botón {way}: pregunta como siempre", asks())
            shot(f"paneles-ya-existe-{way}")
            tap("Cancelar")
            time.sleep(1)
        for way in ["Copiar", "Mover"]:
            drag("uno.txt", (800, 2300))
            tap(f"{way} aquí")
            ok(f"arrastrar y {way.lower()}: pregunta como siempre", asks())
            tap("Cancelar")
            time.sleep(1)
        ok("al cancelar no cambia nada", there("origen/uno.txt") and there("llegada/uno.txt"))

        # Cada panel con su filtro.
        touch(0)
        tap("Filtrar y buscar")
        write("uno")
        close_keyboard()
        touch(1)
        ok("el otro panel no tiene filtro", find("Cerrar el filtro", wait=2) is None and find("dos.txt"))
        touch(0)
        close_keyboard()
        ok("al volver sigue puesto", find("Cerrar el filtro") and find("uno", wait=3))
        shot("paneles-filtro")
        tap("Cerrar el filtro")

        sh("wm size 2560x1600")
        time.sleep(4)
        ups = [box(a) for a in nodes() if a["content-desc"] == "Subir una carpeta"]
        ok("en horizontal, uno al lado del otro", len(ups) == 2 and ups[1][0] > ups[0][0] + 500, str(ups))
        shot("paneles-horizontal")

        tap("Más opciones", last=True)
        tap("Un solo panel")
        time.sleep(2)
        ups = [a for a in nodes() if a["content-desc"] == "Subir una carpeta"]
        ok("se puede dejar en un panel", len(ups) == 1, str(len(ups)))
        shot("paneles-uno-solo")
        tap("Más opciones", last=True)
        tap("Dos paneles")
        time.sleep(2)
        ok("y volver a dos", len([a for a in nodes() if a["content-desc"] == "Subir una carpeta"]) == 2)
    finally:
        sh("wm size reset; wm density reset")
        time.sleep(3)


left = sh(f"find {BASE} -name '.docfiles-parte*'")
ok("no deja restos", not left, left)
log = adb("logcat", "-d", "-b", "main,crash,system")
open(f"{OUT}/logcat.txt", "w").write(log)
crash = [l for l in log.splitlines() if "FATAL EXCEPTION" in l and "UiAutomation" not in l or f"ANR in {APP}" in l or f"Process: {APP}" in l]
ok("sin cierres inesperados", not crash, "\n".join(crash[:40]))
print("memoria:", next((l for l in sh(f"dumpsys meminfo {APP}").splitlines() if "TOTAL PSS" in l or "TOTAL:" in l), "?").strip())
print(f"\n{len(failed)} fallos")
sys.exit(bool(failed))
