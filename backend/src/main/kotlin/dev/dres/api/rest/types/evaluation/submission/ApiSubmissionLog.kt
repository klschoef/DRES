package dev.dres.api.rest.types.evaluation.submission

import kotlinx.serialization.Serializable

/**
 * What has become of an attempt to submit.
 *
 * @version 1.0.0
 */
enum class ApiSubmissionLogOutcome {
    /** The submission was taken and is part of its task. Its verdict is stated with the entry. */
    ACCEPTED,

    /** The submission was not taken; the entry says why. */
    REJECTED
}

/**
 * An answer of a submission as the client has sent it.
 *
 * @param item The name of the media item.
 * @param collection The name of the media collection, if the client has stated it.
 * @param start For a segment: its start in milliseconds.
 * @param end For a segment: its end in milliseconds.
 * @param text The text of the answer (shortened, if it was very long).
 *
 * @version 1.0.0
 */
@Serializable
data class ApiSubmissionLogAnswer(
    val item: String? = null,
    val collection: String? = null,
    val start: Long? = null,
    val end: Long? = null,
    val text: String? = null
)

/**
 * An attempt to submit, as the administrators see it in the submission log. The session of the request is never part
 * of it.
 *
 * @param id The number of the entry; later entries have larger numbers.
 * @param timestamp When the server received the attempt (milliseconds).
 * @param outcome Whether the submission was taken.
 * @param address The address of the computer the attempt came from, as the server sees it.
 * @param evaluationId The ID of the evaluation the attempt was for, as the request stated it.
 * @param evaluation The name of that evaluation, if it exists.
 * @param taskId The ID of the task (run) the submission belongs to; for an attempt that was rejected, the task that
 * was the current one for the user at that moment, if there was one.
 * @param task The name of that task.
 * @param user The name of the user who has submitted; missing, if nobody was logged in.
 * @param team The name of the team the user belongs to in the evaluation.
 * @param answers What was submitted, as the client has sent it. Empty, if it could not be read.
 * @param moreAnswers The number of answers that were left out, if there were very many.
 * @param verdict For a submission that was taken: its verdict at that moment, which is what the client was told.
 * @param verdictNow The verdict the submission has by now, if it has changed since (a judge has decided, or an
 * administrator has changed it).
 * @param verdictChanged When the verdict was changed last (milliseconds).
 * @param code For an attempt that was rejected: the HTTP status of the answer.
 * @param reason For an attempt that was rejected: why. For a submission that was taken: a remark, if there is one
 * (e.g., that it was ignored because the user already has a correct submission for the item).
 * @param submissionId The ID of the submission, if it was taken.
 * @param client What the client says it is (the header User-Agent, shortened).
 * @param repeats The number of attempts this entry stands for: the same attempt (same user and address, same content,
 * same reason) that is rejected again and again within a short time makes one entry.
 * @param last With several attempts: the time of the last one (milliseconds).
 *
 * @version 1.1.0
 */
@Serializable
data class ApiSubmissionLogEntry(
    val id: Long,
    val timestamp: Long,
    val outcome: ApiSubmissionLogOutcome,
    val address: String,
    val evaluationId: String? = null,
    val evaluation: String? = null,
    val taskId: String? = null,
    val task: String? = null,
    val user: String? = null,
    val team: String? = null,
    val answers: List<ApiSubmissionLogAnswer> = emptyList(),
    val moreAnswers: Int = 0,
    val verdict: ApiVerdictStatus? = null,
    val verdictNow: ApiVerdictStatus? = null,
    val verdictChanged: Long? = null,
    val code: Int? = null,
    val reason: String? = null,
    val submissionId: String? = null,
    val client: String? = null,
    val repeats: Int = 1,
    val last: Long? = null
)

/**
 * The submission log for the administrators.
 *
 * @param entries The attempts to submit that match the request, the latest first: the most recent ones or, if the
 * request asks for entries before a certain one, the most recent ones before that.
 * @param matching The number of entries the server keeps that match the request; [entries] may be fewer because of
 * the limit of the request.
 * @param total The number of entries the server keeps.
 * @param accepted The number of submissions that were taken among the entries the server keeps.
 * @param rejected The number of attempts that were rejected among the entries the server keeps (an entry that stands
 * for several attempts counts with all of them).
 * @param now The time of the server (milliseconds).
 * @param newer The number of matching entries that are more recent than [entries]: 0, unless the request asks for
 * entries before a certain one. [entries] are thus the matching entries number newer + 1 and following, counted from
 * the most recent.
 *
 * @version 1.1.0
 */
@Serializable
data class ApiSubmissionLog(
    val entries: List<ApiSubmissionLogEntry>,
    val matching: Int,
    val total: Int,
    val accepted: Int,
    val rejected: Int,
    val now: Long,
    val newer: Int
)
