package es.doc.docfilesplus

import net.lingala.zip4j.exception.ZipException
import net.lingala.zip4j.io.outputstream.ZipOutputStream
import net.lingala.zip4j.model.ZipParameters
import net.lingala.zip4j.model.enums.AesKeyStrength
import net.lingala.zip4j.model.enums.CompressionMethod
import net.lingala.zip4j.model.enums.EncryptionMethod
import org.apache.commons.compress.PasswordRequiredException
import org.apache.commons.compress.archivers.sevenz.SevenZFile
import org.apache.commons.compress.archivers.sevenz.SevenZMethod
import org.apache.commons.compress.archivers.sevenz.SevenZMethodConfiguration
import org.apache.commons.compress.archivers.sevenz.SevenZOutputFile
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.utils.MultiReadOnlySeekableByteChannel
import org.tukaani.xz.LZMA2Options
import net.lingala.zip4j.model.enums.CompressionLevel
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.channels.Channels
import java.nio.channels.SeekableByteChannel
import java.nio.file.Files
import java.util.zip.GZIPInputStream

class BadPassword : IOException("La contraseña no es correcta")

/** Comprimir y extraer ZIP y 7Z. Los RAR los extrae el motor. */
object Archives {
    enum class Kind(val extension: String) { ZIP("zip"), SEVEN("7z") }

    private val tars = listOf(".tar", ".tar.gz", ".tgz")

    enum class Level(val label: String) { STORE("Sin comprimir"), FAST("Rápido"), NORMAL("Normal"), MAX("Máximo") }

    /** Más no caben en «.001». */
    const val MOST = 999

    fun canExtract(name: String) = Paths.extension(name) in setOf("zip", "7z", "rar") || isTar(name) || volume(name) != null

    /** Una parte de un comprimido dividido. [first] es el archivo por el que se abre y [of] el nombre de la parte número n. */
    class Volume(val first: String, val number: Int, val of: (Int) -> String)

    private val NUMBERED = Regex("(.*\\.(?:7z|zip))\\.(\\d{3,5})", RegexOption.IGNORE_CASE)
    private val PART = Regex("(.*\\.part)(\\d{1,5})(\\.rar)", RegexOption.IGNORE_CASE)
    private val LETTER = Regex("(.*)\\.([rz])(\\d\\d)", RegexOption.IGNORE_CASE)

    /** Por el nombre: «x.7z.002», «x.zip.002», «x.part2.rar», «x.r00» o «x.z01». Los «x.rar» y «x.zip» de un juego no se distinguen de los enteros. */
    fun volume(name: String): Volume? {
        NUMBERED.matchEntire(name)?.let { m ->
            val (base, digits) = m.destructured
            val of = { k: Int -> "$base.${k.toString().padStart(digits.length, '0')}" }
            return Volume(of(1), digits.toInt().takeIf { it > 0 } ?: return null, of)
        }
        PART.matchEntire(name)?.let { m ->
            val (head, digits, tail) = m.destructured
            val of = { k: Int -> head + k.toString().padStart(digits.length, '0') + tail }
            return Volume(of(1), digits.toInt().takeIf { it > 0 } ?: return null, of)
        }
        val m = LETTER.matchEntire(name) ?: return null
        val (base, letter, digits) = m.destructured
        val up = letter[0].isUpperCase()
        // «x.r00» va detrás de «x.rar»; «x.z01» va delante de «x.zip».
        if (letter.equals("r", true)) {
            val main = "$base.${if (up) "RAR" else "rar"}"
            return Volume(main, digits.toInt() + 2) { k -> if (k == 1) main else "$base.$letter${(k - 2).toString().padStart(2, '0')}" }
        }
        val number = digits.toInt().takeIf { it > 0 } ?: return null
        return Volume("$base.${if (up) "ZIP" else "zip"}", number) { k -> "$base.$letter${k.toString().padStart(2, '0')}" }
    }

    /** El nombre por el que se abre el juego de [name]. */
    fun first(name: String) = volume(name)?.first ?: name

    /** Lo que tienen en común las partes de un juego. En «.part1» y «.part10» sin ceros, el primer nombre no basta. */
    private fun set(name: String) = (PART.matchEntire(name)?.let { it.groupValues[1] + "*" + it.groupValues[3] } ?: first(name)).lowercase()

