package es.doc.docfilesplus

import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.helpers.DefaultHandler
import java.io.File
import java.io.IOException
import java.io.StringReader
import java.util.Base64
import java.util.zip.ZipFile
import javax.xml.parsers.SAXParserFactory

/** Lo que la vista previa convierte a HTML sencillo. Sin Android, para poder probarlo. */
object Viewers {
    private const val MAX_ROWS = 5000
    private const val MAX_COLUMNS = 100
    private const val MAX_OUT = 3_000_000
    private const val MAX_PICTURES = 12_000_000L
    private const val CUT = "<p class=\"note\">El documento sigue, pero es demasiado largo para la vista previa. Ábrelo para verlo entero.</p>"

    private fun esc(text: String) = Markdown.escape(text)

    // ---------- CSV y TSV ----------

    /** El separador que más se repite en la primera línea, fuera de las comillas. */
    fun separator(text: String): Char {
        val count = HashMap<Char, Int>()
        var quoted = false
        for (c in text) {
            if (c == '"') quoted = !quoted
            else if (!quoted && c == '\n') break
            else if (!quoted && c in ";,\t|") count.merge(c, 1, Int::plus)
        }
        return count.maxByOrNull { it.value }?.key ?: ','
    }

    fun rows(text: String, separator: Char = separator(text), most: Int = MAX_ROWS): List<List<String>> {
        val rows = ArrayList<List<String>>()
        var row = ArrayList<String>()
        val cell = StringBuilder()
        var quoted = false
        var i = 0
        while (i < text.length && rows.size < most) {
            val c = text[i]
            when {
                quoted && c == '"' && text.getOrNull(i + 1) == '"' -> { cell.append('"'); i++ }
                quoted && c == '"' -> quoted = false
                quoted -> cell.append(c)
                c == '"' && cell.isEmpty() -> quoted = true
                c == separator -> { row.add(cell.toString()); cell.setLength(0) }
                c == '\n' -> { row.add(cell.toString()); cell.setLength(0); rows.add(row); row = ArrayList() }
                c != '\r' -> cell.append(c)
            }
            i++
        }
        if (rows.size < most && (cell.isNotEmpty() || row.isNotEmpty())) { row.add(cell.toString()); rows.add(row) }
        return rows
    }

    fun table(text: String, tabs: Boolean): String {
        val rows = rows(text, if (tabs) '\t' else separator(text), MAX_ROWS + 1)
        if (rows.isEmpty()) return "<p class=\"note\">El archivo está vacío</p>"
        val columns = minOf(rows.maxOf { it.size }, MAX_COLUMNS)
        val out = StringBuilder("<div class=\"wide\"><table class=\"sheet\">")
        var shown = 0
        for ((index, row) in rows.take(MAX_ROWS).withIndex()) {
            if (out.length > MAX_OUT) break
            val tag = if (index == 0) "th" else "td"
            out.append("<tr><td class=\"note\">").append(index + 1).append("</td>")
            for (c in 0 until columns) out.append('<').append(tag).append('>').append(esc(row.getOrElse(c) { "" })).append("</").append(tag).append('>')
            out.append("</tr>")
            shown++
        }
        out.append("</table></div>")
        if (shown < rows.size) out.append(CUT)
        return out.toString()
    }

    // ---------- JSON ----------

    /** Pone sangrías sin cambiar nada de lo escrito. `null` si no parece JSON entero. */
    fun pretty(text: String): String? {
        val trimmed = text.trim()
        if (trimmed.isEmpty() || trimmed[0] !in "{[") return null
        val out = StringBuilder()
        val open = ArrayList<Char>()
        var quoted = false
        var i = 0
        fun line() { out.append('\n'); repeat(open.size) { out.append("  ") } }
        while (i < trimmed.length) {
            val c = trimmed[i]
            if (quoted) {
                out.append(c)
                if (c == '\\' && i + 1 < trimmed.length) out.append(trimmed[++i])
                else if (c == '"') quoted = false
            } else when (c) {
                '"' -> { quoted = true; out.append(c) }
                '{', '[' -> {
                    var next = i + 1
                    while (next < trimmed.length && trimmed[next].isWhitespace()) next++
                    val end = if (c == '{') '}' else ']'
                    if (trimmed.getOrNull(next) == end) { out.append(c).append(end); i = next }
                    else {
                        if (open.size > 60) return null
                        out.append(c); open.add(end); line()
                    }
                }
                '}', ']' -> {
                    if (open.removeLastOrNull() != c) return null
                    line(); out.append(c)
                }
                ',' -> { out.append(c); line() }
                ':' -> out.append(": ")
                else -> if (!c.isWhitespace()) out.append(c)
            }
            if (out.length > MAX_OUT) return null
            i++
        }
        return if (quoted || open.isNotEmpty()) null else out.toString()
    }

