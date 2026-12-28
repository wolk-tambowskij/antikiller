package ru.antikiller.adb.system

import java.time.DateTimeException
import java.time.LocalDateTime
import java.time.ZoneId

/** Запись журнала завершений Android 11 и новее. */
data class ProcessExit(
    val packageName: String,
    val process: String,
    val pid: Int,
    val timeMillis: Long,
    /** Число из `ApplicationExitInfo`: 13 это «завершила система», 10 «по просьбе». */
    val reason: Int,
    val subreason: Int?,
    val description: String,
)

/**
 * Разбирает `dumpsys activity exit-info` построчно: он выдаёт мегабайты. В Android 11 каждое поле на
 * своей строке, позже несколько полей на одной. Числа и даты бывают записаны цифрами языка телефона.
 */
class ExitInfoParser(private val zone: ZoneId = ZoneId.systemDefault()) {
    private var packageName: String? = null
    private var fields: HashMap<String, String>? = null
    private val result = ArrayList<ProcessExit>()

    /** Это журнал завершений, а не ответ «такой команды нет». */
    var isRecognized = false
        private set

    fun add(line: String) {
        val text = line.trim()
        when {
            "ACTIVITY MANAGER PROCESS EXIT INFO" in text -> isRecognized = true
            text.startsWith("package: ") -> {
                flush()
                packageName = text.removePrefix("package: ").trim()
            }
            text.startsWith("ApplicationExitInfo #") -> {
                flush()
                fields = HashMap()
            }
            text.startsWith("Historical Process Exit") -> flush()
            else -> fields?.let { read(text, it) }
        }
    }

    fun finish(): List<ProcessExit> {
        flush()
        return result
    }

    private fun read(text: String, fields: HashMap<String, String>) {
        // В описании может быть что угодно, поэтому остальные поля ищутся только до и после него.
        val start = DESCRIPTION.find(text)
        val before = if (start == null) text else text.substring(0, start.range.first)
        if (start != null) {
            val rest = text.substring(start.range.last + 1)
            fields["description"] = STATE.find(rest)?.let { rest.substring(0, it.range.first) } ?: rest
        }
        FIELD.findAll(before).forEach { fields.putIfAbsent(it.groupValues[1], it.groupValues[2].trim()) }
    }

    private fun flush() {
        val fields = fields ?: return
        this.fields = null
        result += ProcessExit(
            packageName = packageName ?: return,
            process = fields["process"] ?: return,
            pid = fields["pid"]?.number() ?: return,
            timeMillis = fields["timestamp"]?.let(::time) ?: return,
            reason = fields["reason"]?.substringBefore(' ')?.number() ?: return,
            subreason = fields["subreason"]?.substringBefore(' ')?.number(),
            description = fields["description"].orEmpty().takeIf { it != "null" }.orEmpty(),
        )
    }

    private fun time(text: String): Long? {
        val match = TIME.find(text.latinDigits()) ?: return null
        val (year, month, day, hour, minute, second, millis) = match.destructured
        return try {
            LocalDateTime.of(year.toInt(), month.toInt(), day.toInt(), hour.toInt(), minute.toInt(), second.toInt(), millis.toInt() * 1_000_000)
                .atZone(zone).toInstant().toEpochMilli()
        } catch (_: DateTimeException) {
            null
        }
    }

    private companion object {
        val DESCRIPTION = Regex("""(?:^|\s)description=""")
        val STATE = Regex("""\s+state=(?:empty|\S+ bytes)(?:\s.*)?$""")
        val FIELD = Regex("""(?:^|\s)(timestamp|pid|process|reason|subreason)=(.*?)(?=\s+[a-zA-Z]+=|$)""")
        val TIME = Regex("""(\d{4})-(\d\d)-(\d\d) (\d\d):(\d\d):(\d\d)\.(\d{3})""")
    }
}

/** Числа телефон может печатать цифрами своего языка, например арабскими. */
internal fun String.latinDigits(): String =
    if (none { it > '\u007f' && it.isDigit() }) this
    else map { if (it.isDigit()) '0' + Character.digit(it, 10) else it }.joinToString("")

internal fun String.number(): Int? = latinDigits().toIntOrNull()
