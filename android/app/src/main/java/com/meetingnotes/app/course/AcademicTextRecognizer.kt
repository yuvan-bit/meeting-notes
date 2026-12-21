package com.meetingnotes.app.course

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.io.Closeable
import java.nio.FloatBuffer
import kotlin.math.roundToInt

/** PP-OCRv4 mobile recognition. Characters are stored in the model, including punctuation. */
internal class AcademicTextRecognizer(model: ByteArray, dictionary: String) : Closeable {
    private val environment = OrtEnvironment.getEnvironment()
    private val session = OrtSession.SessionOptions().use { options ->
        options.setIntraOpNumThreads(2)
        options.setInterOpNumThreads(1)
        environment.createSession(model, options)
    }
    private val input = session.inputNames.single()
    private val alphabet = listOf("") + dictionary.lines() + " "

    data class Recognition(val text: String, val confidence: Double)

    fun read(image: CourseImage, left: Int, top: Int, right: Int, bottom: Int): String =
        readWithConfidence(image, left, top, right, bottom).text

    fun readWithConfidence(image: CourseImage, left: Int, top: Int, right: Int, bottom: Int): Recognition {
        val h = bottom - top
        val w = right - left
        if (w <= 0 || h <= 0) return Recognition("", 0.0)
        val width = (48.0 * w / h).roundToInt().coerceIn(1, 1280)
        val stride = maxOf(160, width)
        val size = stride * 48
        val data = FloatArray(3 * size)
        // Half-pixel bilinear sampling. Input is BGR with zero padding, normalized to [-1, 1].
        for (y in 0 until 48) {
            val sy = ((y + .5f) * h / 48 - .5f).coerceIn(0f, h - 1f)
            val y0 = top + sy.toInt()
            val y1 = minOf(y0 + 1, bottom - 1)
            val fy = sy - sy.toInt()
            for (x in 0 until width) {
                val sx = ((x + .5f) * w / width - .5f).coerceIn(0f, w - 1f)
                val x0 = left + sx.toInt()
                val x1 = minOf(x0 + 1, right - 1)
                val fx = sx - sx.toInt()
                for (c in 0..2) {
                    val a = image.sample(x0, y0, c) * (1 - fx) + image.sample(x1, y0, c) * fx
                    val b = image.sample(x0, y1, c) * (1 - fx) + image.sample(x1, y1, c) * fx
                    data[c * size + y * stride + x] = (a * (1 - fy) + b * fy) / 127.5f - 1f
                }
            }
        }
        OnnxTensor.createTensor(environment, FloatBuffer.wrap(data), longArrayOf(1, 3, 48, stride.toLong())).use { tensor ->
            session.run(mapOf(input to tensor)).use { result ->
                val out = result[0] as OnnxTensor
                val scores = out.floatBuffer
                val count = out.info.shape.last().toInt()
                check(alphabet.size == count) { "alphabet=${alphabet.size}, output=$count" }
                var previous = 0
                var sum = 0.0
                var letters = 0
                val text = buildString {
                    while (scores.hasRemaining()) {
                        var best = 0
                        var confidence = scores.get()
                        for (index in 1 until count) {
                            val score = scores.get()
                            if (score > confidence) { best = index; confidence = score }
                        }
                        if (best != previous && best != 0) {
                            append(alphabet[best])
                            sum += confidence.toDouble().coerceIn(0.0, 1.0)
                            letters++
                        }
                        previous = best
                    }
                }
                return Recognition(text, if (letters == 0) 0.0 else sum / letters)
            }
        }
    }

    override fun close() = session.close()
}
