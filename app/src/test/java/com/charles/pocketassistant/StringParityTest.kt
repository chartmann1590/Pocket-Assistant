package com.charles.pocketassistant

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Parity guard between values/strings.xml (English) and values-es/strings.xml.
 *
 * Fails when:
 *  - a key exists in one locale but not the other,
 *  - positional specifiers (%1$s, %2$d, ...) differ between locales,
 *  - a translatable string longer than three words has an identical
 *    value in both locales (likely a missed translation), unless the
 *    key is in [IDENTICAL_OK].
 */
class StringParityTest {

    companion object {
        // Keys allowed to have identical values in both locales:
        // brand names, proper nouns, technical terms, format-only strings.
        val IDENTICAL_OK = setOf(
            "app_name",
            "tasks_dialog_ok",
            "import_source_file_subtitle",
            "settings_mode_ollama",
            "item_ollama",
            "settings_mode_local",
            "onboarding_ollama_title",
            "rewards_time_hours",
            "rewards_tier_credits",
            "home_title_tasks_csv",
            "home_title_tasks_ics",
            "home_title_tasks_json",
        )

        private val SPECIFIER = Regex("""%(\d+\$)?[sdfx]""")

        private fun loadStrings(path: String): Map<String, String> {
            val file = File(path)
            assertTrue("Missing resource file: $path", file.exists())
            val factory = DocumentBuilderFactory.newInstance()
            val doc = factory.newDocumentBuilder().parse(file)
            val result = LinkedHashMap<String, String>()
            val nodes = doc.getElementsByTagName("string")
            for (i in 0 until nodes.length) {
                val node = nodes.item(i)
                val name = node.attributes.getNamedItem("name")?.nodeValue ?: continue
                result[name] = node.textContent
            }
            return result
        }

        private fun specifiers(value: String): List<String> =
            SPECIFIER.findAll(value).map { it.value }.toList().sorted()
    }

    private fun resDir(locale: String): String {
        // Gradle unit tests run with the module directory as working dir;
        // fall back to the repo root if invoked from there.
        val moduleBase = "app/src/main/res"
        val repoBase = "src/main/res"
        val base = when {
            File(moduleBase).exists() -> moduleBase
            File(repoBase).exists() -> repoBase
            else -> moduleBase
        }
        return if (locale == "default") "$base/values" else "$base/values-$locale"
    }

    @Test
    fun keySetsMatchBetweenEnglishAndSpanish() {
        val en = loadStrings("${resDir("default")}/strings.xml")
        val es = loadStrings("${resDir("es")}/strings.xml")
        val missingInEs = en.keys - es.keys
        val missingInEn = es.keys - en.keys
        assertTrue("Keys missing from values-es: $missingInEs", missingInEs.isEmpty())
        assertTrue("Keys missing from values (English): $missingInEn", missingInEn.isEmpty())
        assertEquals(en.size, es.size)
    }

    @Test
    fun positionalSpecifiersMatch() {
        val en = loadStrings("${resDir("default")}/strings.xml")
        val es = loadStrings("${resDir("es")}/strings.xml")
        val mismatches = mutableListOf<String>()
        for ((key, enValue) in en) {
            val esValue = es[key] ?: continue
            if (specifiers(enValue) != specifiers(esValue)) {
                mismatches += "$key: en=${specifiers(enValue)} es=${specifiers(esValue)}"
            }
        }
        assertTrue("Specifier mismatches:\n" + mismatches.joinToString("\n"), mismatches.isEmpty())
    }

    @Test
    fun longStringsAreTranslated() {
        val en = loadStrings("${resDir("default")}/strings.xml")
        val es = loadStrings("${resDir("es")}/strings.xml")
        val suspicious = mutableListOf<String>()
        for ((key, enValue) in en) {
            val esValue = es[key] ?: continue
            if (key in IDENTICAL_OK) continue
            val words = enValue.split(Regex("""\s+""")).filter { it.isNotBlank() }
            if (words.size > 3 && enValue.trim() == esValue.trim()) {
                suspicious += key
            }
        }
        assertTrue(
            "Strings with >3 words identical in both locales (add to IDENTICAL_OK if intentional): $suspicious",
            suspicious.isEmpty()
        )
    }
}
