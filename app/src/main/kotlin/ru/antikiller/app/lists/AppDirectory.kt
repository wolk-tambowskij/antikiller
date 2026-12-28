package ru.antikiller.app.lists

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.util.LruCache
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.graphics.drawable.toBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext

data class AppItem(
    val packageName: String,
    val name: String,
    val isSystem: Boolean,
    /** Накладкам оформления и другим пакетам без программы нечего запускать: предлагать их незачем. */
    val hasCode: Boolean = true,
)

/** Установленные приложения. Названия читаются из файла каждого приложения, поэтому системные появляются позже. */
data class AppList(val items: Map<String, AppItem>, val isComplete: Boolean)

/** Названия и иконки установленных приложений. */
class AppDirectory(private val context: Context) {
    private val packages: PackageManager = context.packageManager
    private val icons = LruCache<String, ImageBitmap>(MAX_ICONS)

    /** Сначала приложения владельца, потом все. */
    fun load(): Flow<AppList> = flow {
        val (system, own) = packages.getInstalledApplications(PackageManager.MATCH_DISABLED_COMPONENTS).partition { it.isSystem }
        val items = LinkedHashMap<String, AppItem>()
        suspend fun add(apps: List<ApplicationInfo>) = apps.forEach { info ->
            coroutineContext.ensureActive()
            val hasCode = info.flags and ApplicationInfo.FLAG_HAS_CODE != 0
            val name = if (hasCode) packages.getApplicationLabel(info).toString().trim().ifEmpty { info.packageName } else info.packageName
            items[info.packageName] = AppItem(info.packageName, name, info.isSystem, hasCode)
        }
        add(own)
        emit(AppList(items.toMap(), isComplete = false))
        add(system)
        emit(AppList(items.toMap(), isComplete = true))
    }.flowOn(Dispatchers.IO)

    /** `null`, если приложения уже нет. */
    suspend fun icon(packageName: String, sizePx: Int): ImageBitmap? = icons[packageName] ?: withContext(Dispatchers.IO) {
        try {
            packages.getApplicationIcon(packageName).toBitmap(sizePx, sizePx).asImageBitmap().also { icons.put(packageName, it) }
        } catch (_: PackageManager.NameNotFoundException) {
            null
        }
    }

    private val ApplicationInfo.isSystem get() = flags and ApplicationInfo.FLAG_SYSTEM != 0

    private companion object {
        const val MAX_ICONS = 200
    }
}
