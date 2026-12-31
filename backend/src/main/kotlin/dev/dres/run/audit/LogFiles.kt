package dev.dres.run.audit

import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.Path

/** What the logs that are kept as files of lines have in common (login log, submission log, change log). */
object LogFiles {

    /**
     * True, if the file has content that does not end with a line break: its last line was cut off, e.g., because
     * the server was stopped while it was writing. Whoever appends to such a file starts a new line first, so that
     * the next entry is not lost with the one that was cut off.
     */
    fun endsWithoutLineBreak(file: Path): Boolean = try {
        if (!Files.isRegularFile(file) || Files.size(file) == 0L) {
            false
        } else {
            RandomAccessFile(file.toFile(), "r").use {
                it.seek(it.length() - 1)
                it.read() != '\n'.code
            }
        }
    } catch (e: Exception) {
        false
    }

    /**
     * One copy of each text for the many entries of a log that have it in common: the name of a user, an address, the
     * name of an evaluation or a task, what a client says it is. With tens of thousands of entries, this makes most of
     * the difference in memory between an entry with its own copy of every text and one that shares them.
     *
     * The texts that are remembered are limited to [max]; beyond that, everything is forgotten and it starts anew
     * (entries that exist keep their texts, new ones share again from then on).
     *
     * @param max The number of different texts that are remembered at most.
     */
    class Shared(private val max: Int = 50_000) {
        private val known = HashMap<String, String>()

        /** The copy of the given text that is shared; null for null. */
        @Synchronized
        fun of(text: String?): String? {
            if (text == null) return null
            val shared = this.known[text]
            if (shared != null) return shared
            if (this.known.size >= this.max) this.known.clear()
            this.known[text] = text
            return text
        }

        /** The number of different texts that are remembered at the moment. */
        @get:Synchronized
        val size: Int
            get() = this.known.size

        /** Forgets all texts. */
        @Synchronized
        fun clear() = this.known.clear()
    }
}