    // ---------- colores del código ----------

    private val hashed = setOf("py", "sh", "ps1", "rb", "yaml", "yml", "toml", "ini", "conf", "cfg", "properties", "gitignore", "gradle")
    private val slashed = setOf("rs", "c", "h", "cpp", "cs", "java", "kt", "js", "ts", "jsx", "tsx", "css", "scss", "json", "php", "go", "gradle")
    private val words = setOf(
        "abstract", "and", "as", "async", "await", "bool", "boolean", "break", "case", "catch", "char", "class", "const", "continue", "crate", "data", "def",
        "default", "defer", "del", "do", "double", "echo", "elif", "else", "end", "enum", "except", "export", "extends", "false", "False", "fi", "final",
        "finally", "float", "fn", "for", "from", "fun", "func", "function", "go", "if", "impl", "implements", "import", "in", "int", "interface", "is",
        "lambda", "let", "long", "match", "mod", "mut", "new", "nil", "None", "not", "null", "object", "or", "override", "package", "pass", "private",
        "protected", "pub", "public", "raise", "return", "select", "self", "static", "string", "struct", "super", "switch", "then", "this", "throw",
        "throws", "trait", "true", "True", "try", "type", "typeof", "use", "val", "var", "void", "when", "where", "while", "with", "yield",
    )
    private val sql = setOf("select", "from", "where", "insert", "into", "update", "delete", "create", "table", "join", "left", "on", "group", "by", "order", "and", "or", "not", "null", "values", "set", "drop", "alter", "as", "limit")

    /** ¿Se sabe colorear? */
    fun isCode(ext: String) = ext in hashed || ext in slashed || ext in setOf("sql", "lua", "xml", "html", "htm", "svg", "bat", "cmd", "tex")

    /** Comentarios, cadenas, números y palabras del lenguaje. No entiende el lenguaje: solo ayuda a leer. */
    fun highlight(text: String, ext: String): String {
        if (!isCode(ext) || text.length > 400_000) return esc(text)
        val markup = ext in setOf("xml", "html", "htm", "svg")
        val comment = buildList {
            if (ext in slashed) { add("/\\*[\\s\\S]*?\\*/"); if (ext != "css") add("(?<![:\\w])//[^\\n]*") }
            if (ext in hashed || ext == "php") add("(?<![^\\s;])#[^\\n]*")
            if (ext == "sql" || ext == "lua") add("--[^\\n]*")
            if (markup) add("<!--[\\s\\S]*?-->")
            if (ext == "tex") add("(?<!\\\\)%[^\\n]*")
            if (ext == "bat" || ext == "cmd") add("(?m:^\\s*(?:::|(?i:rem)\\b)[^\\n]*)")
        }.joinToString("|").ifEmpty { "(?!)" }
        // En el marcado, las comillas solo cuentan dentro de una etiqueta: un apóstrofo suelto no abre nada.
        val quoted = if (markup) "(?<==)(?:\"[^\"]*\"|'[^']*')" else "\"(?:\\\\.|[^\"\\\\\\n])*\"|'(?:\\\\.|[^'\\\\\\n])*'"
        val word = if (markup) "</?[A-Za-z][\\w:.-]*|/?>" else "\\b[A-Za-z_]\\w*\\b"
        val token = Regex("($comment)|($quoted)|(\\b\\d[\\d_]*(?:\\.\\d+)?\\b)|($word)")
        val out = StringBuilder()
        var last = 0
        for (m in token.findAll(text)) {
            val kind = when {
                m.groups[1] != null -> "c"
                m.groups[2] != null -> "s"
                m.groups[3] != null -> "d"
                markup || (if (ext == "sql") m.value.lowercase() in sql else m.value in words) -> "k"
                else -> continue
            }
            out.append(esc(text.substring(last, m.range.first))).append("<span class=\"h").append(kind).append("\">").append(esc(m.value)).append("</span>")
            last = m.range.last + 1
        }
        return out.append(esc(text.substring(last))).toString()
    }

    // ---------- XML de los documentos ----------

