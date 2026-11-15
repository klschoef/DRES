package dev.dres.run

import dev.dres.data.model.admin.UserId
import dev.dres.data.model.run.interfaces.EvaluationId
import java.util.concurrent.ConcurrentHashMap

/**
 * Keeps track of the one viewer (browser tab) each user may have open per evaluation.
 *
 * A viewer identifies itself with a random ID it sends along with its state polls (see [HEADER]). The viewer that
 * was opened last is the active one: a viewer ID that has not been seen before takes over, and the viewer it replaces
 * is refused from then on. Requests that do not carry a viewer ID (e.g., from retrieval tools) are not affected.
 *
 * The registry is kept in memory only. After a restart of DRES, the viewers that are still open claim their place anew.
 *
 * @author DRES Dev Team
 * @version 1.0.0
 */
object ViewerRegistry {

    /** Name of the HTTP header a viewer uses to identify itself. */
    const val HEADER = "X-Viewer-Id"

    /** Maximum accepted length of a viewer ID. */
    private const val MAX_ID_LENGTH = 64

    /** Number of replaced viewer IDs that are remembered per user and evaluation. */
    private const val MAX_REPLACED = 32

    private class Entry(var active: String) {
        /** IDs of viewers that have been replaced, oldest first. */
        val replaced = LinkedHashSet<String>()
    }

    private val entries = ConcurrentHashMap<Pair<EvaluationId, UserId>, Entry>()

    /**
     * Registers the given viewer for the given user and evaluation.
     *
     * @param evaluationId The [EvaluationId] of the evaluation that is viewed.
     * @param userId The [UserId] of the user the viewer belongs to.
     * @param viewerId The ID the viewer identifies itself with.
     * @return True, if the viewer is the active viewer of the user; false if it has been replaced by a newer one.
     */
    fun claim(evaluationId: EvaluationId, userId: UserId, viewerId: String): Boolean {
        val id = viewerId.take(MAX_ID_LENGTH)
        var active = true
        this.entries.compute(evaluationId to userId) { _, entry ->
            when {
                entry == null -> Entry(id)
                entry.active == id -> entry
                id in entry.replaced -> {
                    active = false
                    entry
                }
                else -> {
                    /* A viewer that has not been seen before takes over. */
                    entry.replaced.add(entry.active)
                    if (entry.replaced.size > MAX_REPLACED) {
                        entry.replaced.remove(entry.replaced.first())
                    }
                    entry.active = id
                    entry
                }
            }
        }
        return active
    }

    /**
     * Forgets all viewers of the given evaluation.
     *
     * @param evaluationId The [EvaluationId] of the evaluation.
     */
    fun clear(evaluationId: EvaluationId) {
        this.entries.keys.removeIf { it.first == evaluationId }
    }
}