    /**
     * Los archivos de [names] que forman el juego de [name], empezando por el que se abre. Si se sabe que falta
     * alguno, lo dice. Del último no se puede saber por el nombre: eso lo nota quien lo lee.
     */
    fun family(name: String, names: Collection<String>): List<String> {
        val first = first(name)
        val there = names.associateBy { it.lowercase() }
        val parts = names.filter { set(it) == set(name) }.mapNotNull { n -> volume(n)?.let { n to it } }.sortedBy { it.second.number }
        val start = there[first.lowercase()]
            ?: parts.firstOrNull { PART.matches(it.first) && it.second.number == 1 }?.first
            ?: throw IOException("Falta el volumen «$first»")
        val top = parts.lastOrNull()?.second ?: return listOf(start)
        // En los «.r00», el «.rar» es la primera parte y no está entre las demás.
        val numbers = parts.map { it.second.number }.toMutableSet()
        if (LETTER.matchEntire(parts.last().first)?.groupValues?.get(2).equals("r", true)) numbers += 1
        for (k in 1..top.number) if (k !in numbers) throw IOException("Falta el volumen «${top.of(k)}»")
        return (listOf(start) + parts.map { it.first }).distinct()
    }

    /** Los comprimidos de [items], o nada si hay algo que no lo es. De un juego de volúmenes, uno solo. */
    fun toExtract(items: List<RemoteItem>): List<RemoteItem> {
        if (items.any { it.isDir || !canExtract(it.name) }) return emptyList()
        return items.groupBy { Paths.parent(it.path) to set(it.name) }.values.map { group ->
            group.minByOrNull { volume(it.name)?.number ?: if (it.name.equals(first(it.name), true)) 0 else 1 }!!
        }
    }

    fun isTar(name: String) = tars.any { name.length > it.length && name.endsWith(it, true) }

    /** El nombre sin lo que dice que es un comprimido: «copia.tar.gz» se queda en «copia». */
    fun baseName(name: String): String {
        var base = first(name)
        if (NUMBERED.matches(base)) base = base.substringBeforeLast('.')
        base = tars.filter { base.length > it.length && base.endsWith(it, true) }.maxByOrNull { it.length }?.let { base.dropLast(it.length) } ?: base.substringBeforeLast('.')
        return PART_END.replace(base, "")
    }

    private val PART_END = Regex("(?<=.)\\.part\\d+$", RegexOption.IGNORE_CASE)

    /** Un nombre que otra app no pueda usar para salirse de su carpeta, con la terminación de su tipo si no la trae. */
    fun nameFor(said: String, type: String?): String {
        val name = said.substringAfterLast('/').replace(Regex("[\\\\:*?\"<>|\\p{Cntrl}]"), "_").trim().trimStart('.').takeLast(150).ifEmpty { "archivo" }
        if (canExtract(name)) return name
        val ending = when (type?.lowercase()?.substringBefore(';')) {
            "application/zip", "application/x-zip", "application/x-zip-compressed" -> "zip"
            "application/x-7z-compressed" -> "7z"
            "application/vnd.rar", "application/rar", "application/x-rar", "application/x-rar-compressed" -> "rar"
            "application/x-tar", "application/x-gtar" -> "tar"
            "application/x-compressed-tar", "application/x-gtar-compressed" -> "tar.gz"
            else -> return name
        }
        return "$name.$ending"
    }

    class Entry(val name: String, val isDir: Boolean, val size: Long, val modified: Long)

    fun isRar(file: File) = Paths.extension(file.name) == "rar"
    fun is7z(file: File) = !isRar(file) && !isTar(file.name) && (Paths.extension(file.name) == "7z" || startsAs7z(file))

    /** Abre un 7Z, entero o dividido en «.001», «.002»… */
    private fun openSeven(archive: File, password: String?): SevenZFile {
        val builder = SevenZFile.builder().setMaxMemoryLimitKb(192 * 1024)
        val volume = volume(archive.name)
        if (volume == null) {
            builder.setFile(archive)
        } else {
            val parts = generateSequence(1) { it + 1 }.map { File(archive.parentFile, volume.of(it)) }.takeWhile { it.isFile }.toList()
            builder.setSeekableByteChannel(MultiReadOnlySeekableByteChannel.forFiles(*parts.toTypedArray()))
        }
        if (password != null) builder.setPassword(password)
        return builder.get()
    }