    private fun parse(zip: ZipFile, name: String, handler: DefaultHandler) {
        val entry = zip.getEntry(name) ?: return
        zip.getInputStream(entry).use { SAXParserFactory.newInstance().newSAXParser().parse(it, handler) }
    }

    /** Un documento preparado a propósito podría pedir otros archivos: no se le da ninguno. */
    private open class Safe : DefaultHandler() {
        override fun resolveEntity(publicId: String?, systemId: String?) = InputSource(StringReader(""))
    }

    private fun <T> opened(file: File, block: (ZipFile) -> T): T = try {
        ZipFile(file).use(block)
    } catch (e: org.xml.sax.SAXException) {
        throw IOException("El documento está dañado", e)
    } catch (e: java.util.zip.ZipException) {
        throw IOException("El documento está dañado o tiene contraseña", e)
    }

    private class Pictures(private val zip: ZipFile) {
        private var total = 0L
        fun data(path: String): String? {
            val type = when (Paths.extension(path)) { "png" -> "png"; "jpg", "jpeg" -> "jpeg"; "gif" -> "gif"; "webp" -> "webp"; "svg" -> "svg+xml"; else -> return null }
            val entry = zip.getEntry(path) ?: return null
            if (entry.size < 0 || total + entry.size > MAX_PICTURES) return null
            val bytes = zip.getInputStream(entry).use { it.readBytes() }
            total += bytes.size
            return "data:image/$type;base64," + Base64.getEncoder().encodeToString(bytes)
        }
    }

    // ---------- LibreOffice ----------

    private class Enough : RuntimeException()

    /** ODT, ODS y ODP: el texto, los títulos, las listas, las tablas y las imágenes. */
    fun openDocument(file: File): String = opened(file) { zip ->
        val out = StringBuilder()
        val pictures = Pictures(zip)
        val closing = ArrayList<String>()
        if (zip.getEntry("content.xml") == null) throw IOException("El documento está dañado o tiene contraseña")
        try {
            parse(zip, "content.xml", object : Safe() {
                private var inside = false
                private var rows = 0
                private var cells = 0
                private var repeat = 1
                private var empty = 0
                private var start = 0

                override fun startElement(uri: String?, local: String?, name: String, a: Attributes) {
                    if (out.length > MAX_OUT) throw Enough()
                    if (name == "office:body") inside = true
                    if (!inside) return
                    val close = when (name) {
                        "text:h" -> "h${(a.getValue("text:outline-level")?.toIntOrNull() ?: 1).coerceIn(1, 6)}".also { out.append("<$it>") }
                        "text:p" -> "p".also { out.append("<p>") }
                        "text:list" -> "ul".also { out.append("<ul>") }
                        "text:list-item" -> "li".also { out.append("<li>") }
                        "table:table" -> {
                            rows = 0
                            a.getValue("table:name")?.takeIf { zip.getEntry("mimetype") != null && it.isNotEmpty() }?.let { out.append("<h3>").append(esc(it)).append("</h3>") }
                            out.append("<div class=\"wide\"><table class=\"sheet\">")
                            "table"
                        }
                        "table:table-row" -> { rows++; cells = 0; empty = 0; out.append("<tr>"); "tr" }
                        "table:table-cell", "table:covered-table-cell" -> {
                            // Una hoja acaba en miles de celdas vacías repetidas: solo se escriben si detrás viene algo.
                            repeat = a.getValue("table:number-columns-repeated")?.toIntOrNull() ?: 1
                            start = out.length
                            out.append("<td>")
                            "td"
                        }
                        "draw:page" -> "section".also { out.append("<section>") }
                        "draw:image" -> { a.getValue("xlink:href")?.let(pictures::data)?.let { out.append("<img src=\"").append(it).append("\">") }; "" }
                        "text:tab" -> { out.append("\u2003"); "" }
                        "text:s" -> { out.append("\u00a0".repeat((a.getValue("text:c")?.toIntOrNull() ?: 1).coerceIn(1, 200))); "" }
                        "text:line-break" -> { out.append("<br>"); "" }
                        else -> ""
                    }
                    closing.add(close)
                }

                override fun endElement(uri: String?, local: String?, name: String) {
                    if (!inside) return
                    if (name == "office:body") { inside = false; return }
                    val close = closing.removeLastOrNull() ?: return
                    if (close == "td") {
                        out.append("</td>")
                        if (out.substring(start) == "<td></td>") {
                            out.setLength(start)
                            empty += repeat
                        } else {
                            val cell = out.substring(start)
                            out.setLength(start)
                            repeat(minOf(empty, MAX_COLUMNS - cells).coerceAtLeast(0)) { out.append("<td></td>"); cells++ }
                            empty = 0
                            repeat(minOf(repeat, MAX_COLUMNS - cells).coerceAtLeast(0)) { out.append(cell); cells++ }
                        }
                    } else if (close.isNotEmpty()) {
                        out.append("</").append(close).append('>')
                        if (close == "table") out.append("</div>")
                        if (close == "tr" && rows >= MAX_ROWS) throw Enough()
                    }
                }

                override fun characters(ch: CharArray, start: Int, length: Int) { if (inside) out.append(esc(String(ch, start, length))) }
            })
        } catch (e: Enough) {
            out.append(CUT)
        }
        out.toString().replace("<tr></tr>", "")
    }

