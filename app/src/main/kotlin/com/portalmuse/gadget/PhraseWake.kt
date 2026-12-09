package com.portalmuse.gadget

import android.content.Context
import android.util.Log
import com.portalmuse.core.PhraseSpotter
import com.portalmuse.core.SpeechRecognizer
import com.portalmuse.core.WakePhrase
import org.vosk.Model
import org.vosk.Recognizer
import java.io.File
import java.io.IOException

private const val TAG = "PortalMuse"
private const val ASSETS = "wake-model"
/** Written by tools/prepare-wake-phrase.sh: a new model is unpacked again. */
private const val NAME = "portal-model-name"
/** The model file that also holds its words, in the small models that have it. */
private const val WORDS = "graph/Gr.fst"

/**
 * A wake phrase chosen by the owner, recognized on the device with Vosk, with no training. Only built in when a
 * speech model was downloaded before the build (tools/prepare-wake-phrase.sh).
 */
object PhraseWake {
    /** Kept loaded: listening stops and starts again each time a panel opens. */
    private var model: Model? = null

    fun available(context: Context) = context.assets.list(ASSETS)?.isNotEmpty() == true

    /** The language of the unpacked model, or French when the name cannot be read. */
    fun modelLanguage(context: Context): String = try {
        WakePhrase.language(name(context))
    } catch (e: IOException) {
        "fr"
    }

    /**
     * A recognizer limited to [grammar]. Blocking the first time the model is unpacked.
     * `null` if the model is not in this build or the library cannot load. The caller closes it.
     */
    fun recognizer(context: Context, grammar: String): SpeechRecognizer? = try {
        Vosk(Recognizer(load(context), 16_000f, grammar).apply { setWords(true) })
    } catch (e: IOException) {
        Log.e(TAG, "wake phrase: ${e.javaClass.simpleName}")
        null
    } catch (e: UnsatisfiedLinkError) {
        Log.e(TAG, "wake phrase: library missing")
        null
    }

    /** Blocking, a few seconds the first time; `null` if it cannot work here. */
    fun detector(context: Context, phrase: String): WakeDetector? = try {
        val model = load(context)
        val grammar = WakePhrase.grammar(phrase, WakePhrase.language(name(context)))
        // setWords(true) supplies the per-word confidences the wake gate requires. Partials are not trusted.
        // The trained "Hey Muse" detector stays in WakeWordEngine.
        Detector(PhraseSpotter(phrase, onDecision = { Trace.info(WakePhrase.logLine(it)) }) {
            Vosk(Recognizer(model, 16_000f, grammar).apply { setWords(true) })
        })
    } catch (e: IOException) {
        Log.e(TAG, "wake phrase: ${e.javaClass.simpleName}")
        null
    } catch (e: UnsatisfiedLinkError) {
        Log.e(TAG, "wake phrase: library missing")
        null
    }

    /** Blocking. The words of [phrase] the model cannot recognize; none if the model cannot tell. */
    @Throws(IOException::class)
    fun unknownWords(context: Context, phrase: String): List<String> {
        val file = WORDS.substringAfterLast('/')
        if (file !in context.assets.list("$ASSETS/${WORDS.substringBeforeLast('/')}").orEmpty()) return emptyList()
        return WakePhrase.unknownWords(context.assets.open("$ASSETS/$WORDS").use { it.readBytes() }, phrase)
    }

    @Synchronized
    private fun load(context: Context): Model = model ?: Model(unpack(context).path).also { model = it }

    /** The recognizer reads files: the model is copied out of the app once. */
    private fun unpack(context: Context): File {
        val target = File(context.filesDir, "wake")
        val done = File(target, "version")
        val model = File(target, ASSETS)
        val version = name(context)
        if (done.exists() && done.readText() == version) return model
        target.deleteRecursively()
        copy(context, ASSETS, model)
        done.writeText(version)
        return model
    }

    @Throws(IOException::class)
    private fun name(context: Context) =
        context.assets.open("$ASSETS/$NAME").use { it.readBytes() }.decodeToString().trim()

    private fun copy(context: Context, path: String, into: File) {
        val children = context.assets.list(path).orEmpty()
        if (children.isEmpty()) {
            context.assets.open(path).use { source -> into.outputStream().use { source.copyTo(it) } }
            return
        }
        if (!into.mkdirs() && !into.isDirectory) throw IOException("cannot create a directory")
        for (child in children) copy(context, "$path/$child", File(into, child))
    }

    private class Detector(private val spotter: PhraseSpotter) : WakeDetector {
        override val healthy = true
        override var tailSamples = 0
            private set

        override fun feed(samples: ShortArray, count: Int): Boolean {
            tailSamples = spotter.feed(samples, count) ?: return false
            return true
        }

        override fun close() = spotter.close()
    }

    private class Vosk(private val recognizer: Recognizer) : SpeechRecognizer {
        override fun accept(samples: ShortArray, count: Int) = recognizer.acceptWaveForm(samples, count)
        override fun result(): String = recognizer.result
        override fun partial(): String = recognizer.partialResult
        override fun finalResult(): String = recognizer.finalResult
        override fun close() = recognizer.close()
    }
}
