package com.eayd.arkive.ai

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import org.json.JSONObject
import java.io.Closeable
import java.nio.FloatBuffer
import java.nio.LongBuffer

/**
 * Telefonda çalışan doğal Türkçe ses: EMA Lightning (Canberk Aslan, Apache-2.0; 8,6M parametre, 48 kHz).
 *
 * Model üç ONNX dosyası olarak uygulamanın içindedir (assets/ema): text (harfler -> özellikler ve harf süreleri),
 * sound (özellikler + kare planı + gürültü -> ses gizil vektörleri, 4 adım) ve decoder (gizil vektörler -> ses).
 * Metin telefondan çıkmaz. Dosyalar bilgisayarda bir kez ema_onnx_aktar.py ile üretilir.
 *
 * Verilen metin önceden [SpeechReading] ile okunuşuna çevrilmiş olmalıdır.
 */
class EmaTts private constructor(
    private val env: OrtEnvironment,
    private val text: OrtSession,
    private val sound: OrtSession,
    private val decoder: OrtSession,
    vocab: List<String>,
    private val steps: Int,
    private val latentDim: Int,
    val sampleRate: Int,
) : Closeable {

    private val vocabSet = vocab.toSet()
    private val stoi: Map<Char, Int> =
        vocab.withIndex().filter { it.value.length == 1 }.associate { it.value[0] to it.index }

    /** Metni seslendirir; 48 kHz, -1..1 aralığında örnekler. Aynı metin ve tohum aynı sesi verir. */
    @Synchronized
    fun synthesize(spoken: String, seed: Long): FloatArray {
        val pieces = EmaText.chunk(EmaText.alphabet(spoken, vocabSet))
        val parts = mutableListOf<FloatArray>()
        pieces.forEachIndexed { i, piece ->
            parts += piece(piece.text, seed * 1_000_003 + i)
            if (piece.pause > 0f) parts += FloatArray(EmaText.pauseSamples(piece.pause, sampleRate))
        }
        val out = FloatArray(parts.sumOf { it.size })
        var at = 0
        for (part in parts) {
            part.copyInto(out, at)
            at += part.size
        }
        return out
    }

    private fun piece(piece: String, seed: Long): FloatArray {
        val letters = EmaText.letters(piece, stoi)
        val l = letters.size.toLong()
        val inputs = mutableListOf<OnnxTensor>()
        fun longs(values: LongArray, vararg shape: Long) =
            OnnxTensor.createTensor(env, LongBuffer.wrap(values), shape).also { inputs += it }
        fun floats(values: FloatArray, vararg shape: Long) =
            OnnxTensor.createTensor(env, FloatBuffer.wrap(values), shape).also { inputs += it }
        fun trues(n: Int) = OnnxTensor.createTensor(env, arrayOf(BooleanArray(n) { true })).also { inputs += it }
        try {
            val ids = longs(letters.ids, 1, l)
            val mask = trues(letters.size)
            text.run(mapOf("ids" to ids, "mask" to mask)).use { textOut ->
                val h = textOut.get("h").get() as OnnxTensor
                val durTensor = textOut.get("dur").get() as OnnxTensor
                val timeline = EmaText.timeline(durTensor.floatBuffer.toArray(), letters.cw)
                val t = timeline.frames
                val soundIn = mapOf(
                    "h" to h,
                    "dur" to durTensor,
                    "mask" to mask,
                    "cw" to longs(letters.cw, 1, l),
                    "wstart" to longs(letters.wstart, 1, l),
                    "fw" to longs(timeline.fw, 1, t.toLong()),
                    "fp" to floats(timeline.fp, 1, t.toLong()),
                    "fmask" to trues(t),
                    "noise" to floats(EmaText.noise(seed, steps * t * latentDim), 1, steps.toLong(), t.toLong(),
                        latentDim.toLong()),
                )
                sound.run(soundIn).use { soundOut ->
                    val latents = (soundOut.get(0) as OnnxTensor).floatBuffer.toArray()
                    // [1, T, D] -> [1, D, T]
                    val z = FloatArray(latentDim * t)
                    for (frame in 0 until t) {
                        for (d in 0 until latentDim) z[d * t + frame] = latents[frame * latentDim + d]
                    }
                    val zTensor = floats(z, 1, latentDim.toLong(), t.toLong())
                    decoder.run(mapOf("z" to zTensor)).use { out ->
                        return (out.get(0) as OnnxTensor).floatBuffer.toArray()
                    }
                }
            }
        } finally {
            inputs.forEach { it.close() }
        }
    }

    override fun close() {
        text.close()
        sound.close()
        decoder.close()
    }

    companion object {
        const val FOLDER = "ema"
        private val FILES = listOf("text.onnx", "sound.onnx", "decoder.onnx", "ema.json")

        @Volatile
        private var instance: EmaTts? = null

        /** Model dosyaları uygulamaya eklenmiş mi (assets/ema). */
        fun isInstalled(context: Context): Boolean = runCatching {
            val files = context.assets.list(FOLDER).orEmpty().toSet()
            FILES.all { it in files }
        }.getOrDefault(false)

        /** Modeli ilk çağrıda yükler (yaklaşık 34 MB, bir saniye kadar); arka plan iş parçacığında çağrılmalı. */
        fun get(context: Context): EmaTts {
            instance?.let { return it }
            return synchronized(this) {
                instance ?: load(context.applicationContext).also { instance = it }
            }
        }

        private fun load(context: Context): EmaTts {
            fun bytes(name: String) = context.assets.open("$FOLDER/$name").use { it.readBytes() }
            val config = JSONObject(String(bytes("ema.json"), Charsets.UTF_8))
            val vocabJson = config.getJSONArray("vocab")
            val vocab = List(vocabJson.length()) { vocabJson.getString(it) }
            val env = OrtEnvironment.getEnvironment()
            val options = OrtSession.SessionOptions().apply {
                setIntraOpNumThreads(Runtime.getRuntime().availableProcessors().coerceIn(1, 4))
                setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
            }
            return EmaTts(
                env = env,
                text = env.createSession(bytes("text.onnx"), options),
                sound = env.createSession(bytes("sound.onnx"), options),
                decoder = env.createSession(bytes("decoder.onnx"), options),
                vocab = vocab,
                steps = config.getInt("steps"),
                latentDim = config.getInt("latent_dim"),
                sampleRate = config.optInt("sample_rate", 48_000),
            )
        }

        private fun FloatBuffer.toArray(): FloatArray {
            rewind()
            return FloatArray(remaining()).also { get(it) }
        }
    }
}
