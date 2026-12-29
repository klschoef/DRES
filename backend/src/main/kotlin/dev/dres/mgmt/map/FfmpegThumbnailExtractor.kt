package dev.dres.mgmt.map

import java.io.IOException
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.Path
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.random.Random

/** Makes the thumbnails for the map of a media collection. */
interface ThumbnailSource : AutoCloseable {
    /**
     * Writes the thumbnail of the given item to the given file, as a JPEG.
     *
     * @throws IOException If no picture can be read from the file of the item.
     */
    fun extract(item: MediaMapItem, target: Path)

    override fun close() {}
}

/**
 * Makes the thumbnail of a media item for the map of its collection with FFmpeg: of a video, a frame at a random
 * position; of an image, the image itself. The picture fills the cell; what does not fit its proportions is cut off
 * at the edges.
 *
 * Of a video, the key frame before the random position is taken. FFmpeg can then jump there and has to decode a
 * single frame, which takes a fraction of a second even for a long video in high resolution. (This needs the options
 * "-noaccurate_seek", so that FFmpeg does not decode on to the exact position, and "-copyts": without it, the key
 * frame gets a time before the start of the output and is dropped.)
 *
 * FFmpeg is started directly, once per thumbnail. (Started through the Jaffree library, as elsewhere in DRES, every
 * call takes about a tenth of a second longer, which adds up to three quarters of an hour for 27 000 videos.)
 *
 * @param ffmpeg The folder with the FFmpeg binary.
 * @param width Width of a thumbnail in pixels.
 * @param height Height of a thumbnail in pixels.
 * @param timeoutMs The time FFmpeg gets for one attempt, in milliseconds.
 * @param cancelled Asked while FFmpeg runs; FFmpeg is stopped soon after it returns true.
 * @param random The source of the random positions.
 */
class FfmpegThumbnailExtractor(
    ffmpeg: Path,
    private val width: Int = MediaMapLayout.CELL_WIDTH,
    private val height: Int = MediaMapLayout.CELL_HEIGHT,
    private val timeoutMs: Long = 30_000L,
    private val cancelled: () -> Boolean = { false },
    private val random: Random = Random.Default
) : ThumbnailSource {

    /** The FFmpeg binary (on Windows, the system adds the ending). */
    private val binary: String = ffmpeg.resolve("ffmpeg").toAbsolutePath().toString()

    override fun extract(item: MediaMapItem, target: Path) {
        if (!Files.isRegularFile(item.file)) throw IOException("The file does not exist.")
        if (item.video) {
            /* Somewhere in the middle 80 %: beginnings and endings are often black or show titles. */
            val duration = item.durationMs ?: 0L
            val position = if (duration > 0L) (duration * this.random.nextDouble(0.1, 0.9)).toLong() else 0L
            if (position > 0L) {
                run(item.file, position, target) ?: return
                if (this.cancelled()) throw IOException("Cancelled.")
            }
        }
        /* An image, or a video in which the position could not be reached (e.g., because it is shorter than recorded): the beginning. */
        val problem = run(item.file, null, target) ?: return
        throw IOException(if (problem.isEmpty()) "No picture could be read from the file." else "No picture could be read from the file: $problem")
    }

    /**
     * Runs FFmpeg once.
     *
     * @param positionMs The position in a video in milliseconds, or null for the beginning of the file.
     * @return Null if FFmpeg has written a picture; otherwise what it has reported (which may be nothing).
     */
    private fun run(input: Path, positionMs: Long?, target: Path): String? {
        Files.deleteIfExists(target)
        val log = target.resolveSibling("${target.fileName}.log")
        val command = ArrayList<String>()
        command += listOf(this.binary, "-hide_banner", "-loglevel", "error", "-nostdin")
        if (positionMs != null) command += "-copyts"
        command += listOf("-threads", "1")
        if (positionMs != null) command += listOf("-noaccurate_seek", "-ss", String.format(Locale.ROOT, "%.3f", positionMs / 1000.0))
        command += listOf(
            "-i", input.toAbsolutePath().toString(),
            "-frames:v", "1", "-an", "-sn",
            "-filter:v", "scale=${this.width}:${this.height}:force_original_aspect_ratio=increase,crop=${this.width}:${this.height}",
            "-q:v", "4", "-update", "1", "-y", target.toAbsolutePath().toString()
        )
        try {
            /* What FFmpeg reports goes to a file: a pipe that nobody reads would stop it once the pipe is full. */
            val process = ProcessBuilder(command).redirectErrorStream(true).redirectOutput(log.toFile()).start()
            try {
                val deadline = System.currentTimeMillis() + this.timeoutMs
                while (!process.waitFor(200, TimeUnit.MILLISECONDS)) {
                    if (this.cancelled()) {
                        return "Cancelled."
                    }
                    if (System.currentTimeMillis() > deadline) {
                        return "FFmpeg did not finish within ${this.timeoutMs / 1000} seconds."
                    }
                }
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                return "Interrupted."
            } finally {
                if (process.isAlive) {
                    process.descendants().forEach { it.destroyForcibly() }
                    process.destroyForcibly()
                    try {
                        process.waitFor(5, TimeUnit.SECONDS)
                    } catch (e: InterruptedException) {
                        Thread.currentThread().interrupt()
                    }
                }
            }
            if (process.exitValue() == 0 && Files.isRegularFile(target) && Files.size(target) > 0L) return null
            return lastLine(log)
        } finally {
            try {
                Files.deleteIfExists(log)
            } catch (e: IOException) {
                /* Overwritten by the next call. */
            }
        }
    }

    /** The last line of what FFmpeg has reported, shortened. */
    private fun lastLine(log: Path): String = try {
        RandomAccessFile(log.toFile(), "r").use { file ->
            val length = minOf(file.length(), 2048L).toInt()
            val bytes = ByteArray(length)
            file.seek(file.length() - length)
            file.readFully(bytes)
            String(bytes, Charsets.UTF_8).lines().map { it.trim() }.lastOrNull { it.isNotEmpty() }?.take(200) ?: ""
        }
    } catch (e: IOException) {
        ""
    }
}
