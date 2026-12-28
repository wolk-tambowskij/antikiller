package ru.antikiller.app

import android.content.Context
import androidx.core.content.edit
import ru.antikiller.adb.connect.KeyExpiryBackup
import ru.antikiller.adb.connect.MethodKind

class AppPreferences(context: Context) : KeyExpiryBackup {
    private val store = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    /** Способ, выбранный вручную; `null`: первый доступный. */
    var preferredMethod: MethodKind?
        get() = store.getString(METHOD, null)?.let { name -> MethodKind.entries.firstOrNull { it.name == name } }
        set(value) = store.edit { putString(METHOD, value?.name) }

    /** Согласие из мастера: восстанавливать подключение без нажатия. По умолчанию его нет. */
    var autoRestore: Boolean
        get() = store.getBoolean(AUTO_RESTORE, false)
        set(value) = store.edit { putBoolean(AUTO_RESTORE, value) }

    /** Согласие из мастера: отключить срок, после которого Android забывает ключ. */
    var keepKeyForever: Boolean
        get() = store.getBoolean(KEEP_KEY, false)
        set(value) = store.edit { putBoolean(KEEP_KEY, value) }

    override val isSaved: Boolean get() = store.contains(EXPIRY)
    override val previous: Long? get() = store.getString(EXPIRY, null)?.toLongOrNull()
    override fun save(previous: Long?) = store.edit(commit = true) { putString(EXPIRY, previous?.toString() ?: UNSET) }
    override fun clear() = store.edit(commit = true) { remove(EXPIRY) }

    private companion object {
        const val METHOD = "preferred_method"
        const val AUTO_RESTORE = "auto_restore"
        const val KEEP_KEY = "keep_key_forever"
        const val EXPIRY = "previous_key_expiry"
        const val UNSET = "unset"
    }
}
