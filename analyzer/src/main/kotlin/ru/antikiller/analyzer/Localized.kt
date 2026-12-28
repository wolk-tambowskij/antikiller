package ru.antikiller.analyzer

import kotlinx.serialization.Serializable

/** Текст на двух языках приложения. */
@Serializable
data class Localized(val ru: String, val en: String) {
    constructor(text: String) : this(text, text)

    fun get(language: String) = if (language == "ru") ru else en
}
