package com.aly.sahlsync

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Test
import org.w3c.dom.Element

class ArabicStringsQualityTest {
    private fun read(locale: String): Map<String, String> {
        val relative = "src/main/res/$locale/strings.xml"
        val file = listOf(File(relative), File("app", relative)).first { it.isFile }
        val factory = DocumentBuilderFactory.newInstance()
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
        val root = factory.newDocumentBuilder().parse(file).documentElement
        val result = linkedMapOf<String, String>()
        fun add(key: String, value: String) {
            check(result.put(key, value) == null) { "Duplicate resource: $key" }
        }
        for (i in 0 until root.childNodes.length) {
            val element = root.childNodes.item(i) as? Element ?: continue
            val key = element.tagName + ":" + element.getAttribute("name")
            when (element.tagName) {
                "string" -> add(key, element.textContent)
                "string-array", "plurals" -> {
                    val items = element.getElementsByTagName("item")
                    for (j in 0 until items.length) {
                        val item = items.item(j) as Element
                        val suffix = if (element.tagName == "plurals") item.getAttribute("quantity") else j.toString()
                        add("$key:$suffix", item.textContent)
                    }
                }
            }
        }
        return result
    }

    @Test fun arabicQualityAndParity() {
        // Known misspellings, not a general-purpose Arabic spellchecker.
        val incorrect = mapOf(
            "اعدادات" to "إعدادات", "الاعدادات" to "الإعدادات",
            "اشعارات" to "إشعارات", "الاشعارات" to "الإشعارات",
            "اضافة" to "إضافة", "الغاء" to "إلغاء", "اغلاق" to "إغلاق",
            "انشاء" to "إنشاء", "ايقاف" to "إيقاف", "اظهار" to "إظهار",
            "اخفاء" to "إخفاء", "اعادة" to "إعادة", "ارسال" to "إرسال",
            "اذن" to "إذن", "امس" to "أمس", "او" to "أو",
            "اكثر" to "أكثر", "اقل" to "أقل", "افضل" to "أفضل",
            "اسبوع" to "أسبوع", "اخرى" to "أخرى", "أخري" to "أخرى",
            "المزامنه" to "المزامنة", "استعاده" to "استعادة",
            "اضافه" to "إضافة", "إضافه" to "إضافة", "اللغه" to "اللغة",
            "علي" to "على", "الي" to "إلى", "إلي" to "إلى"
        )
        val en = read("values")
        val ar = read("values-ar")
        check(en.keys == ar.keys) { "Resource parity: missing=${en.keys - ar.keys}, extra=${ar.keys - en.keys}" }
        val format = Regex("""%(?:\d+\$)?[-#+ 0,(<]*\d*(?:\.\d+)?[tT]?[a-zA-Z%]""")
        fun tokens(value: String) = format.findAll(value).map { it.value }.sorted().toList()
        val errors = mutableListOf<String>()
        for ((key, value) in ar) {
            if (tokens(en.getValue(key)) != tokens(value)) errors.add("$key: format placeholders differ")
            if (!Regex("[\\u0600-\\u06FF]").containsMatchIn(value)) continue
            val normalized = value.replace(Regex("[\\u064B-\\u0652]"), "")
            val words = Regex("[\\u0621-\\u064A]+").findAll(normalized).map { it.value }
            for (word in words) {
                val candidates = listOf(word, word.removePrefix("و"), word.removePrefix("ف"))
                for (candidate in candidates) {
                    incorrect[candidate]?.let { errors.add("$key: $candidate → $it") }
                }
            }
            // ASCII comma/semicolon/question mark adjoining Arabic prose.
            if (Regex("""[\p{IsArabic}][,;?]|[,;?]\s*[\p{IsArabic}]""").containsMatchIn(value))
                errors.add("$key: use Arabic punctuation")
        }
        check(errors.isEmpty()) { errors.joinToString("\n") }
    }
}
