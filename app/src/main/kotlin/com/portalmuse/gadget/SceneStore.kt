package com.portalmuse.gadget

import android.content.Context
import android.media.MediaMetadataRetriever
import android.util.Log
import com.portalmuse.core.SceneCatalog
import com.portalmuse.core.SceneLogic
import com.portalmuse.core.SceneQuality
import com.portalmuse.core.SceneSave
import com.portalmuse.core.SceneState
import java.io.File
import java.io.IOException
import java.util.concurrent.CopyOnWriteArraySet

private const val TAG = "PortalMuse"
private const val DAY = "day.mp4"
private const val NIGHT = "night.mp4"

/** Saved room videos, in the app's private storage. */
object SceneStore {
    private val listeners = CopyOnWriteArraySet<() -> Unit>()

    fun observe(listener: () -> Unit) {
        listeners.add(listener)
    }

    fun remove(listener: () -> Unit) {
        listeners.remove(listener)
    }

    private fun directory(context: Context) = File(context.applicationContext.filesDir, "scene")
    private fun actions(context: Context) = File(directory(context), "actions")

    @Synchronized
    fun catalog(context: Context): SceneCatalog {
        val directory = directory(context)
        val clips = actions(context).listFiles()
            ?.filter { it.isFile && it.extension == "mp4" }
            ?.map { it.nameWithoutExtension }
            ?.toSet()
            .orEmpty()
        return SceneCatalog(File(directory, DAY).isFile, File(directory, NIGHT).isFile, clips)
    }

    fun ready(context: Context, settings: Settings) =
        settings.animatedRoom && settings.screenAllowed && catalog(context).configured

    /** The file to play for [state], or `null` if the room is empty. */
    @Synchronized
    fun clip(context: Context, state: SceneState, night: Boolean): File? {
        val key = SceneLogic.resolve(catalog(context), state, night) ?: return null
        return fileFor(context, key)?.takeIf { it.isFile }
    }

    @Synchronized
    fun action(context: Context, name: String, night: Boolean): File? {
        val picked = SceneLogic.pickClip(catalog(context).clips, name, night) ?: return null
        return File(actions(context), "$picked.mp4").takeIf { it.isFile }
    }

    @Synchronized
    fun saveScene(context: Context, source: File, night: Boolean, quality: SceneQuality): SceneSave? {
        val dest = File(directory(context).also { it.mkdirs() }, if (night) NIGHT else DAY)
        return save(source, dest, quality)
    }

    @Synchronized
    fun saveAction(context: Context, name: String, source: File, quality: SceneQuality): SceneSave? {
        val dest = File(actions(context).also { it.mkdirs() }, "$name.mp4")
        return save(source, dest, quality)
    }

    @Synchronized
    fun clearScene(context: Context, which: String) {
        val directory = directory(context)
        if (which != "night") File(directory, DAY).delete()
        if (which != "day") File(directory, NIGHT).delete()
        notifyChanged()
    }

    @Synchronized
    fun removeAction(context: Context, name: String): Boolean {
        val gone = File(actions(context), "$name.mp4").delete()
        if (gone) notifyChanged()
        return gone
    }

    @Synchronized
    fun clear(context: Context) {
        directory(context).deleteRecursively()
        notifyChanged()
    }

    fun seconds(file: File): Double {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(file.path)
            val ms = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            Math.round(ms / 100.0) / 10.0
        } catch (e: RuntimeException) {
            0.0
        } finally {
            retriever.release()
        }
    }

    private fun fileFor(context: Context, key: String): File? = when {
        key == "scene:day" -> File(directory(context), DAY)
        key == "scene:night" -> File(directory(context), NIGHT)
        key.startsWith("clip:") -> File(actions(context), "${key.removePrefix("clip:")}.mp4")
        else -> null
    }

    private fun save(source: File, dest: File, quality: SceneQuality): SceneSave? {
        val info = inspect(source, quality) ?: return null
        return try {
            dest.parentFile?.mkdirs()
            val tmp = File(dest.path + ".new")
            source.copyTo(tmp, overwrite = true)
            dest.delete()
            if (!tmp.renameTo(dest)) throw IOException("not renamed")
            notifyChanged()
            info.copy(bytes = dest.length().toInt())
        } catch (e: IOException) {
            Log.w(TAG, "scene: saving failed (${e.javaClass.simpleName})")
            null
        }
    }

    private fun inspect(file: File, quality: SceneQuality): SceneSave? {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(file.path)
            val width = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull()
            val height = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull()
            if (width == null || height == null || !SceneLogic.sizeOk(width, height, quality)) {
                Log.w(TAG, "scene: unexpected video size")
                null
            } else {
                SceneSave(width, height, file.length().toInt())
            }
        } catch (e: RuntimeException) {
            Log.w(TAG, "scene: unreadable video (${e.javaClass.simpleName})")
            null
        } finally {
            retriever.release()
        }
    }

    private fun notifyChanged() {
        listeners.forEach { it() }
    }
}