    // ---------- RTF ----------

    private val skipped = setOf("fonttbl", "colortbl", "stylesheet", "info", "pict", "object", "header", "footer", "headerl", "headerr", "footerl", "footerr", "themedata", "datastore", "latentstyles", "listtable", "listoverridetable", "rsidtbl", "generator", "xmlnstbl", "fldinst")

    /** El texto de un RTF con sus negritas, cursivas, subrayados y párrafos. */
    fun rtf(text: String): String {
        if (!text.startsWith("{\\rtf")) throw IOException("No es un documento RTF")
        class State(var bold: Boolean = false, var italic: Boolean = false, var under: Boolean = false, var skip: Boolean = false, var uc: Int = 1)
        val stack = ArrayList<State>()
        var state = State()
        val out = StringBuilder("<p>")
        var shown = State()
        var pending = 0
        val latin = charset("windows-1252")
        /** Las marcas se cierran antes de cambiar de párrafo, para que no se crucen. */
        fun close() {
            if (shown.under) out.append("</u>")
            if (shown.italic) out.append("</i>")
            if (shown.bold) out.append("</b>")
            shown = State()
        }
        fun paragraph() {
            if (state.skip) return
            close()
            out.append("</p><p>")
        }
        fun emit(s: String) {
            if (state.skip) return
            if (shown.bold != state.bold || shown.italic != state.italic || shown.under != state.under) {
                close()
                if (state.bold) out.append("<b>")
                if (state.italic) out.append("<i>")
                if (state.under) out.append("<u>")
                shown = State(state.bold, state.italic, state.under)
            }
            out.append(esc(s))
        }
        var i = 0
        while (i < text.length && out.length < MAX_OUT) {
            val c = text[i]
            when (c) {
                '{' -> { stack.add(state); state = State(state.bold, state.italic, state.under, state.skip, state.uc) }
                '}' -> state = stack.removeLastOrNull() ?: state
                '\r', '\n' -> Unit
                '\\' -> {
                    val next = text.getOrNull(i + 1) ?: break
                    if (next.isLetter()) {
                        var j = i + 1
                        while (j < text.length && text[j].isLetter()) j++
                        val word = text.substring(i + 1, j)
                        var k = j
                        if (k < text.length && (text[k] == '-' || text[k].isDigit())) { k++; while (k < text.length && text[k].isDigit()) k++ }
                        val number = text.substring(j, k).toIntOrNull()
                        if (k < text.length && text[k] == ' ') k++
                        when (word) {
                            "par", "row" -> paragraph()
                            "line" -> if (!state.skip) out.append("<br>")
                            "tab", "cell" -> emit("\u2003")
                            "b" -> state.bold = number != 0
                            "i" -> state.italic = number != 0
                            "ul" -> state.under = number != 0
                            "ulnone" -> state.under = false
                            "plain" -> { state.bold = false; state.italic = false; state.under = false }
                            "uc" -> state.uc = number ?: 1
                            "u" -> if (number != null) { emit((if (number < 0) number + 65536 else number).toChar().toString()); pending = state.uc }
                            "emdash" -> emit("—")
                            "endash" -> emit("–")
                            "bullet" -> emit("•")
                            "lquote" -> emit("‘")
                            "rquote" -> emit("’")
                            "ldblquote" -> emit("“")
                            "rdblquote" -> emit("”")
                            "bin" -> k += maxOf(number ?: 0, 0)
                            in skipped -> state.skip = true
                        }
                        i = k - 1
                    } else {
                        when (next) {
                            '\'' -> {
                                val code = text.substring(minOf(i + 2, text.length), minOf(i + 4, text.length)).toIntOrNull(16)
                                if (pending > 0) pending-- else if (code != null) emit(String(byteArrayOf(code.toByte()), latin))
                                i += 2
                            }
                            '*' -> state.skip = true
                            '~' -> emit("\u00a0")
                            '\\', '{', '}' -> emit(next.toString())
                            '\n', '\r' -> paragraph()
                        }
                        i++
                    }
                }
                else -> if (pending > 0) pending-- else emit(c.toString())
            }
            i++
        }
        close()
        return out.append("</p>").toString() + if (i < text.length) CUT else ""
    }

