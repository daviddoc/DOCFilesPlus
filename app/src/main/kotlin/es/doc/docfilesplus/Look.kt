package es.doc.docfilesplus

/** Colores, tema y qué dibujo le toca a cada archivo. Sin nada de Android, para poder comprobarlo. */
object Look {
    enum class Theme(val label: String) { DARK("Oscuro"), LIGHT("Claro"), SYSTEM("Como el sistema") }

    enum class Icons(val label: String) { OWN("Con la extensión"), BREEZE("Breeze") }

    enum class Folder(val label: String, private val dark: Int, private val light: Int) {
        BLUE("Azul", 0x3DAEE9, 0x3DAEE9),
        MUTED("Azul apagado", 0x4A7298, 0x3F6488),
        GREY("Gris claro", 0xC3C8CF, 0xAEB5BE),
        YELLOW("Amarillo", 0xFFCF48, 0xF5BF2B);

        fun color(onLight: Boolean) = solid(if (onLight) light else dark)
    }

    class Palette(
        val light: Boolean,
        background: Int, surface: Int, line: Int, odd: Int, chip: Int, text: Int, dim: Int, faint: Int,
        accent: Int, selected: Int, warn: Int, bad: Int, good: Int, info: Int,
        border: Int, rule: Int, snack: Int, gauge: Int, desk: Int,
    ) {
        val background = solid(background)
        /** Barras y paneles. */
        val surface = solid(surface)
        val line = solid(line)
        /** Una fila sí y otra no. */
        val odd = solid(odd)
        val chip = solid(chip)
        val text = solid(text)
        val dim = solid(dim)
        val faint = solid(faint)
        val accent = solid(accent)
        val selected = solid(selected)
        val warn = solid(warn)
        val bad = solid(bad)
        val good = solid(good)
        val info = solid(info)
        /** El borde de la hoja con la extensión. */
        val border = solid(border)
        /** La raya que separa lo fijado y las carpetas del resto. */
        val rule = solid(rule)
        val snack = solid(snack)
        /** Lo que falta por llenar en el cuadrado de los trabajos, con letra blanca encima. */
        val gauge = solid(gauge)
        /** Detrás de las páginas de un PDF, que son blancas. */
        val desk = solid(desk)
    }

    /** Los colores de DOCFiles de escritorio. */
    val DARK = Palette(
        false, background = 0x121214, surface = 0x18181B, line = 0x27272A, odd = 0x1C1C1F, chip = 0x2C2C31, text = 0xE4E4E7, dim = 0xA1A1AA, faint = 0x7C7C86,
        accent = 0x3B82F6, selected = 0x1F3458, warn = 0xFBBF24, bad = 0xF87171, good = 0x4ADE80, info = 0x60A5FA,
        border = 0x71717A, rule = 0x52525B, snack = 0x3F3F46, gauge = 0x2C2C31, desk = 0x121214,
    )
    val LIGHT = Palette(
        true, background = 0xFFFFFF, surface = 0xF1F1F3, line = 0xDCDCE0, odd = 0xF6F6F8, chip = 0xE6E6EA, text = 0x18181B, dim = 0x52525B, faint = 0x65656E,
        accent = 0x2563EB, selected = 0xD6E6FE, warn = 0x92400E, bad = 0xB91C1C, good = 0x166534, info = 0x1D4ED8,
        border = 0x8A8A94, rule = 0xA1A1AA, snack = 0xD4D4D8, gauge = 0x63636B, desk = 0xD4D4D8,
    )

    private fun solid(rgb: Int) = rgb or (0xFF shl 24)

    /** El dibujo de Breeze de cada tipo: `bz_` y este nombre. */
    fun breeze(name: String) = TYPES[Paths.extension(name)]
        // Las partes «.001», «.r00», «.z01» son de un comprimido.
        ?: Archives.volume(name)?.let { TYPES[Paths.extension(it.first.removeSuffix(".001"))] } ?: "unknown"

