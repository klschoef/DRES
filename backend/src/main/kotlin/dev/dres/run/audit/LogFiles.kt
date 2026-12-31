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
}
