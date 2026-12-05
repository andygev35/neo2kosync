package com.andygev35.neo2kosync

import android.net.Uri
import org.w3c.dom.Document
import java.io.File
import java.io.InputStream
import java.net.URI
import java.util.zip.ZipFile
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Turns a book percentage into a crengine-style xpointer that KOReader (and Kobalt) can open.
 *
 * Chapters (spine documents) are weighted by visible text length. Inside the chosen chapter the
 * position is mapped to the block element (p, div, h1, ...) containing that text offset, so you
 * land near the right paragraph instead of at a chapter start. Sibling indices are written only
 * where a parent has more than one child with the same tag, which is how KOReader stores them.
 *
 * tools/xpointer_ref.py is a Python reference of the same algorithm.
 */
object EpubPos {
    private class Node(val tag: String, val parent: Node?) {
        val children = ArrayList<Node>()
        var textStart = 0
        var textEnd = 0
    }

    private class Spine(
        val stamp: String,
        val docs: List<String>,
        val lengths: IntArray,
        val toc: List<Pair<String, Int>> // normalized title -> spine index
    )

    private val VOID = setOf(
        "br", "hr", "img", "input", "meta", "link", "col", "area", "base", "wbr",
        "embed", "source", "track", "param"
    )
    private val BLOCK = setOf(
        "p", "div", "h1", "h2", "h3", "h4", "h5", "h6", "li", "blockquote", "section",
        "article", "aside", "pre", "figure", "figcaption", "dd", "dt", "td", "th", "tr",
        "table", "ul", "ol", "dl", "body"
    )
    private val TOKEN = Regex(
        "<!--.*?-->|<!\\[CDATA\\[.*?\\]\\]>|<\\?.*?\\?>|<(/?)([A-Za-z][A-Za-z0-9:_.-]*)([^>]*)>",
        RegexOption.DOT_MATCHES_ALL
    )
    private val BODY_OPEN = Regex("<body[\\s>]", RegexOption.IGNORE_CASE)
    private val WS = Regex("\\s+")
    private val ENTITY = Regex("&#?\\w+;")

    private val cache = HashMap<String, Spine>()

    private fun parseXml(stream: InputStream): Document =
        stream.use { DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(it) }

    private fun textLen(t: String): Int {
        if (t.isEmpty()) return 0
        val c = ENTITY.replace(WS.replace(t, " "), "x")
        return if (c.isBlank()) 0 else c.length
    }

    /** Builds a light element tree of an XHTML document's body with visible-text ranges. */
    private fun parseBody(xhtml: String): Pair<Node, Int>? {
        val bodyAt = BODY_OPEN.find(xhtml)?.range?.first ?: return null
        val s = xhtml.substring(bodyAt)
        val root = Node("body", null)
        var cur = root
        var len = 0
        var last = 0
        var seenBody = false
        for (m in TOKEN.findAll(s)) {
            len += textLen(s.substring(last, m.range.first))
            last = m.range.last + 1
            val name = m.groups[2]?.value?.lowercase() ?: continue
            val closing = m.groupValues[1] == "/"
            if (!seenBody) {
                if (name == "body" && !closing) seenBody = true
                continue
            }
            if (!closing) {
                val n = Node(name, cur)
                n.textStart = len
                cur.children.add(n)
                val selfClosing = m.groupValues[3].trimEnd().endsWith("/")
                if (selfClosing || name in VOID) n.textEnd = len else cur = n
            } else {
                if (name == "body") break
                var target: Node? = cur
                while (target != null && target !== root && target.tag != name) target = target.parent
                if (target != null && target !== root) {
                    var c: Node? = cur
                    while (c != null && c !== target) {
                        c.textEnd = len
                        c = c.parent
                    }
                    target.textEnd = len
                    cur = target.parent ?: root
                }
            }
        }
        var c: Node? = cur
        while (c != null && c !== root) {
            c.textEnd = len
            c = c.parent
        }
        root.textEnd = len
        return Pair(root, len)
    }

