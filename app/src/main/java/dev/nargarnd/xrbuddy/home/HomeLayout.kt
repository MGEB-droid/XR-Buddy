package dev.nargarnd.xrbuddy.home

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** A named group of apps; apps in a folder show only inside it. Apps are flattened component names. */
data class AppFolder(val id: String, val name: String, val apps: List<String>)

/**
 * How Glasses Home arranges the app grid: up to [MAX_FAVOURITES] favourites pinned above it, and
 * folders. Entries are flattened [android.content.ComponentName]s; ones whose app is gone are simply
 * not shown (and dropped by [prune]).
 */
data class HomeLayout(val favourites: Set<String> = emptySet(), val folders: List<AppFolder> = emptyList()) {
    fun folderOf(app: String): AppFolder? = folders.firstOrNull { app in it.apps }

    companion object {
        const val MAX_FAVOURITES = 6
    }
}

/** Persists the [HomeLayout] as JSON in its own prefs file; every change goes through [update]. */
class HomeLayoutStore(context: Context) {
    private val prefs = context.getSharedPreferences("home_layout", Context.MODE_PRIVATE)
    private val _layout = MutableStateFlow(read())
    val layout: StateFlow<HomeLayout> = _layout

    @Synchronized
    fun update(change: (HomeLayout) -> HomeLayout) {
        val next = change(_layout.value).let { l ->
            // A folder emptied by moving its last app out goes away with it.
            l.copy(folders = l.folders.filter { it.apps.isNotEmpty() })
        }
        if (next == _layout.value) return
        _layout.value = next
        prefs.edit().putString(KEY, write(next)).apply()
    }

    fun toggleFavourite(app: String) = update { l ->
        when {
            app in l.favourites -> l.copy(favourites = l.favourites - app)
            l.favourites.size >= HomeLayout.MAX_FAVOURITES -> l
            else -> l.copy(favourites = l.favourites + app)
        }
    }

    /** Moves [app] into [folderId], out of whatever folder it was in. */
    fun moveToFolder(app: String, folderId: String) = update { l ->
        l.copy(folders = l.folders.map { f ->
            when {
                f.id == folderId -> if (app in f.apps) f else f.copy(apps = f.apps + app)
                else -> f.copy(apps = f.apps - app)
            }
        })
    }

    fun newFolder(name: String, app: String) = update { l ->
        val cleared = l.folders.map { it.copy(apps = it.apps - app) }
        l.copy(folders = cleared + AppFolder(UUID.randomUUID().toString(), name, listOf(app)))
    }

    fun removeFromFolder(app: String) = update { l -> l.copy(folders = l.folders.map { it.copy(apps = it.apps - app) }) }

    fun renameFolder(folderId: String, name: String) = update { l ->
        l.copy(folders = l.folders.map { if (it.id == folderId) it.copy(name = name) else it })
    }

    /** Deletes the folder; its apps go back to the main grid. */
    fun deleteFolder(folderId: String) = update { l -> l.copy(folders = l.folders.filter { it.id != folderId }) }

    /** Forgets apps that are no longer installed. */
    fun prune(installed: Set<String>) = update { l ->
        l.copy(
            favourites = l.favourites.filterTo(mutableSetOf()) { it in installed },
            folders = l.folders.map { f -> f.copy(apps = f.apps.filter { it in installed }) },
        )
    }

    private fun read(): HomeLayout = runCatching {
        val o = JSONObject(prefs.getString(KEY, null) ?: return HomeLayout())
        val favs = o.optJSONArray("favourites")?.strings().orEmpty().toSet()
        val folders = o.optJSONArray("folders")?.let { a ->
            (0 until a.length()).map { i ->
                val f = a.getJSONObject(i)
                AppFolder(f.getString("id"), f.getString("name"), f.getJSONArray("apps").strings())
            }
        }.orEmpty()
        HomeLayout(favs, folders)
    }.getOrDefault(HomeLayout())

    private fun write(l: HomeLayout): String = JSONObject()
        .put("favourites", JSONArray(l.favourites.toList()))
        .put("folders", JSONArray(l.folders.map { f ->
            JSONObject().put("id", f.id).put("name", f.name).put("apps", JSONArray(f.apps))
        }))
        .toString()

    private fun JSONArray.strings() = (0 until length()).map { getString(it) }

    private companion object {
        const val KEY = "layout"
    }
}