    /** Lo que hay en un ZIP o un 7Z, sin extraerlo. Lanza [BadPassword] si falta la contraseña o es otra. */
    fun list(archive: File, password: String?, watch: Watch = Watch()): List<Entry> {
        if (isTar(archive.name)) {
            val found = ArrayList<Entry>()
            tar(archive) { _, entry ->
                watch.check()
                found += Entry(entry.name, entry.isDirectory, entry.size, entry.lastModifiedTime?.toMillis() ?: 0)
            }
            return found
        }
        if (is7z(archive)) return try {
            openSeven(archive, password).use { seven ->
                val entries = seven.entries.filter { !it.isAntiItem && !it.name.isNullOrEmpty() }
                // Leer un poco del primero es la forma de saber si la contraseña vale.
                generateSequence { seven.nextEntry }.firstOrNull { !it.isDirectory && it.hasStream() }?.let { seven.read(ByteArray(16)) }
                entries.map { Entry(it.name, it.isDirectory, it.size, if (it.hasLastModifiedDate) it.lastModifiedTime.toMillis() else 0) }
            }
        } catch (e: PasswordRequiredException) {
            throw BadPassword()
        } catch (e: Exception) {
            if (password != null) throw BadPassword()
            throw damaged(archive, e)
        }
        return open(archive, password) { zip ->
            val headers = zip.fileHeaders
            headers.firstOrNull { it.isEncrypted && !it.isDirectory }?.let { locked ->
                if (password == null) throw BadPassword()
                zip.getInputStream(locked).use { it.read() }
            }
            headers.filter { !isLink(it.externalFileAttributes) }.map { Entry(it.fileName, it.isDirectory, it.uncompressedSize, it.lastModifiedTimeEpoch) }
        }
    }

    private fun damaged(archive: File, cause: Exception) =
        IOException("El archivo está dañado o no se admite" + if (volume(archive.name) != null) ", o le falta alguna parte" else "", cause)

    private fun gzipped(file: File) = file.inputStream().use { it.read() == 0x1F && it.read() == 0x8B }

    /** Recorre un TAR, comprimido o no. Los enlaces se saltan: podrían llevar fuera de la carpeta. */
    private fun tar(archive: File, block: (InputStream, TarArchiveEntry) -> Unit) {
        try {
            archive.inputStream().buffered(256 * 1024).use { raw ->
                val packed = gzipped(archive)
                // Va en bloques de 512: si no cuadra, se cortó al descargarlo o copiarlo.
                if (!packed && archive.length() % 512 != 0L) throw IOException("El archivo está incompleto")
                val plain = if (packed) GZIPInputStream(raw, 64 * 1024) else raw
                TarArchiveInputStream(plain, "UTF-8").use { tar ->
                    var any = false
                    while (true) {
                        val entry = tar.nextEntry ?: break
                        any = true
                        if (entry.isDirectory || entry.isFile && !entry.isLink && !entry.isSymbolicLink) block(tar, entry)
                    }
                    if (!any) throw IOException("El archivo está vacío o dañado")
                }
            }
        } catch (e: java.io.EOFException) {
            throw IOException("El archivo está incompleto", e)
        } catch (e: java.util.zip.ZipException) {
            throw IOException("El archivo está dañado o no se admite", e)
        } catch (e: IllegalArgumentException) {
            throw IOException("El archivo está dañado o no se admite", e)
        }
    }

    private fun untar(archive: File, into: File, watch: Watch) = tar(archive) { input, entry ->
        watch.check()
        // «./» es la propia carpeta.
        if (entry.name.trim('/', '.').isEmpty() && entry.isDirectory) return@tar
        val target = inside(into, entry.name)
        if (entry.isDirectory) {
            target.mkdirs()
        } else {
            // En un TAR puede venir dos veces el mismo archivo: vale la última.
            if (target.isFile) target.delete()
            write(input, target, watch)
            if (target.length() != entry.size) throw IOException("«${entry.name}» no ha salido entero")
            entry.lastModifiedTime?.let { target.setLastModified(it.toMillis()) }
        }
    }

    /** Lo que ocupa un TAR sin comprimir. El gzip lo apunta al final, salvo si pasa de 4 GB. */
    private fun tarSize(archive: File): Long {
        if (!gzipped(archive)) return archive.length()
        val size = java.io.RandomAccessFile(archive, "r").use {
            it.seek(it.length() - 4)
            Integer.reverseBytes(it.readInt()).toLong() and 0xFFFFFFFFL
        }
        return if (size > archive.length()) size else 0
    }

