package es.doc.docfilesplus

/** La ayuda: temas («#») con apartados («##»), escritos en un solo Markdown dentro de la app. */
class Help(text: String) {
    class Article(val title: String, val body: String)
    class Topic(val title: String, val articles: List<Article>)
    class Hit(val topic: Int, val article: Int, val title: String, val snippet: String)

    val topics: List<Topic> = split(text, "# ").map { (title, body) -> Topic(title, split(body, "## ").map { Article(it.first, it.second) }) }

    private fun split(text: String, mark: String) = ("\n" + text).split("\n$mark").drop(1).map { it.substringBefore('\n').trim() to it.substringAfter('\n', "").trim() }

    /** Los apartados que tienen todas las palabras; delante, los que las llevan en el título. */
    fun search(query: String): List<Hit> {
        val words = Paths.normal(query).split(' ').filter { it.isNotEmpty() }
        if (words.isEmpty()) return emptyList()
        return topics.flatMapIndexed { i, topic ->
            topic.articles.mapIndexedNotNull { j, article ->
                val plain = plain(article.body)
                val title = Paths.normal(article.title)
                val body = Paths.normal(plain.joinToString("\n") + "\n" + topic.title)
                if (!words.all { it in title || it in body }) return@mapIndexedNotNull null
                val line = plain.firstOrNull { words.any { w -> w in Paths.normal(it) } } ?: plain.firstOrNull().orEmpty()
                words.count { it in title } to Hit(i, j, article.title, line)
            }
        }.sortedByDescending { it.first }.map { it.second }
    }

    private fun plain(body: String) = body.lines().filter { !it.startsWith(SHOT) && !it.startsWith("|-") }
        .map { it.replace("**", "").replace("`", "").trim().trim('|').replace("|", ": ").replace(Regex("^(- |\\d+\\. )"), "") }.filter { it.isNotBlank() }

    /** [has] dice si está la captura: si falta una, el texto se entiende igual. */
    fun html(topic: Int, has: (String) -> Boolean): String = topics[topic].articles.withIndex().joinToString("") { (i, article) ->
        "<h2 id=\"a$i\">${Markdown.inline(article.title)}</h2>" + article.body.split(Regex("(?m)(?=^$SHOT)")).joinToString("") { part ->
            val shot = shot.find(part) ?: return@joinToString Markdown.html(part)
            val (name, about) = shot.destructured
            (if (has(name)) "<figure><img src=\"$name.webp\" alt=\"${Markdown.escape(about)}\"><figcaption>${Markdown.escape(about)}</figcaption></figure>" else "") +
                Markdown.html(part.substring(shot.range.last + 1))
        }
    }

    val shots get() = topics.flatMap { t -> t.articles.flatMap { a -> a.body.lines().mapNotNull { shot.find(it)?.groupValues?.get(1) } } }

    private companion object {
        const val SHOT = "@captura "
        val shot = Regex("^$SHOT([a-z-]+): (.*)")
    }
}
