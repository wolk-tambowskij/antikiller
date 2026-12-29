package ru.antikiller.app.texts

import org.junit.Test
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class RussianTextsTest {

    /** Приложение обращается к владельцу на «ты» везде: в строках, базах и русском README. */
    @Test
    fun `the owner is always addressed in the same way`() {
        val files = File("src/main/assets").walk().filter { it.extension == "json" }.toList() +
            File("src/main/res/values-ru/strings.xml") + File("../README.ru.md")
        assertTrue(files.size > 4)
        val formal = files.flatMap { file ->
            file.readLines().flatMapIndexed { index, line ->
                FORMAL.findAll(line).map { it.value }.filter { it.lowercase() !in NOT_FORMAL }.map { "${file.name}:${index + 1}: $it" }
            }
        }
        assertEquals(emptyList(), formal)
    }

    private companion object {
        /** «Вы», «ваш» и глаголы вроде «нажмите», «откройте», «начнёте». */
        val FORMAL = Regex("""(?<![а-яё])(?:вы|вас|вам|вами|ваш[а-яё]*|[а-яё]+(?:[йь]те|[иеё]те)(?:сь)?)(?![а-яё])""", RegexOption.IGNORE_CASE)
        val NOT_FORMAL = setOf("ответе", "отчёте")
    }
}