    // ---------- EPUB ----------

    private fun join(folder: String, target: String): String {
        val parts = ArrayList<String>()
        val clean = runCatching { java.net.URLDecoder.decode(target.substringBefore('#').replace("+", "%2B"), "UTF-8") }.getOrDefault(target)
        for (part in (if (folder.isEmpty()) clean else "$folder/$clean").split('/')) {
            if (part == "..") parts.removeLastOrNull() else if (part.isNotEmpty() && part != ".") parts.add(part)
        }
        return parts.joinToString("/")
    }

    private val kept = setOf("p", "h1", "h2", "h3", "h4", "h5", "h6", "ul", "ol", "li", "table", "tr", "td", "th", "br", "hr", "b", "i", "em", "strong", "u", "sup", "sub", "blockquote", "pre", "code", "figure", "figcaption")

    /** Los capítulos de un libro, seguidos y en su orden. Del original solo quedan las etiquetas de texto. */
    fun epub(file: File): String = opened(file) { zip ->
        var opf = ""
        parse(zip, "META-INF/container.xml", object : Safe() {
            override fun startElement(uri: String?, local: String?, name: String, a: Attributes) {
                if (name.endsWith("rootfile") && opf.isEmpty()) opf = a.getValue("full-path").orEmpty()
            }
        })
        val files = HashMap<String, String>()
        val spine = ArrayList<String>()
        parse(zip, opf, object : Safe() {
            override fun startElement(uri: String?, local: String?, name: String, a: Attributes) {
                if (name.substringAfter(':') == "item") files[a.getValue("id").orEmpty()] = a.getValue("href").orEmpty()
                if (name.substringAfter(':') == "itemref") spine.add(a.getValue("idref").orEmpty())
            }
        })
        if (spine.isEmpty()) throw IOException("No se encuentran los capítulos del libro")
        val folder = opf.substringBeforeLast('/', "")
        val pictures = Pictures(zip)
        val out = StringBuilder()
        for (id in spine) {
            if (out.length > MAX_OUT) { out.append(CUT); break }
            val path = join(folder, files[id] ?: continue)
            val entry = zip.getEntry(path) ?: continue
            if (entry.size > MAX_OUT) { out.append(CUT); break }
            val html = zip.getInputStream(entry).use { it.readBytes() }.toString(Charsets.UTF_8)
            out.append("<section>").append(clean(html) { src -> pictures.data(join(path.substringBeforeLast('/', ""), src)) }).append("</section>")
        }
        out.toString()
    }

    /** Deja solo las etiquetas de texto, sin atributos, y las imágenes que van dentro del libro. */
    fun clean(html: String, picture: (String) -> String?): String {
        val body = html.substringAfter("<body", html).let { if (it.length < html.length) it.substringAfter('>') else it }
            .substringBeforeLast("</body>")
            .replace(Regex("<!--[\\s\\S]*?-->|<(script|style)\\b[\\s\\S]*?</\\1\\s*>", RegexOption.IGNORE_CASE), "")
        val out = StringBuilder()
        var last = 0
        for (m in Regex("<(/?)([A-Za-z][\\w:-]*)((?:\"[^\"]*\"|'[^']*'|[^'\">])*)>").findAll(body)) {
            out.append(body.substring(last, m.range.first).replace("<", "&lt;"))
            last = m.range.last + 1
            val (closing, tag, rest) = m.destructured
            val name = tag.lowercase().substringAfter(':')
            if (name == "img" || name == "image") {
                val src = Regex("(?:src|href)\\s*=\\s*[\"']([^\"']+)[\"']").find(rest)?.groupValues?.get(1)
                src?.let(picture)?.let { out.append("<img src=\"").append(it).append("\">") }
            } else if (name in kept) out.append('<').append(closing).append(name).append('>')
        }
        return out.append(body.substring(last).replace("<", "&lt;")).toString()
    }
}
