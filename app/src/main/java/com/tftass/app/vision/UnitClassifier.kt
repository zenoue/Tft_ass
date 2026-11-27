package com.tftass.app.vision

import android.content.Context
import android.graphics.Bitmap
import org.tensorflow.lite.Interpreter
import java.io.File
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel

/**
 * Small on-device image classifier (TFLite / LiteRT) that names the unit standing in one slot crop.
 *
 * Model contract (produced by tools/train_classifier.py):
 *  - input  float32 [1, H, W, 3], RGB, raw 0..255 (the model rescales internally)
 *  - output float32 [1, N] probabilities, one per line of labels.txt
 *  - labels: "empty", unit names, optionally with a star suffix "_1" / "_2" / "_3".
 */
class UnitClassifier private constructor(private val interpreter: Interpreter, val labels: List<String>, val version: String) {
    private val inH: Int
    private val inW: Int
    private val input: ByteBuffer
    private val output: Array<FloatArray>

    init {
        val shape = interpreter.getInputTensor(0).shape() // [1, H, W, 3]
        inH = shape[1]; inW = shape[2]
        input = ByteBuffer.allocateDirect(4 * inH * inW * 3).order(ByteOrder.nativeOrder())
        val outN = interpreter.getOutputTensor(0).shape().last()
        require(outN == labels.size) { "model has $outN outputs but labels.txt has ${labels.size} lines" }
        output = arrayOf(FloatArray(outN))
    }

    data class Result(val label: String, val confidence: Float)

    @Synchronized
    fun classify(crop: Bitmap): Result {
        val scaled = Bitmap.createScaledBitmap(crop, inW, inH, true)
        val px = IntArray(inW * inH)
        scaled.getPixels(px, 0, inW, 0, 0, inW, inH)
        input.rewind()
        for (p in px) {
            input.putFloat(((p shr 16) and 0xFF).toFloat())
            input.putFloat(((p shr 8) and 0xFF).toFloat())
            input.putFloat((p and 0xFF).toFloat())
        }
        input.rewind()
        interpreter.run(input, output)
        val probs = output[0]
        var best = 0
        for (i in probs.indices) if (probs[i] > probs[best]) best = i
        return Result(labels[best], probs[best])
    }

    fun close() = interpreter.close()

    companion object {
        fun dir(ctx: Context) = File(ctx.filesDir, "models").apply { mkdirs() }
        fun modelFile(ctx: Context) = File(dir(ctx), "unit.tflite")
        fun labelsFile(ctx: Context) = File(dir(ctx), "labels.txt")
        fun versionFile(ctx: Context) = File(dir(ctx), "version.txt")

        /** Loads the installed model, or null if none is installed yet. */
        fun load(ctx: Context): UnitClassifier? {
            val m = modelFile(ctx); val l = labelsFile(ctx)
            if (!m.exists() || !l.exists()) return null
            val labels = l.readLines().map { it.trim() }.filter { it.isNotEmpty() }
            val buffer = FileInputStream(m).use { it.channel.map(FileChannel.MapMode.READ_ONLY, 0, it.channel.size()) }
            val opts = Interpreter.Options().setNumThreads(4)
            val version = versionFile(ctx).takeIf { it.exists() }?.readText()?.trim().orEmpty()
            return UnitClassifier(Interpreter(buffer, opts), labels, version)
        }
    }
}