    private val TYPES: Map<String, String> = listOf(
        "word" to "doc docx docm dot dotx odt ott rtf",
        "excel" to "xls xlsx xlsm xlsb xlt xltx ods ots",
        "powerpoint" to "ppt pptx pptm pps ppsx pot potx odp otp",
        "pdf" to "pdf",
        "text" to "txt nfo ini conf cfg properties tex",
        "log" to "log",
        "markdown" to "md markdown",
        "csv" to "csv tsv",
        "book" to "epub mobi azw azw3 fb2 cbz cbr djvu",
        "html" to "html htm mhtml url",
        "css" to "css scss sass less",
        "javascript" to "js mjs ts jsx tsx",
        "json" to "json yaml yml toml",
        "xml" to "xml opml xsd xsl",
        "script" to "c h cpp hpp cs rs go rb lua php swift gradle ps1 bat cmd",
        "shell" to "sh bash",
        "python" to "py ipynb",
        "java" to "java kt kts",
        "sql" to "sql",
        "database" to "db sqlite sqlite3 mdb accdb",
        "image" to "jpg jpeg png gif webp bmp tif tiff heic heif avif ico raw cr2 nef arw dng psd xcf kra",
        "svg" to "svg ai eps",
        "video" to "mp4 mkv avi mov webm m4v mpg mpeg wmv ogv 3gp flv",
        "audio" to "mp3 m4a aac flac wav ogg oga opus wma aif aiff mid midi amr",
        "zip" to "zip jar",
        "sevenzip" to "7z",
        "rar" to "rar",
        "tar" to "tar gz tgz bz2 tbz2 tbz xz txz zst tzst deb rpm",
        "apk" to "apk apks xapk aab",
        "windows" to "exe msi dll",
        "disk" to "iso img dmg vhd vdi",
        "font" to "ttf otf woff woff2",
        "key" to "crt cer pem key p12 pfx",
        "calendar" to "ics",
        "contact" to "vcf",
        "mail" to "eml msg",
        "torrent" to "torrent",
        "subtitles" to "srt vtt sub ass",
    ).flatMap { (icon, all) -> all.split(' ').map { it to icon } }.toMap()

    val breezeNames get() = TYPES.values.toSet() + "unknown"

    /** Descargas, Documentos… llevan su dibujo, pero solo en la raíz del dispositivo o de la nube. */
    fun special(path: String): String? {
        val name = path.substringAfter(':', "")
        return if ('/' in name) null else FOLDERS[name.lowercase()]
    }

    private val FOLDERS: Map<String, String> = mapOf(
        "download" to "download", "downloads" to "download", "descargas" to "download",
        "documents" to "documents", "documentos" to "documents",
        "pictures" to "pictures", "imágenes" to "pictures", "dcim" to "pictures", "fotos" to "pictures",
        "music" to "music", "música" to "music",
        "movies" to "videos", "videos" to "videos", "vídeos" to "videos",
    )

    /** El mismo estilo de las páginas con los colores del tema claro. */
    fun style(dark: String, light: Boolean) = if (!light) dark else CSS.entries.fold(dark) { css, (from, to) -> css.replace(from, to) }

    private val CSS = linkedMapOf(
        "background:#121214;color:#e4e4e7" to "background:#ffffff;color:#18181b",
        "background:#1c1c1f" to "background:#f1f1f3",
        "#3f3f46" to "#d4d4d8", "#a1a1aa" to "#52525b", "#3b82f6" to "#2563eb", "#60a5fa" to "#1d4ed8", "#a78bfa" to "#6d28d9",
        "#8b949e" to "#6b7280", "#86efac" to "#15803d", "#fdba74" to "#b45309", "#93c5fd" to "#1d4ed8",
        "mark{background:#854d0e;color:#fff}" to "mark{background:#fde68a;color:#18181b}",
    )
}