    /** Saca de un ZIP solo un archivo. */
    fun extractOne(archive: File, name: String, target: File, password: String?, watch: Watch) = open(archive, password) { zip ->
        val header = zip.getFileHeader(name) ?: throw IOException("«$name» no está en el comprimido")
        if (header.isEncrypted && password == null) throw BadPassword()
        zip.getInputStream(header).use { write(it, target, watch) }
        if (target.length() != header.uncompressedSize) throw IOException("«$name» no ha salido entero")
    }

    private fun <T> open(archive: File, password: String?, block: (net.lingala.zip4j.ZipFile) -> T): T =
        (if (password == null) net.lingala.zip4j.ZipFile(archive) else net.lingala.zip4j.ZipFile(archive, password.toCharArray())).use {
            try {
                block(it)
            } catch (e: ZipException) {
                if (e.type == ZipException.Type.WRONG_PASSWORD) throw BadPassword()
                throw IOException("El archivo está dañado o no se admite", e)
            }
        }

    /**
     * Crea [target], que no debe existir. Con [volume], en partes de ese tamaño: «x.zip.001», «x.zip.002»…; si
     * cabe en una sola, queda como [target]. Devuelve lo que ha creado. Si falla, no deja nada.
     */
    fun create(kind: Kind, sources: List<File>, target: File, password: String?, watch: Watch, level: Level = Level.NORMAL, volume: Long = 0): List<File> {
        val files = sources.flatMap { source ->
            val base = source.parentFile!!
            source.walkTopDown()
                .onEnter { !Files.isSymbolicLink(it.toPath()) }
                .onFail { file, _ -> throw IOException("Android no deja leer «${file.name}»") }
                .filter { !Files.isSymbolicLink(it.toPath()) }
                .map { it to it.relativeTo(base).invariantSeparatorsPath }.toList()
        }
        val out = Split(target, volume)
        var complete = false
        try {
            out.use { if (kind == Kind.ZIP) zip(files, it, password, watch, level) else seven(files, it, password, watch, level) }
            complete = true
        } finally {
            if (!complete) out.made.forEach { it.delete() }
        }
        val only = out.made.singleOrNull()
        if (only == null || only == target) return out.made
        if (!only.renameTo(target)) {
            only.delete()
            throw IOException("No se ha podido crear «${target.name}»")
        }
        return listOf(target)
    }

    /** La salida, entera o partida. Se puede volver atrás: el 7Z escribe al final lo que va al principio. */
    private class Split(private val target: File, private val size: Long) : SeekableByteChannel {
        val made = ArrayList<File>()
        private var open: RandomAccessFile? = null
        private var at = -1
        private var position = 0L
        private var length = 0L
        private var closed = false

        private fun part(n: Int): RandomAccessFile {
            if (n == at) return open!!
            open?.close()
            while (made.size <= n) {
                if (made.size >= MOST) throw IOException("Salen más de $MOST volúmenes: elige un tamaño mayor")
                val file = if (size > 0) File(target.parentFile, "${target.name}.${(made.size + 1).toString().padStart(3, '0')}") else target
                if (!file.createNewFile()) throw IOException("Ya existe «${file.name}»")
                made += file
            }
            at = n
            return RandomAccessFile(made[n], "rw").also { open = it }
        }

        override fun write(src: ByteBuffer): Int {
            val total = src.remaining()
            while (src.hasRemaining()) {
                val n = if (size > 0) (position / size).toInt() else 0
                val inside = if (size > 0) position % size else position
                val room = if (size > 0) minOf(src.remaining().toLong(), size - inside).toInt() else src.remaining()
                val file = part(n)
                file.seek(inside)
                val piece = src.duplicate().apply { limit(position() + room) }
                while (piece.hasRemaining()) file.channel.write(piece)
                src.position(src.position() + room)
                position += room
                length = maxOf(length, position)
            }
            return total
        }

        override fun read(dst: ByteBuffer) = throw UnsupportedOperationException()
        override fun truncate(size: Long) = throw UnsupportedOperationException()
        override fun position() = position
        override fun position(newPosition: Long) = apply { position = newPosition }
        override fun size() = length
        override fun isOpen() = !closed
        override fun close() {
            open?.close()
            open = null
            at = -1
            closed = true
        }
    }

