package alanna.compose.parser

import org.w3c.dom.Element
import org.xml.sax.SAXException
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory
import javax.xml.parsers.ParserConfigurationException

/**
 * Lightweight, safe static parser for Android `res/values/strings.xml` files (RC-13).
 *
 * Extracts `<string name="key">value</string>` declarations using a hardened DOM XML parser
 * with external DTD/entity resolution disabled so malformed or untrusted XML files fail safely
 * without impacting the Compose pipeline.
 */
internal object AndroidStringResourceParser {

    private val WHITESPACE_RUN_REGEX = Regex("\\s+")
    private val UNICODE_ESCAPE_REGEX = Regex("\\\\u([0-9a-fA-F]{4})")

    /**
     * Parses all [files] in order and merges their string entries into a single lookup map.
     *
     * Earlier files in [files] take precedence when identical resource keys appear in multiple
     * Gradle modules (typically calling module -> `app` -> dependency modules).
     *
     * @param files Ordered list of `strings.xml` paths.
     * @return Merged map from Android string resource name to normalized text content.
     */
    fun parseFiles(files: Collection<Path>): Map<String, String> {
        if (files.isEmpty()) return emptyMap()
        val merged = LinkedHashMap<String, String>()
        for (file in files) {
            val entries = parseFile(file)
            for ((key, value) in entries) {
                merged.putIfAbsent(key, value)
            }
        }
        return merged
    }

    /**
     * Reads and parses a single Android `strings.xml` [file] into a `key -> text` map.
     *
     * @param file Path to a `strings.xml` file.
     * @return Parsed resource entries, or an empty map if the file cannot be read or parsed.
     */
    fun parseFile(file: Path): Map<String, String> {
        if (!Files.isRegularFile(file)) return emptyMap()
        return try {
            val factory = createSecureDocumentBuilderFactory()
            val document = Files.newInputStream(file).use { stream ->
                factory.newDocumentBuilder().parse(stream)
            }
            val stringNodes = document.getElementsByTagName("string")
            if (stringNodes.length == 0) return emptyMap()

            buildMap(stringNodes.length) {
                for (index in 0 until stringNodes.length) {
                    val element = stringNodes.item(index) as? Element ?: continue
                    val name = element.getAttribute("name").trim()
                    if (name.isEmpty()) continue
                    val normalizedValue = normalizeResourceText(element.textContent.orEmpty())
                    putIfAbsent(name, normalizedValue)
                }
            }
        } catch (_: IOException) {
            emptyMap()
        } catch (_: SAXException) {
            emptyMap()
        } catch (_: ParserConfigurationException) {
            emptyMap()
        }
    }

    /**
     * Builds a hardened [DocumentBuilderFactory] with DTDs and external entities disabled.
     */
    internal fun createSecureDocumentBuilderFactory(): DocumentBuilderFactory =
        DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = false
            isExpandEntityReferences = false
            setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true)
            setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
            setFeature("http://xml.org/sax/features/external-general-entities", false)
            setFeature("http://xml.org/sax/features/external-parameter-entities", false)
            setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false)
        }

    /**
     * Normalizes raw XML text according to Android string resource rules (quotes, whitespace, escapes).
     */
    internal fun normalizeResourceText(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return ""

        val collapsed = if (trimmed.length >= 2 && trimmed.startsWith("\"") && trimmed.endsWith("\"")) {
            trimmed.substring(1, trimmed.length - 1)
        } else {
            trimmed.replace(WHITESPACE_RUN_REGEX, " ")
        }
        return unescapeAndroidEscapes(collapsed)
    }

    /**
     * Unescapes standard Android XML resource backslash sequences (`\'`, `\"`, `\n`, `\t`, `\\`, `\uXXXX`).
     */
    private fun unescapeAndroidEscapes(text: String): String {
        if ('\\' !in text) return text
        val builder = StringBuilder(text.length)
        var index = 0
        while (index < text.length) {
            val ch = text[index]
            if (ch == '\\' && index + 1 < text.length) {
                when (val next = text[index + 1]) {
                    '\'' -> { builder.append('\''); index += 2 }
                    '"' -> { builder.append('"'); index += 2 }
                    '\\' -> { builder.append('\\'); index += 2 }
                    'n' -> { builder.append(' '); index += 2 }
                    't' -> { builder.append(' '); index += 2 }
                    '@', '?' -> { builder.append(next); index += 2 }
                    'u' if index + 6 <= text.length -> {
                        val slice = text.substring(index, index + 6)
                        val match = UNICODE_ESCAPE_REGEX.matchEntire(slice)
                        val codePoint = match?.groupValues?.get(1)?.toIntOrNull(16)
                        if (codePoint != null) {
                            builder.append(codePoint.toChar())
                            index += 6
                        } else {
                            builder.append(ch)
                            index++
                        }
                    }
                    else -> { builder.append(ch); index++ }
                }
            } else {
                builder.append(ch)
                index++
            }
        }
        return builder.toString().trim()
    }
}
