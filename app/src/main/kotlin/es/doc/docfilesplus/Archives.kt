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
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import org.apache.commons.compress.compressors.xz.XZCompressorInputStream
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
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.zip.CRC32
import java.util.zip.GZIPOutputStream
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import java.util.zip.GZIPInputStream

class BadPassword : IOException("La contraseña no es correcta")

/** Comprimir y extraer ZIP, 7Z y TAR. Los RAR los extrae el motor. */
object Archives {
    enum class Kind(val label: String, val extension: String) {
        ZIP("ZIP", "zip"), SEVEN("7Z", "7z"), TARGZ("TAR.GZ", "tar.gz");

        /** Sin comprimir, un TAR.GZ es un TAR a secas. */
        fun extensionFor(level: Level) = if (this == TARGZ && level == Level.STORE) "tar" else extension
    }

    private val tars = listOf(".tar", ".tar.gz", ".tgz", ".tar.bz2", ".tbz2", ".tbz", ".tar.xz", ".txz", ".tar.zst", ".tzst")

    /** El Zstandard lo descomprime el motor: aquí se le pide. */
    var unzstd: (from: File, to: File, watch: Watch) -> Unit = { _, _, _ -> throw IOException("No se puede descomprimir ZST") }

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
            "application/x-bzip-compressed-tar", "application/x-bzip2-compressed-tar" -> "tar.bz2"
            "application/x-xz-compressed-tar" -> "tar.xz"
            "application/x-zstd-compressed-tar" -> "tar.zst"
            else -> return name
        }
        return "$name.$ending"
    }

    /** [left]: por qué no se puede sacar, o nada si se puede. */
    class Entry(val name: String, val isDir: Boolean, val size: Long, val modified: Long, val left: String? = null)

    const val LINK = "es un enlace"
    const val BAD_NAME = "su ruta no es segura"
    const val TWICE = "está repetido"
    const val SPECIAL = "no es un archivo normal"

    /**
     * Decide qué sale de un comprimido y apunta lo que se queda fuera. Android no distingue mayúsculas: dos nombres
     * que solo cambian en eso están repetidos. En un TAR ampliado, del mismo archivo vale el último.
     */
    class Sieve(private val last: Boolean = false) {
        val left = ArrayList<String>()
        private val seen = HashMap<String, String>()

        fun drop(name: String, why: String) {
            left += "${name.ifEmpty { "sin nombre" }}: $why"
        }

        /** La ruta con la que sale, o null si se queda fuera. */
        fun path(name: String, isDir: Boolean, why: String? = null): String? {
            if (why != null) return null.also { drop(name, why) }
            val path = runCatching { safeName(name) }.getOrElse { return null.also { drop(name, BAD_NAME) } }
            if (isDir) return path
            val before = seen.putIfAbsent(path.lowercase(), path) ?: return path
            if (last && before == path) return path
            drop(name, TWICE)
            return null
        }
    }

    /** Lo que se quedaría fuera al extraer. */
    fun leftOf(entries: List<Entry>, name: String): List<String> =
        Sieve(isTar(name)).also { sieve -> entries.forEach { sieve.path(it.name, it.isDir, it.left) } }.left

    /** Lo que se ha quedado fuera, para decirlo. */
    fun tellLeft(name: String, left: List<String>) = "«$name»: " + (if (left.size == 1) "un elemento se ha quedado fuera" else "${left.size} elementos se han quedado fuera") +
        "\n" + left.take(8).joinToString("\n") + if (left.size > 8) "\ny ${left.size - 8} más" else ""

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
            tar(archive, watch) { _, entry ->
                watch.check()
                if (isSelf(entry)) return@tar
                // Un enlace duro es otro nombre de un archivo que ya ha salido.
                val twin = if (entry.isLink) found.lastOrNull { it.name == entry.linkName && it.left == null } else null
                val why = if (twin != null) null else why(entry)
                found += Entry(entry.name, entry.isDirectory, twin?.size ?: entry.size, entry.lastModifiedTime?.toMillis() ?: 0, why)
            }
            return found
        }
        if (is7z(archive)) return try {
            openSeven(archive, password).use { seven ->
                val entries = seven.entries.filter { !it.isAntiItem && !it.name.isNullOrEmpty() }
                // Leer un poco del primero es la forma de saber si la contraseña vale.
                generateSequence { seven.nextEntry }.firstOrNull { !it.isDirectory && it.hasStream() }?.let { seven.read(ByteArray(16)) }
                entries.map { Entry(it.name, it.isDirectory, it.size, if (it.hasLastModifiedDate) it.lastModifiedTime.toMillis() else 0, if (isLink(it)) LINK else null) }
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
            headers.map { Entry(it.fileName, it.isDirectory, it.uncompressedSize, it.lastModifiedTimeEpoch, if (isLink(it.externalFileAttributes)) LINK else null) }
        }
    }

    private fun damaged(archive: File, cause: Exception) =
        IOException("El archivo está dañado o no se admite" + if (volume(archive.name) != null) ", o le falta alguna parte" else "", cause)

    private enum class Packing { NONE, GZIP, BZIP2, XZ, ZSTD }

    /** Con qué está comprimido un TAR, por lo que trae y no por su nombre. */
    private fun packing(file: File): Packing {
        val head = ByteArray(6)
        val n = file.inputStream().use { it.read(head) }
        fun starts(vararg bytes: Int) = n >= bytes.size && bytes.indices.all { head[it] == bytes[it].toByte() }
        return when {
            starts(0x1F, 0x8B) -> Packing.GZIP
            starts(0x42, 0x5A, 0x68) -> Packing.BZIP2
            starts(0xFD, 0x37, 0x7A, 0x58, 0x5A, 0x00) -> Packing.XZ
            starts(0x28, 0xB5, 0x2F, 0xFD) -> Packing.ZSTD
            else -> Packing.NONE
        }
    }

    /** «./» es la propia carpeta. */
    private fun isSelf(entry: TarArchiveEntry) = entry.isDirectory && entry.name.trim('/', '.').isEmpty()

    /** Los enlaces no se crean: podrían llevar fuera de la carpeta. */
    private fun why(entry: TarArchiveEntry) = when {
        entry.isLink || entry.isSymbolicLink -> LINK
        entry.isBlockDevice || entry.isCharacterDevice || entry.isFIFO -> SPECIAL
        else -> null
    }

    /** Recorre un TAR, comprimido o no. */
    private fun tar(archive: File, watch: Watch = Watch(), block: (InputStream, TarArchiveEntry) -> Unit) {
        var temp: File? = null
        try {
            val packed = packing(archive)
            val source = if (packed != Packing.ZSTD) archive else {
                // Se descomprime entero aparte y se borra al acabar.
                val made = File.createTempFile("docfiles-zst", ".tar").also { temp = it }
                made.delete()
                unzstd(archive, made, watch)
                made
            }
            // Va en bloques de 512: si no cuadra, se cortó al descargarlo o copiarlo.
            if (packed == Packing.NONE && source.length() % 512 != 0L) throw IOException("El archivo está incompleto")
            source.inputStream().buffered(256 * 1024).use { raw ->
                val plain = when (packed) {
                    Packing.GZIP -> GZIPInputStream(raw, 64 * 1024)
                    Packing.BZIP2 -> BZip2CompressorInputStream(raw, true)
                    Packing.XZ -> XZCompressorInputStream(raw, true, 192 * 1024)
                    Packing.NONE, Packing.ZSTD -> raw
                }
                TarArchiveInputStream(plain, "UTF-8").use { tar ->
                    var any = false
                    while (true) {
                        val entry = tar.nextEntry ?: break
                        any = true
                        block(tar, entry)
                    }
                    if (!any) throw IOException("El archivo está vacío o dañado")
                    // La suma de comprobación va al final: hay que llegar.
                    val rest = ByteArray(8192)
                    while (plain.read(rest) >= 0) watch.check()
                }
            }
        } catch (e: java.io.EOFException) {
            throw IOException("El archivo está incompleto", e)
        } catch (e: java.util.zip.ZipException) {
            throw IOException("El archivo está dañado o no se admite", e)
        } catch (e: IllegalArgumentException) {
            throw IOException("El archivo está dañado o no se admite", e)
        } finally {
            temp?.delete()
        }
    }

    private fun untar(archive: File, into: File, watch: Watch): List<String> {
        val sieve = Sieve(last = true)
        val out = HashMap<String, File>()
        tar(archive, watch) { input, entry ->
            watch.check()
            if (isSelf(entry)) return@tar
            val twin = if (entry.isLink) out[entry.linkName]?.takeIf { it.isFile } else null
            val target = File(into, sieve.path(entry.name, entry.isDirectory, if (twin != null) null else why(entry)) ?: return@tar)
            if (entry.isDirectory) {
                target.mkdirs()
                return@tar
            }
            if (twin == target) return@tar
            // En un TAR puede venir dos veces el mismo archivo: vale la última.
            if (target.isFile) target.delete()
            if (twin != null) twin.inputStream().use { write(it, target, watch) } else write(input, target, watch)
            if (target.length() != (twin?.length() ?: entry.size)) throw IOException("«${entry.name}» no ha salido entero")
            entry.lastModifiedTime?.let { target.setLastModified(it.toMillis()) }
            out[entry.name] = target
        }
        return sieve.left
    }

    /** Lo que ocupa un TAR sin comprimir. El gzip lo apunta al final, salvo si pasa de 4 GB. */
    private fun tarSize(archive: File): Long {
        when (packing(archive)) {
            Packing.NONE -> return archive.length()
            Packing.GZIP -> {}
            else -> return 0
        }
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
        // El TAR.GZ no admite contraseña ni partes.
        require(kind != Kind.TARGZ || password == null)
        val out = Split(target, if (kind == Kind.TARGZ) 0 else volume)
        var complete = false
        try {
            out.use {
                when (kind) {
                    Kind.ZIP -> zip(files, it, password, watch, level)
                    Kind.SEVEN -> seven(files, it, password, watch, level)
                    Kind.TARGZ -> targz(files, it, watch, level)
                }
            }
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

        override fun read(dst: ByteBuffer): Int {
            if (position >= length) return -1
            val start = position
            while (dst.hasRemaining() && position < length) {
                val n = if (size > 0) (position / size).toInt() else 0
                val inside = if (size > 0) position % size else position
                val left = if (size > 0) minOf(length - position, size - inside) else length - position
                val piece = dst.duplicate().apply { limit(position() + minOf(dst.remaining().toLong(), left).toInt()) }
                val file = part(n)
                val read = file.channel.read(piece, inside)
                if (read <= 0) break
                dst.position(dst.position() + read)
                position += read
            }
            return (position - start).toInt()
        }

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
            if (password != null) {
                it.finish()
                hideNames(target, password)
            }
        }
    }

    /**
     * Cifra la lista de nombres de un 7Z recién hecho, como hace 7-Zip: la biblioteca solo cifra el contenido.
     * La cabecera va al final; se cambia por ella cifrada y detrás se apunta cómo abrirla.
     */
    private fun hideNames(out: SeekableByteChannel, password: String) {
        fun at(position: Long, length: Int): ByteBuffer {
            val buffer = ByteBuffer.allocate(length).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            out.position(position)
            while (buffer.hasRemaining()) if (out.read(buffer) < 0) throw IOException("No se han podido ocultar los nombres")
            buffer.flip()
            return buffer
        }
        fun put(position: Long, bytes: ByteArray) {
            out.position(position)
            val buffer = ByteBuffer.wrap(bytes)
            while (buffer.hasRemaining()) out.write(buffer)
        }
        val start = at(12, 20)
        val offset = start.long
        val size = start.long.toInt()
        val header = ByteArray(size).also { at(32 + offset, size).get(it) }
        if (header.isEmpty() || header[0] != 1.toByte()) throw IOException("No se han podido ocultar los nombres")

        // La clave de 7-Zip: la contraseña y un contador, medio millón de veces.
        val cycles = 19
        val secret = password.toByteArray(Charsets.UTF_16LE)
        val digest = MessageDigest.getInstance("SHA-256")
        val counter = ByteArray(8)
        for (round in 0 until (1 shl cycles)) {
            digest.update(secret)
            digest.update(counter)
            var i = 0
            while (++counter[i] == 0.toByte()) i++
        }
        val iv = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val cipher = Cipher.getInstance("AES/CBC/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(digest.digest(), "AES"), IvParameterSpec(iv))
        val hidden = cipher.doFinal(header.copyOf((size + 15) / 16 * 16))

        val next = java.io.ByteArrayOutputStream()
        fun byte(vararg values: Int) = values.forEach(next::write)
        fun number(value: Long) {
            var first = 0
            var mask = 0x80
            var extra = 0
            while (extra < 8) {
                if (value < 1L shl (7 * (extra + 1))) {
                    first = first or (value ushr (8 * extra)).toInt()
                    break
                }
                first = first or mask
                mask = mask ushr 1
                extra++
            }
            byte(first)
            for (i in 0 until extra) byte((value ushr (8 * i)).toInt() and 0xFF)
        }
        // Cabecera empaquetada: dónde está, con qué se ha cifrado y cuánto y qué suma tiene sin cifrar.
        byte(0x17, 0x06)
        number(offset)
        number(1)
        byte(0x09)
        number(hidden.size.toLong())
        byte(0x00, 0x07, 0x0B, 0x01, 0x00, 0x01, 0x24, 0x06, 0xF1, 0x07, 0x01, 18, cycles or 0x40, 0x0F)
        next.write(iv)
        byte(0x0C)
        number(size.toLong())
        byte(0x0A, 0x01)
        val sum = CRC32().apply { update(header) }.value
        for (i in 0 until 4) byte((sum ushr (8 * i)).toInt() and 0xFF)
        byte(0x00, 0x00)
        val encoded = next.toByteArray()

        put(32 + offset, hidden)
        put(32 + offset + hidden.size, encoded)
        val fixed = ByteBuffer.allocate(20).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        fixed.putLong(offset + hidden.size).putLong(encoded.size.toLong()).putInt(CRC32().apply { update(encoded) }.value.toInt())
        val check = CRC32().apply { update(fixed.array()) }.value.toInt()
        put(8, ByteBuffer.allocate(24).order(java.nio.ByteOrder.LITTLE_ENDIAN).putInt(check).put(fixed.array()).array())
    }

    private fun targz(files: List<Pair<File, String>>, target: Split, watch: Watch, level: Level) {
        val file = Channels.newOutputStream(target).buffered(256 * 1024)
        val out = if (level == Level.STORE) file else object : GZIPOutputStream(file, 64 * 1024) {
            init {
                def.setLevel(if (level == Level.FAST) 1 else if (level == Level.MAX) 9 else 6)
            }
        }
        TarArchiveOutputStream(out, "UTF-8").use { tar ->
            tar.setLongFileMode(TarArchiveOutputStream.LONGFILE_POSIX)
            tar.setBigNumberMode(TarArchiveOutputStream.BIGNUMBER_POSIX)
            for ((source, name) in files) {
                watch.check()
                val entry = TarArchiveEntry(if (source.isDirectory) "$name/" else name)
                entry.setModTime(source.lastModified())
                if (!source.isDirectory) entry.size = source.length()
                tar.putArchiveEntry(entry)
                if (!source.isDirectory) source.inputStream().use { input -> pump(input, watch) { b, n -> tar.write(b, 0, n) } }
                tar.closeArchiveEntry()
            }
        }
    }

    /** Lee enteros todos los archivos de un ZIP, un 7Z o un TAR sin escribir nada: falla si alguno no sale bien. [first] es el archivo que se abre. */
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
            if (isTar(first.name)) {
                tar(first, watch) { input, entry -> if (!entry.isDirectory) drain(entry.name, entry.size, input::read) }
            } else if (is7z(first)) {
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
                        if (header.isEncrypted && password == null) throw BadPassword()
                        if (!header.isDirectory) zip.getInputStream(header).use { input -> drain(header.fileName, header.uncompressedSize, input::read) }
                    }
                }
            }
        } catch (e: Cancelled) {
            throw e
        } catch (e: BadPassword) {
            throw e
        } catch (e: PasswordRequiredException) {
            throw BadPassword()
        } catch (e: Exception) {
            // Con los nombres cifrados, otra contraseña se nota como un archivo que no se entiende.
            if (password != null && is7z(first)) throw BadPassword()
            throw IOException("La comprobación ha fallado: ${e.message}", e)
        }
    }

    /** Extrae en [into], que debe estar vacía. Lanza [BadPassword] si falta la contraseña o es otra. */
    fun extract(archive: File, into: File, password: String?, watch: Watch): List<String> {
        into.mkdirs()
        return if (isTar(archive.name)) untar(archive, into, watch)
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

    private fun unzip(archive: File, into: File, password: String?, watch: Watch): List<String> {
        val sieve = Sieve()
        val zip = if (password == null) net.lingala.zip4j.ZipFile(archive) else net.lingala.zip4j.ZipFile(archive, password.toCharArray())
        zip.use {
            try {
                for (header in it.fileHeaders) {
                    watch.check()
                    if (header.isEncrypted && !header.isDirectory && password == null) throw BadPassword()
                    // Un enlace podría llevar fuera de la carpeta: no se crea.
                    val why = if (isLink(header.externalFileAttributes)) LINK else null
                    val target = File(into, sieve.path(header.fileName, header.isDirectory, why) ?: continue)
                    if (header.isDirectory) {
                        target.mkdirs()
                        continue
                    }
                    it.getInputStream(header).use { input -> write(input, target, watch) }
                    if (target.length() != header.uncompressedSize) throw IOException("«${header.fileName}» no ha salido entero")
                    target.setLastModified(header.lastModifiedTimeEpoch)
                }
            } catch (e: ZipException) {
                if (e.type == ZipException.Type.WRONG_PASSWORD) throw BadPassword()
                throw IOException("El archivo está dañado o no se admite", e)
            }
        }
        return sieve.left
    }

    private fun isLink(attributes: ByteArray?) =
        attributes != null && attributes.size == 4 && (attributes[3].toInt() and 0xF0) == 0xA0

    private fun unseven(archive: File, into: File, password: String?, watch: Watch): List<String> {
        val sieve = Sieve()
        try {
            openSeven(archive, password).use { seven ->
                while (true) {
                    watch.check()
                    val entry = seven.nextEntry ?: break
                    if (entry.isAntiItem) continue
                    val target = File(into, sieve.path(entry.name.orEmpty(), entry.isDirectory, if (isLink(entry)) LINK else null) ?: continue)
                    if (entry.isDirectory) {
                        target.mkdirs()
                        continue
                    }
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
        return sieve.left
    }

    private fun isLink(entry: org.apache.commons.compress.archivers.sevenz.SevenZArchiveEntry) =
        entry.hasWindowsAttributes && isUnixLink(entry.windowsAttributes)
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
