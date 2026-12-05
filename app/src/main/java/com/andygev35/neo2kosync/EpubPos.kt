package com.andygev35.neo2kosync

import android.net.Uri
import org.w3c.dom.Document
import java.io.File
import java.io.InputStream
import java.net.URI
import java.util.zip.ZipFile
import javax.xml.parsers.DocumentBuilderFactory

/**
 * KOReader stores EPUB positions as crengine xpointers, which we cannot reproduce from a
 * percentage. This builds a coarse, chapter-level one ("/body/DocFragment[N]/body") by
 * weighting each spine document by its uncompressed size. Good enough for a KOReader peer to
 * land in the right chapter; the exact paragraph is lost.
 */
object EpubPos {
    private fun parse(stream: InputStream): Document =
        stream.use { DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(it) }

    fun xpointerAt(file: File, fraction: Double): String? {
    return try {
        ZipFile(file).use { zip ->
            val container = parse(zip.getInputStream(zip.getEntry("META-INF/container.xml")))
            val opfPath = container.getElementsByTagName("rootfile").item(0)
                .attributes.getNamedItem("full-path").nodeValue
            val opf = parse(zip.getInputStream(zip.getEntry(opfPath)))
            val base = opfPath.substringBeforeLast('/', "")

            val manifest = HashMap<String, String>()
            val items = opf.getElementsByTagName("item")
            for (i in 0 until items.length) {
                val a = items.item(i).attributes
                manifest[a.getNamedItem("id").nodeValue] = a.getNamedItem("href").nodeValue
            }

            val refs = opf.getElementsByTagName("itemref")
            val sizes = ArrayList<Long>()
            for (i in 0 until refs.length) {
                val id = refs.item(i).attributes.getNamedItem("idref").nodeValue
                val href = manifest[id]
                if (href == null) {
                    sizes.add(0L)
                    continue
                }
                val joined = if (base.isEmpty()) Uri.decode(href) else base + "/" + Uri.decode(href)
                val path = URI(null, null, joined, null).normalize().path
                sizes.add(zip.getEntry(path)?.size?.coerceAtLeast(0L) ?: 0L)
            }

            val total = sizes.sum()
            if (sizes.isEmpty() || total <= 0L) return@use null
            val target = fraction.coerceIn(0.0, 1.0) * total
            var cum = 0L
            var idx = sizes.size - 1
            for (i in sizes.indices) {
                cum += sizes[i]
                if (cum >= target) { idx = i; break }
            }
            "/body/DocFragment[${idx + 1}]/body"
        }
    } catch (e: Exception) {
        null
    }
    }
}
