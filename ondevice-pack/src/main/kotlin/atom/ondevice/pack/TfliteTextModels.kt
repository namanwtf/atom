package atom.ondevice.pack

import atom.core.ondevice.TextModels
import atom.core.ondevice.TextModelsLoad
import atom.core.ondevice.TextShapes.DET_SIDE
import atom.core.ondevice.TextShapes.REC_HEIGHT
import atom.core.ondevice.TextShapes.REC_STEPS
import atom.core.ondevice.TextShapes.REC_WIDTH
import atom.core.ondevice.TextShapes.VOCABULARY
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.channels.FileChannel
import org.tensorflow.lite.DataType
import org.tensorflow.lite.Interpreter

/**
 * LiteRT (TFLite) implementation of [TextModels]: the PP-OCRv6 small detector (640 x 640) and the 640-wide
 * recognizer, on the CPU with XNNPack where the phone's runtime prepares them (plain CPU kernels otherwise), up to 4
 * threads. The model files are mapped from the app's private storage, not copied. Shapes are checked at load time.
 */
internal class TfliteTextModels private constructor(
    private val det: Interpreter,
    private val rec: Interpreter,
    override val info: String,
) : TextModels {

    private val detIn = direct(3 * DET_SIDE * DET_SIDE)
    private val detOut = direct(DET_SIDE * DET_SIDE)
    private val recIn = direct(3 * REC_HEIGHT * REC_WIDTH)
    private val recOut = direct(REC_STEPS * VOCABULARY)
    private val detInF: FloatBuffer = detIn.asFloatBuffer()
    private val detOutF: FloatBuffer = detOut.asFloatBuffer()
    private val recInF: FloatBuffer = recIn.asFloatBuffer()
    private val recOutF: FloatBuffer = recOut.asFloatBuffer()

    override fun detect(input: FloatArray, out: FloatArray) = run(det, detIn, detInF, input, detOut, detOutF, out)

    override fun recognize(input: FloatArray, out: FloatArray) = run(rec, recIn, recInF, input, recOut, recOutF, out)

    private fun run(
        interpreter: Interpreter,
        input: ByteBuffer, inputF: FloatBuffer, data: FloatArray,
        output: ByteBuffer, outputF: FloatBuffer, out: FloatArray,
    ) {
        inputF.clear()
        inputF.put(data, 0, inputF.capacity())
        input.rewind()
        output.rewind()
        interpreter.run(input, output)
        outputF.rewind()
        outputF.get(out, 0, out.size)
    }

    override fun close() {
        det.close()
        rec.close()
    }

    companion object {
        private val DET_INPUT = intArrayOf(1, 3, DET_SIDE, DET_SIDE)
        private val REC_INPUT = intArrayOf(1, 3, REC_HEIGHT, REC_WIDTH)

        fun load(detectorPath: String, recognizerPath: String): TextModelsLoad {
            val opened = mutableListOf<Interpreter>()
            return try {
                val notes = mutableListOf<String>()
                val det = open(File(detectorPath), notes).also(opened::add)
                val rec = open(File(recognizerPath), notes).also(opened::add)
                val error = check(det, "detector", DET_INPUT, DET_SIDE * DET_SIDE)
                    ?: check(rec, "recognizer", REC_INPUT, REC_STEPS * VOCABULARY)
                val info = "threads=$THREADS cores=${Runtime.getRuntime().availableProcessors()} " + notes.joinToString(" ")
                if (error != null) fail(opened, error) else TextModelsLoad.Ok(TfliteTextModels(det, rec, info))
            } catch (e: Throwable) {
                fail(opened, "Text-reading model failed to load: ${e.message ?: e.javaClass.simpleName}")
            }
        }

        private fun fail(opened: List<Interpreter>, reason: String): TextModelsLoad {
            opened.forEach { runCatching { it.close() } }
            return TextModelsLoad.Failed(reason)
        }

        /** Four threads, or fewer on a phone with fewer cores (more threads than cores only wait on each other). */
        private val THREADS = Runtime.getRuntime().availableProcessors().coerceIn(1, 4)

        private fun open(file: File, notes: MutableList<String>): Interpreter {
            val mapped = RandomAccessFile(file, "r").use { raf ->
                raf.channel.map(FileChannel.MapMode.READ_ONLY, 0, raf.length())
            }
            fun create(xnnpack: Boolean): Interpreter {
                val interpreter = Interpreter(mapped, Interpreter.Options().setNumThreads(THREADS).setUseXNNPACK(xnnpack))
                try {
                    interpreter.allocateTensors()
                } catch (e: Exception) {
                    interpreter.close()
                    throw e
                }
                return interpreter
            }
            return try {
                create(xnnpack = true).also { notes += "${file.nameWithoutExtension}=xnnpack" }
            } catch (e: Exception) {
                try {
                    create(xnnpack = false).also {
                        notes += "${file.nameWithoutExtension}=plain(${(e.message ?: e.javaClass.simpleName).take(120)})"
                    }
                } catch (plain: Exception) {
                    throw IllegalStateException("${file.name}: ${plain.message ?: plain.javaClass.simpleName}", plain)
                }
            }
        }

        private fun check(m: Interpreter, name: String, input: IntArray, outputs: Int): String? {
            val i = m.getInputTensor(0)
            val o = m.getOutputTensor(0)
            val ok = i.dataType() == DataType.FLOAT32 && i.shape().contentEquals(input) &&
                o.dataType() == DataType.FLOAT32 && o.numElements() == outputs
            return if (ok) {
                null
            } else {
                "The text-reading $name has ${i.dataType()} ${i.shape().contentToString()} -> " +
                    "${o.dataType()} ${o.shape().contentToString()}; expected ${input.contentToString()} -> $outputs values."
            }
        }

        private fun direct(floats: Int): ByteBuffer =
            ByteBuffer.allocateDirect(floats * 4).order(ByteOrder.nativeOrder())
    }
}
