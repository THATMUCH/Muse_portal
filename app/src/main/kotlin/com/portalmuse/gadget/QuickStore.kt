package com.portalmuse.gadget

import android.content.Context
import com.portalmuse.core.QuickHost
import com.portalmuse.core.QuickPhrase
import com.portalmuse.core.QuickRegistry
import org.json.JSONArray
import org.json.JSONException

/** The quick-action registry, kept in the app's settings. */
object QuickStore : QuickHost {
    val registry = QuickRegistry()
    private var loaded = false

    @Synchronized
    fun load(context: Context) {
        if (loaded) {
            registry.enabled = Settings(context).quickActions
            return
        }
        val settings = Settings(context)
        registry.enabled = settings.quickActions
        registry.replace(
            try {
                QuickRegistry.fromJson(JSONArray(settings.quickPhrasesJson))
            } catch (e: JSONException) {
                emptyList()
            },
        )
        loaded = true
    }

    @Synchronized
    fun persist(context: Context) {
        Settings(context).quickPhrasesJson = registry.toJson().toString()
        Settings(context).quickActions = registry.enabled
    }

    @Synchronized
    fun forget(context: Context) {
        registry.clear()
        persist(context)
    }

    override fun enabled() = registry.enabled
    override fun phrases() = registry.phrases()

    override fun put(phrase: QuickPhrase): String? = registry.put(phrase)

    override fun remove(phrase: String) = registry.remove(phrase)

    @Synchronized
    fun putAndSave(context: Context, phrase: QuickPhrase): String? {
        load(context)
        val error = registry.put(phrase)
        if (error == null) persist(context)
        return error
    }

    @Synchronized
    fun removeAndSave(context: Context, phrase: String): Boolean {
        load(context)
        val removed = registry.remove(phrase)
        if (removed) persist(context)
        return removed
    }
}
