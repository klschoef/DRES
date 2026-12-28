package dev.dres.utilities.extensions

import dev.dres.api.rest.AccessManager
import dev.dres.api.rest.types.status.ErrorStatus
import dev.dres.api.rest.types.status.ErrorStatusException
import dev.dres.api.rest.types.users.ApiRole
import dev.dres.api.rest.util.ByteRange
import dev.dres.api.rest.util.MimeTypeHelper
import dev.dres.data.model.admin.UserId
import dev.dres.data.model.run.interfaces.EvaluationId
import dev.dres.run.RunExecutor
import dev.dres.run.RunManager
import dev.dres.run.RunManagerStatus
import io.javalin.http.Context
import io.javalin.http.Header
import io.javalin.http.HttpStatus
import kotlinx.dnq.query.filter
import kotlinx.dnq.query.flatMapDistinct
import kotlinx.dnq.query.isNotEmpty
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import kotlin.random.Random

fun Context.errorResponse(status: Int, errorMessage: String) {
    this.status(status)
    this.json(ErrorStatus(errorMessage))
}

fun Context.errorResponse(error: ErrorStatusException) {
    this.status(error.statusCode)
    this.json(error.errorStatus)
}

/** Size of the buffer that is used to copy a file to a response. */
private const val STREAM_BUFFER_SIZE = 64 * 1024

fun Context.streamFile(file: File) = this.streamFile(file.toPath())

/**
 * Sends the given file, or the part of it the request asks for with a `Range` header, so that media players can
 * seek in it.
 *
 * A request for everything from a position onwards ("bytes=N-", which is what browsers send for a video) is
 * answered with the rest of the file. A player reads as much of it as it wants to buffer and then pauses or closes
 * the connection. (Javalin's own implementation answers such a request with 128 kB only; a player then needs one
 * request per 128 kB, about ten per second for a video in full HD, and cannot load faster than that. It also takes
 * the size of the file from [java.io.InputStream.available], which is wrong for files of 2 GB or more, and it never
 * returns from a request that starts beyond the end of the file.)
 *
 * @param path The [Path] to the file.
 */
fun Context.streamFile(path: Path) {
    if (!Files.isRegularFile(path)) {
        this.errorResponse(404, "File '${path.fileName}' not found!")
        return
    }
    val size = Files.size(path)
    this.header(Header.ACCEPT_RANGES, "bytes")
    val range = try {
        ByteRange.resolve(this.header(Header.RANGE), size)
    } catch (e: ByteRange.UnsatisfiableException) {
        this.header(Header.CONTENT_RANGE, "bytes */$size")
        this.errorResponse(416, "The requested range is outside of the file.")
        return
    }
    val from = range?.from ?: 0L
    val length = range?.length ?: size
    this.contentType(MimeTypeHelper.mimeType(path.toFile()))
    this.header(Header.CONTENT_LENGTH, length.toString())
    if (range != null) {
        this.status(HttpStatus.PARTIAL_CONTENT)
        this.header(Header.CONTENT_RANGE, "bytes ${range.from}-${range.to}/$size")
    }
    if (this.req().method.equals("HEAD", ignoreCase = true)) {
        return /* Only the headers are asked for. */
    }

    /* The file is copied by a separate thread, so that a slow or paused client does not occupy a server thread. */
    val output = this.res().outputStream
    this.async {
        try {
            FileChannel.open(path, StandardOpenOption.READ).use { channel ->
                channel.position(from)
                val buffer = ByteBuffer.allocate(STREAM_BUFFER_SIZE)
                var left = length
                while (left > 0) {
                    buffer.clear()
                    if (left < buffer.capacity()) {
                        buffer.limit(left.toInt())
                    }
                    val read = channel.read(buffer)
                    if (read <= 0) break /* The file has become shorter in the meantime. */
                    output.write(buffer.array(), 0, read)
                    left -= read
                }
            }
        } catch (e: IOException) {
            /* The client has stopped reading, e.g., a video player that seeks, pauses or is closed. Nothing to do. */
        }
    }
}

fun Context.sendFile(path: Path) {
    if (!Files.exists(path)){
        this.errorResponse(404, "File $path not found!")
        return
    }
    val mimeType = MimeTypeHelper.mimeType(path.toFile())
    this.contentType(mimeType)
    this.result(Files.newInputStream(path, StandardOpenOption.READ))
}

fun Context.sendFile(file: File) {
    if (!file.exists()){
        this.errorResponse(404, "'${file.name}' not found")
        return
    }
    val mimeType = MimeTypeHelper.mimeType(file)
    this.contentType(mimeType)
    this.result(file.inputStream())
}

