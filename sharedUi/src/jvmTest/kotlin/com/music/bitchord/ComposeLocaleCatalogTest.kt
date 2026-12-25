package com.music.bitchord

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Document
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Java reports Indonesian and Hebrew with the legacy codes `in` / `iw` on
 * Android 14 and lower, and with `id` / `he` on Android 15+. Compose
 * Multiplatform matches `composeResources` folders by that raw language code,
 * so both folder names must exist or the shared player UI falls back to English
 * on one half of the devices.
 *
 * The legacy folders are copies, so this test fails when the two copies drift
 * apart (for example when a new key lands in `values-id` only).
 */
class ComposeLocaleCatalogTest {

    private val composeResources: File by lazy {
        val projectRoot = File(".").canonicalFile
        val fromRoot = File(projectRoot, "sharedUi/src/commonMain/composeResources")
        if (fromRoot.exists()) fromRoot else File(projectRoot, "src/commonMain/composeResources")
    }

    /** Language tag to the folder pair: BCP-47 code, then the legacy code Java reports. */
    private val aliases = listOf("id" to "in", "he" to "iw")

    private fun parse(folder: String): Document {
        val file = File(composeResources, "values-$folder/strings.xml")
        assertTrue("values-$folder/strings.xml must exist", file.exists())
        return DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)
    }

    /** Every translatable entry, keyed by `type:name` so a plural cannot mask a string. */
    private fun entries(doc: Document): Map<String, String> {
        val out = linkedMapOf<String, String>()
        for (type in listOf("string", "plurals", "string-array")) {
            val nodes = doc.getElementsByTagName(type)
            for (i in 0 until nodes.length) {
                val element = nodes.item(i) as Element
                if (element.getAttribute("translatable") == "false") continue
                val name = element.getAttribute("name")
                if (name.isNotEmpty()) out["$type:$name"] = element.textContent.trim()
            }
        }
        return out
    }

    @Test
    fun `legacy locale folders stay identical to their BCP-47 twin`() {
        for ((tag, legacy) in aliases) {
            val modern = entries(parse(tag))
            val legacyEntries = entries(parse(legacy))
            assertTrue("values-$tag must contain strings", modern.isNotEmpty())
            assertEquals(
                "values-$legacy must use the same keys as values-$tag",
                modern.keys,
                legacyEntries.keys,
            )
            for (key in modern.keys) {
                assertEquals("values-$legacy/$key must match values-$tag", modern[key], legacyEntries[key])
            }
        }
    }
}