    private fun readEntry(zip: ZipFile, path: String): String? {
        if (path.isEmpty()) return null
        val e = zip.getEntry(path) ?: return null
        return zip.getInputStream(e).bufferedReader(Charsets.UTF_8).use { it.readText() }
    }

    private fun loadSpine(zip: ZipFile, stamp: String): Spine {
        val container = parseXml(zip.getInputStream(zip.getEntry("META-INF/container.xml")))
        val opfPath = container.getElementsByTagName("rootfile").item(0)
            .attributes.getNamedItem("full-path").nodeValue
        val opf = parseXml(zip.getInputStream(zip.getEntry(opfPath)))
        val base = opfPath.substringBeforeLast('/', "")

        val manifest = HashMap<String, String>()
        val items = opf.getElementsByTagName("item")
        for (i in 0 until items.length) {
            val a = items.item(i).attributes
            manifest[a.getNamedItem("id").nodeValue] = a.getNamedItem("href").nodeValue
        }

        val docs = ArrayList<String>()
        val refs = opf.getElementsByTagName("itemref")
        for (i in 0 until refs.length) {
            val id = refs.item(i).attributes.getNamedItem("idref").nodeValue
            val href = manifest[id]
            if (href == null) {
                docs.add("")
                continue
            }
            val joined = if (base.isEmpty()) Uri.decode(href) else base + "/" + Uri.decode(href)
            docs.add(URI(null, null, joined, null).normalize().path)
        }

        val lengths = IntArray(docs.size)
        for (i in docs.indices) {
            val text = try { readEntry(zip, docs[i]) } catch (e: Exception) { null }
            lengths[i] = if (text == null) 0 else (parseBody(text)?.second ?: 0)
        }
        return Spine(stamp, docs, lengths, loadToc(zip, opf, base, docs))
    }

    private fun norm(t: String): String =
        WS.replace(ENTITY.replace(Regex("<[^>]*>").replace(t, ""), " "), " ").trim().lowercase()

    /** Table of contents (EPUB3 nav or EPUB2 ncx) as normalized title -> spine index. */
    private fun loadToc(zip: ZipFile, opf: Document, base: String, docs: List<String>): List<Pair<String, Int>> {
        val out = ArrayList<Pair<String, Int>>()
        try {
            var tocPath: String? = null
            var isNav = false
            val items = opf.getElementsByTagName("item")
            for (i in 0 until items.length) {
                val a = items.item(i).attributes
                val props = a.getNamedItem("properties")?.nodeValue ?: ""
                val type = a.getNamedItem("media-type")?.nodeValue ?: ""
                val href = a.getNamedItem("href").nodeValue
                if (props.split(' ').contains("nav")) { tocPath = href; isNav = true; break }
                if (type == "application/x-dtbncx+xml") tocPath = href
            }
            val rel = tocPath ?: return out
            val full = if (base.isEmpty()) Uri.decode(rel) else base + "/" + Uri.decode(rel)
            val tocFull = URI(null, null, full, null).normalize().path
            val dir = tocFull.substringBeforeLast('/', "")
            val text = readEntry(zip, tocFull) ?: return out
            val pairs = ArrayList<Pair<String, String>>() // title, href
            if (isNav) {
                for (m in Regex("<a\\b[^>]*href=\"([^\"]+)\"[^>]*>(.*?)</a>", RegexOption.DOT_MATCHES_ALL).findAll(text))
                    pairs.add(Pair(m.groupValues[2], m.groupValues[1]))
            } else {
                for (m in Regex("<navLabel>\\s*<text>(.*?)</text>.*?<content[^>]*src=\"([^\"]+)\"", RegexOption.DOT_MATCHES_ALL).findAll(text))
                    pairs.add(Pair(m.groupValues[1], m.groupValues[2]))
            }
            for ((title, href) in pairs) {
                val file = Uri.decode(href.substringBefore('#'))
                val j = if (dir.isEmpty()) file else "$dir/$file"
                val path = URI(null, null, j, null).normalize().path
                val idx = docs.indexOf(path)
                if (idx >= 0) out.add(Pair(norm(title), idx))
            }
        } catch (e: Exception) {
        }
        return out
    }