fun Context.sessionToken(): String? = this.attribute<String>("session")

/** Cryptographically secure source of randomness for session tokens. */
private val SESSION_TOKEN_RANDOM = java.security.SecureRandom()

/**
 * Creates a new, unpredictable session token for this [Context]. A token presented by the client is never
 * adopted (session fixation); the session that belonged to it is terminated.
 */
fun Context.createSessionToken(): String {
    this.attribute<String>("session")?.let { AccessManager.deregisterUserSession(it) }
    val pool = AccessManager.SESSION_TOKEN_CHAR_POOL
    val id = String(CharArray(AccessManager.SESSION_TOKEN_LENGTH) { pool[SESSION_TOKEN_RANDOM.nextInt(pool.size)] })
    this.attribute("session", id)
    return id
}

fun Context.userId(): UserId = AccessManager.userIdForSession(this.sessionToken())
    ?: throw ErrorStatusException(401, "No user registered for session ${this.sessionToken()}.", this)

/**
 * Returns the [EvaluationId] associated with the current [Context]
 *
 * @return [EvaluationId]
 */
fun Context.evaluationId(): EvaluationId = this.pathParamMap()["evaluationId"] ?: throw ErrorStatusException(400, "Parameter 'evaluationId' is missing!'", this)


/**
 * Returns the active [RunManager] the used defined in the current [Context] can access.
 *
 * @return [RunManager]
 */
fun Context.activeManagerForUser(): RunManager {
    val userId = this.userId()
    val managers = AccessManager.getRunManagerForUser(userId).filter {
        it.status != RunManagerStatus.CREATED && it.status != RunManagerStatus.TERMINATED
    }
    if (managers.isEmpty()) throw ErrorStatusException(404, "There is currently no eligible evaluation with an active task.", this)
    if (managers.size > 1) throw ErrorStatusException(409, "More than one possible evaluation found: ${managers.joinToString { it.template.name }}", this)
    return managers.first()
}

/**
 * Returns the active [RunManager] the [EvaluationId] defined in the current [Context].
 *
 * @return [RunManager]
 */
inline fun <reified T: RunManager> Context.eligibleManagerForId(): T {
    val userId = this.userId()
    val evaluationId = this.evaluationId()
    val manager = RunExecutor.managerForId(evaluationId) as? T ?: throw ErrorStatusException(404, "Evaluation $evaluationId not found.", this)
    return if (this.isJudge() && manager.template.judges.contains(userId)) {
        manager
    } else if (this.isViewer() && manager.template.viewers.contains(userId)) {
        manager
    } else if (this.isParticipant() && manager.template.hasParticipant(userId)) {
        manager
    } else if (this.isAdmin()) {
        manager
    } else {
        throw ErrorStatusException(401, "Current user is not allowed to access evaluation $evaluationId as participant.", this)
    }
}

/**
 * Checks uf user associated with current [Context] has [ApiRole.PARTICIPANT].
 *
 * @return True if current user has [ApiRole.PARTICIPANT]
 */
fun Context.isAdmin(): Boolean {
    val roles = AccessManager.rolesOfSession(this.sessionToken())
    return roles.contains(ApiRole.ADMIN)
}

/**
 * Checks uf user associated with current [Context] has [ApiRole.PARTICIPANT].
 *
 * @return True if current user has [ApiRole.PARTICIPANT]
 */
fun Context.isParticipant(): Boolean {
    val roles = AccessManager.rolesOfSession(this.sessionToken())
    return roles.contains(ApiRole.PARTICIPANT) && !roles.contains(ApiRole.ADMIN)
}

/**
 * Checks uf user associated with current [Context] has [ApiRole.JUDGE].
 *
 * @return True if current user has [ApiRole.JUDGE]
 */
fun Context.isJudge(): Boolean {
    val roles = AccessManager.rolesOfSession(this.sessionToken())
    return roles.contains(ApiRole.JUDGE) && !roles.contains(ApiRole.ADMIN)
}

/**
 * Checks if user associated with current [Context] has [ApiRole.VIEWER].
 *
 * @return True if current user has [ApiRole.VIEWER]
 */
fun Context.isViewer(): Boolean {
    val roles = AccessManager.rolesOfSession(this.sessionToken())
    return roles.contains(ApiRole.VIEWER) && !roles.contains(ApiRole.ADMIN)
}

/**
 * Returns the remote IP address of a context, taking forwarding headers into account
 */
fun Context.realIP(): String = this.header("X-Forwarded-For") ?: this.ip()