    private fun zip(files: List<Pair<File, String>>, target: Split, password: String?, watch: Watch, level: Level) {
        val file = Channels.newOutputStream(target).buffered(256 * 1024)
        val out = if (password == null) ZipOutputStream(file) else ZipOutputStream(file, password.toCharArray())
        out.use {
            for ((source, name) in files) {
                watch.check()
                val p = ZipParameters().apply {
                    fileNameInZip = if (source.isDirectory) "$name/" else name
                    lastModifiedFileTime = source.lastModified()
                    if (source.isDirectory || level == Level.STORE) {
                        compressionMethod = CompressionMethod.STORE
                        // Sin comprimir, el ZIP pide saber el tamaño de antemano.
                        entrySize = if (source.isDirectory) 0 else source.length()
                    }
                    compressionLevel = when (level) {
                        Level.FAST -> CompressionLevel.FASTEST
                        Level.MAX -> CompressionLevel.MAXIMUM
                        else -> CompressionLevel.NORMAL
                    }
                    if (!source.isDirectory && password != null) {
                        isEncryptFiles = true
                        encryptionMethod = EncryptionMethod.AES
                        aesKeyStrength = AesKeyStrength.KEY_STRENGTH_256
                    }
                }
                it.putNextEntry(p)
                if (!source.isDirectory) source.inputStream().use { input -> pump(input, watch) { b, n -> it.write(b, 0, n) } }
                it.closeEntry()
            }
        }
    }

    private fun seven(files: List<Pair<File, String>>, target: Split, password: String?, watch: Watch, level: Level) {
        val out = if (password == null) SevenZOutputFile(target) else SevenZOutputFile(target, password.toCharArray())
        out.use {
            // El máximo se queda en 6: más pide más memoria de la que da un móvil.
            val method = when (level) {
                Level.STORE -> SevenZMethodConfiguration(SevenZMethod.COPY)
                Level.FAST -> SevenZMethodConfiguration(SevenZMethod.LZMA2, LZMA2Options(1))
                Level.NORMAL -> SevenZMethodConfiguration(SevenZMethod.LZMA2, LZMA2Options(4))
                Level.MAX -> SevenZMethodConfiguration(SevenZMethod.LZMA2, LZMA2Options(6))
            }
            it.setContentMethods(listOf(method))
            for ((source, name) in files) {
                watch.check()
                it.putArchiveEntry(it.createArchiveEntry(source, name))
                if (!source.isDirectory) source.inputStream().use { input -> pump(input, watch) { b, n -> it.write(b, 0, n) } }
                it.closeArchiveEntry()
            }
        }
    }

    /** Lee enteros todos los archivos de un ZIP o un 7Z sin escribir nada: falla si alguno no sale bien. [first] es el archivo que se abre. */
    fun test(first: File, password: String?, watch: Watch) {
        val buffer = ByteArray(128 * 1024)
        fun drain(name: String, size: Long, read: (ByteArray) -> Int) {
            var got = 0L
            while (true) {
                val n = read(buffer)
                if (n < 0) break
                got += n
                watch.step(n.toLong())
            }
            if (got != size) throw IOException("«$name» no saldría entero")
        }
        try {
            if (is7z(first)) {
                openSeven(first, password).use { seven ->
                    while (true) {
                        watch.check()
                        val entry = seven.nextEntry ?: break
                        if (!entry.isDirectory) drain(entry.name, entry.size) { if (entry.hasStream()) seven.read(it) else -1 }
                    }
                }
            } else {
                open(first, password) { zip ->
                    for (header in zip.fileHeaders) {
                        watch.check()
                        if (!header.isDirectory) zip.getInputStream(header).use { input -> drain(header.fileName, header.uncompressedSize, input::read) }
                    }
                }
            }
        } catch (e: Cancelled) {
            throw e
        } catch (e: Exception) {
            throw IOException("La comprobación ha fallado: ${e.message}", e)
        }
    }

    /** Extrae en [into], que debe estar vacía. Lanza [BadPassword] si falta la contraseña o es otra. */
    fun extract(archive: File, into: File, password: String?, watch: Watch) {
        into.mkdirs()
        if (isTar(archive.name)) untar(archive, into, watch)
        else if (is7z(archive)) unseven(archive, into, password, watch)
        else unzip(archive, into, password, watch)
    }

    /** Lo que ocupará al extraerlo, o 0 si no se sabe. Solo sirve para el porcentaje. */
    fun size(archive: File, password: String?): Long = runCatching {
        if (isTar(archive.name)) tarSize(archive)
        else if (is7z(archive)) {
            openSeven(archive, password).use { seven -> seven.entries.sumOf { it.size } }
        } else {
            net.lingala.zip4j.ZipFile(archive).use { zip -> zip.fileHeaders.sumOf { it.uncompressedSize } }
        }
    }.getOrDefault(0)