    /**
     * Position from NeoReader's own footer: chapter title plus "page i of n" inside the chapter.
     * The chapter is the run of spine documents from its TOC entry to the next one, so the
     * result does not depend on how NeoReader and KOReader paginate or weight text.
     */
    @Synchronized
    fun xpointerInChapter(file: File, title: String, i: Int, n: Int): String? {
        if (n <= 0 || i < 1 || i > n) return null
        return try {
            ZipFile(file).use { zip ->
                val stamp = "${file.length()}:${file.lastModified()}"
                val sp = cache[file.path]?.takeIf { it.stamp == stamp }
                    ?: loadSpine(zip, stamp).also { cache[file.path] = it }
                val t = norm(title)
                val k = sp.toc.indexOfFirst { it.first == t }
                if (k < 0) return@use null
                val first = sp.toc[k].second
                var last = sp.docs.size - 1
                for (j in k + 1 until sp.toc.size) {
                    if (sp.toc[j].second > first) { last = sp.toc[j].second - 1; break }
                }
                var chapterLen = 0
                for (d in first..last) chapterLen += sp.lengths[d]
                if (chapterLen <= 0) return@use null
                var target = ((i - 1).toDouble() / n) * chapterLen
                for (d in first..last) {
                    val l = sp.lengths[d]
                    if (l > 0 && target < l) {
                        val head = "/body/DocFragment[${d + 1}]/body"
                        val text = readEntry(zip, sp.docs[d]) ?: return@use head
                        val root = parseBody(text)?.first ?: return@use head
                        return@use head + pathTail(blockAt(root, target.toInt()))
                    }
                    target -= l
                }
                null
            }
        } catch (e: Exception) {
            null
        }
    }

    /** Deepest block element containing text offset [off]. */
    private fun blockAt(root: Node, off: Int): Node {
        var n = root
        while (true) {
            val next = n.children.firstOrNull { it.textEnd > off } ?: break
            if (next.tag !in BLOCK) break
            n = next
        }
        return n
    }

    private fun pathTail(node: Node): String {
        val parts = ArrayList<String>()
        var c: Node = node
        while (true) {
            val p = c.parent ?: break
            val self = c
            val same = p.children.filter { it.tag == self.tag }
            parts.add(if (same.size > 1) "${self.tag}[${same.indexOf(self) + 1}]" else self.tag)
            c = p
        }
        if (parts.isEmpty()) return ""
        parts.reverse()
        return "/" + parts.joinToString("/") + ".0"
    }

    @Synchronized
    fun xpointerAt(file: File, fraction: Double): String? {
        return try {
            ZipFile(file).use { zip ->
                val stamp = "${file.length()}:${file.lastModified()}"
                val sp = cache[file.path]?.takeIf { it.stamp == stamp }
                    ?: loadSpine(zip, stamp).also { cache[file.path] = it }

                val total = sp.lengths.sum()
                if (total <= 0) return@use null
                val target = fraction.coerceIn(0.0, 1.0) * total

                var cum = 0.0
                var idx = -1
                var off = 0
                for (i in sp.lengths.indices) {
                    val l = sp.lengths[i]
                    if (l > 0 && target < cum + l) {
                        idx = i
                        off = (target - cum).toInt()
                        break
                    }
                    cum += l
                }
                if (idx < 0) {
                    idx = sp.lengths.indices.last { sp.lengths[it] > 0 }
                    off = Math.max(0, sp.lengths[idx] - 1)
                }

                val head = "/body/DocFragment[${idx + 1}]/body"
                val text = readEntry(zip, sp.docs[idx]) ?: return@use head
                val root = parseBody(text)?.first ?: return@use head
                head + pathTail(blockAt(root, off))
            }
        } catch (e: Exception) {
            null
        }
    }
}