    private fun startsAs7z(file: File) = file.inputStream().use { it.read() == '7'.code && it.read() == 'z'.code }

    private fun unzip(archive: File, into: File, password: String?, watch: Watch) {
        val zip = if (password == null) net.lingala.zip4j.ZipFile(archive) else net.lingala.zip4j.ZipFile(archive, password.toCharArray())
        zip.use {
            try {
                for (header in it.fileHeaders) {
                    watch.check()
                    val target = inside(into, header.fileName)
                    if (header.isDirectory) {
                        target.mkdirs()
                        continue
                    }
                    if (header.isEncrypted && password == null) throw BadPassword()
                    // Un enlace podría llevar fuera de la carpeta: no se crea.
                    if (isLink(header.externalFileAttributes)) continue
                    it.getInputStream(header).use { input -> write(input, target, watch) }
                    target.setLastModified(header.lastModifiedTimeEpoch)
                }
            } catch (e: ZipException) {
                if (e.type == ZipException.Type.WRONG_PASSWORD) throw BadPassword()
                throw IOException("El archivo está dañado o no se admite", e)
            }
        }
    }

    private fun isLink(attributes: ByteArray?) =
        attributes != null && attributes.size == 4 && (attributes[3].toInt() and 0xF0) == 0xA0

    private fun unseven(archive: File, into: File, password: String?, watch: Watch) {
        try {
            openSeven(archive, password).use { seven ->
                while (true) {
                    watch.check()
                    val entry = seven.nextEntry ?: break
                    val target = inside(into, entry.name ?: continue)
                    if (entry.isDirectory) {
                        target.mkdirs()
                        continue
                    }
                    if (entry.isAntiItem || entry.hasWindowsAttributes && isUnixLink(entry.windowsAttributes)) continue
                    write(object : InputStream() {
                        override fun read() = seven.read()
                        override fun read(b: ByteArray, off: Int, len: Int) = seven.read(b, off, len)
                    }, target, watch)
                    if (entry.hasLastModifiedDate) target.setLastModified(entry.lastModifiedTime.toMillis())
                }
            }
        } catch (e: PasswordRequiredException) {
            throw BadPassword()
        } catch (e: Cancelled) {
            throw e
        } catch (e: Exception) {
            if (password != null) throw BadPassword()
            if (e is SpaceException) throw e
            throw damaged(archive, e)
        }
    }

    private fun isUnixLink(attributes: Int) = attributes and 0x8000 != 0 && attributes ushr 28 == 0xA

    class SpaceException : IOException("No queda espacio en el dispositivo")

    private fun write(input: InputStream, target: File, watch: Watch) {
        target.parentFile?.mkdirs()
        if (target.exists()) throw IOException("El archivo contiene dos veces «${target.name}»")
        var next = 0L
        FileOutputStream(target).use { out ->
            pump(input, watch) { b, n ->
                // Un archivo pequeño puede ocupar muchísimo al extraerlo: se deja siempre un margen libre.
                next -= n
                if (next < 0) {
                    if (target.usableSpace < MARGIN) throw SpaceException()
                    next = CHECK_EVERY
                }
                out.write(b, 0, n)
            }
        }
    }

    private fun pump(input: InputStream, watch: Watch, out: (ByteArray, Int) -> Unit) {
        val buffer = ByteArray(128 * 1024)
        while (true) {
            val read = input.read(buffer)
            if (read < 0) return
            watch.step(read.toLong())
            out(buffer, read)
        }
    }

    /** Sitio de un elemento dentro de [into]. Nunca fuera de ella. */
    fun inside(into: File, name: String) = File(into, safeName(name))

    fun safeName(name: String): String {
        val parts = name.replace('\\', '/').split('/').filter { it.isNotEmpty() && it != "." }
        if (parts.isEmpty() || name.startsWith("/") || parts.any { it == ".." }) {
            throw IOException("El archivo contiene un nombre peligroso: $name")
        }
        return parts.joinToString("/") { part -> part.map { if (it in ":*?\"<>|" || it < ' ') '_' else it }.joinToString("") }
    }

    private const val MARGIN = 100_000_000L
    private const val CHECK_EVERY = 16_000_000L
}
