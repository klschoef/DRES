package dev.dres.api.cli

import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.github.ajalt.clikt.core.CliktCommand
import com.github.ajalt.clikt.core.NoOpCliktCommand
import com.github.ajalt.clikt.core.subcommands
import com.github.ajalt.clikt.parameters.options.*
import com.github.ajalt.clikt.parameters.types.int
import com.jakewharton.picnic.table
import dev.dres.api.rest.AccessManager
import dev.dres.api.rest.types.users.ApiRole
import dev.dres.api.rest.types.users.ApiUser
import dev.dres.api.rest.types.users.ApiUserRequest
import dev.dres.data.model.admin.Password
import dev.dres.data.model.admin.DbRole
import dev.dres.data.model.admin.DbUser
import dev.dres.data.model.admin.DbUser.Companion.MIN_LENGTH_PASSWORD
import dev.dres.data.model.admin.DbUser.Companion.MIN_LENGTH_USERNAME
import dev.dres.data.model.admin.UserId
import dev.dres.mgmt.admin.LoginGuard
import dev.dres.mgmt.admin.UserManager
import jetbrains.exodus.database.TransientEntityStore
import java.nio.file.Files
import java.nio.file.Paths
import java.nio.file.StandardOpenOption
import java.util.*

/**
 * A collection of [CliktCommand]s for [DbUser] management
 *
 * @author Ralph Gasser
 * @version 2.0.0
 */
class UserCommand : NoOpCliktCommand(name = "user") {
    init {
        this.subcommands(Create(), Update(), Delete(), List(), Roles(), Export(), Import(), Logins(), Unlock())
    }

    override fun aliases() = mapOf(
        "ls" to listOf("list"),
        "remove" to listOf("delete"),
        "rm" to listOf("delete"),
        "drop" to listOf("delete"),
        "add" to listOf("create")
    )

    /**
     * [CliktCommand] to create a new [DbUser].
     */
    inner class Create: CliktCommand(name = "create", help = "Creates a new User", printHelpOnEmptyArgs = true) {
        /** The name of the newly created user. */
        private val username: String by option("-u", "--username", help = "Username of at least $MIN_LENGTH_USERNAME characters length. Must be unique!")
                .required()
                .validate { require(it.length >= MIN_LENGTH_USERNAME) { "Username for DRES user must consist of at least $MIN_LENGTH_USERNAME characters." } }

        /** The [Password.Plain] of the newly created user. */
        private val password: Password.Plain by option("-p", "--password", help = "Password of at least $MIN_LENGTH_PASSWORD characters length.")
                .convert { Password.Plain(it) }
                .required()
                .validate { require(it.length >= MIN_LENGTH_PASSWORD) { "Password for DRES password must consist of at least $MIN_LENGTH_PASSWORD characters." } }

        /** The desired [DbRole] of the newly created user. */
        private val apiRole: ApiRole by option("-r", "--role", help = "Role of the new user.").convert { ApiRole.valueOf(it.uppercase()) }.required()

        override fun run() {
            try {
                val created = UserManager.create(username = this.username, password = this.password.hash(), role = apiRole)
                println("New user '$created' created.")
            } catch (e: Exception) {
                println("Could not create user '${this.username}': ${e.message}")
            }

        }

    }

    /**
     * [CliktCommand] to update an existing [DbUser].
     */
    inner class Update: CliktCommand(name = "update", help = "Updates Password or Role of an existing User", printHelpOnEmptyArgs = true) {
        private val id: UserId? by option("-i", "--id")

        /** The new username. */
        private val username: String? by option("-u", "--username", help = "Username of the user to be updated")
                .validate { require(it.length >= MIN_LENGTH_USERNAME) { "Username for DRES user must consist of at least $MIN_LENGTH_USERNAME characters." } }

        /** The new [Password.Plain] of the updated user. Left unchanged if null! */
        private val password: Password.Plain? by option("-p", "--password", help = "New Password of at least $MIN_LENGTH_PASSWORD characters length")
                .convert { Password.Plain(it) }
                .validate { require(it.password.length >= MIN_LENGTH_PASSWORD) { "Password for DRES password must consist of at least $MIN_LENGTH_PASSWORD characters." } }

        /** The new [DbRole] of the updated  user. Left unchanged if null! */
        private val role: ApiRole? by option("-r", "--role", help = "New user Role").convert { ApiRole.parse(it) }

        override fun run()  {
            if (this.id == null && this.username == null) {
                println("You must specify a valid username or user ID in order to update a user!")
                return
            }
            if (UserManager.update(id = this.id, username = this.username, password = this.password?.hash(), role = this.role) != null) {
                println("User updated successfully!")
            } else {
                println("User updated failed. It probably doesn't exist!")
            }
        }
    }

    /**
     * [CliktCommand] to delete a [DbUser].
     */
    inner class Delete: CliktCommand(name = "delete", help = "Deletes an existing user.", printHelpOnEmptyArgs = true) {
        private val id: UserId? by option("-i", "--id", help = "ID of the user to be deleted.")
        private val username: String? by option("-u", "--username", help = "Username of the user to be deleted.")
                .validate { require(it.length >= MIN_LENGTH_USERNAME) { "Username for DRES user must consist of at least $MIN_LENGTH_USERNAME characters." } }

        override fun run()  {
            if (this.id == null && this.username == null) {
                println("You must specify a valid username or user ID in order to delete a user!")
                return
            }
            val success = UserManager.delete(id = this.id, username = this.username)
            if (success) {
                println("User deleted successfully!")
            } else {
                println("User could not be deleted because it doesn't exist!")
            }
        }
    }

    /**
     * [CliktCommand] to export a [DbUser].
     */
    inner class Export: CliktCommand(name = "export", help =  "Exports one or multiple user(s) as JSON.", printHelpOnEmptyArgs = true) {
        private val id: UserId? by option("-i", "--id", help = "ID of the user to be exported.")
        private val username: String? by option("-u", "--username", help = "Username of the user to be exported.")
                .validate { require(it.length >= MIN_LENGTH_USERNAME) { "Username for DRES user must consist of at least $MIN_LENGTH_USERNAME characters." } }
        private val path: String by option("-o", "--output").required()
        override fun run()  {

            val path = Paths.get(this.path)
            val mapper = ObjectMapper()

            if (this.id == null && this.username == null) {
                val users = UserManager.list()
                Files.newBufferedWriter(path, StandardOpenOption.WRITE, StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING).use { writer ->
                    mapper.writeValue(writer, users)
                }
                println("Successfully wrote ${users.size} users to $path.")
            } else {
                val user = UserManager.get(id = this.id, username = this.username)
                if (user != null) {
                    Files.newBufferedWriter(path, StandardOpenOption.WRITE, StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING).use {
                        mapper.writeValue(it, user)
                    }
                    println("Successfully wrote user ${user.id} to $path.")
                } else {
                    println("User with ID $id does not exist.")
                }
            }
        }
    }

    /**
     * Imports a specific user(s) from JSON.
     */
    inner class Import: CliktCommand(name = "import", help = "Imports a user description from JSON. Either a single user or an array of users", printHelpOnEmptyArgs = true) {

        private val new: Boolean by option("-n", "--new", help = "Flag indicating whether users should be created anew.").flag("-u", "--update", default = true)

        private val multiple: Boolean by option("-m", "--multiple", help = "Flag indicating whether multiple users should be  imported.").flag("-s", "--single", default = true)

        private val destination: String by option("-i", "--in", help = "The input file for the users.").required()

        override fun run() {
            val path = Paths.get(this.destination)
            /* Kotlin module is required to deserialize Kotlin data classes (no default constructor). */
            val mapper = jacksonObjectMapper()

            val import = Files.newBufferedReader(path).use {
                if (this.multiple) {
                    mapper.readValue(it, Array<ApiUserRequest>::class.java)
                } else {
                    arrayOf(mapper.readValue(it, ApiUserRequest::class.java))
                }
            }

            val (valid, skipped) = import.partition { it.password != null && it.role != null }
            var failed = 0
            valid.forEach {
                val result = try {
                    if (new) {
                        UserManager.create(it.username, Password.Plain(it.password!!).hash(), it.role!!)
                    } else {
                        UserManager.update(null, it.username, Password.Plain(it.password!!).hash(), it.role!!)
                    }
                } catch (e: Exception) {
                    null
                }
                if (result == null) {
                    failed++
                    println("Could not ${if (new) "create" else "update"} user '${it.username}'.")
                }
            }
            skipped.forEach { println("Skipped user '${it.username}': password and role are required.") }
            println("Imported ${valid.size - failed} of ${import.size} user(s).")
        }
    }


    /**
     * [CliktCommand] to list all users.
     */
    inner class List: CliktCommand(name = "list", help = "Lists all Users") {
        val plain by option("-p", "--plain", help = "Plain print: No fancy table. Might be easier if the output should be processed").flag(default = false)
        override fun run() {
            val users = UserManager.list()
            println("Available users: ${users.size}")
            if (plain) {
                for (user in users) {
                    println("$user")
                }
            } else {
                println(
                    table {
                        cellStyle {
                            border = true
                            paddingLeft = 1
                            paddingRight = 1
                        }
                        header {
                            row("id", "username", "role")
                        }
                        body {
                            users.forEach {
                                row(it.id, it.username, it.role)
                            }
                        }
                    }
                )
            }
        }
    }

    /**
     * [CliktCommand] to show the most recent attempts to log in and the locks that are in place (see [LoginGuard]).
     */
    inner class Logins: CliktCommand(name = "logins", help = "Shows the most recent attempts to log in and the user names for which logins are refused at the moment") {
        private val count: Int by option("-n", "--count", help = "Number of attempts to show").int().default(20)
        override fun run() {
            val log = LoginGuard.log(this.count, active = AccessManager.activeLogins(), sessions = AccessManager.currentSessions.size)
            if (log.maxAttempts > 0) {
                println("Logins are refused for ${log.lockSeconds} s after ${log.maxAttempts} failed attempts (per user name and address).")
            } else {
                println("Logins are never refused (loginMaxAttempts is 0).")
            }
            println("Locks at the moment: ${log.locks.size}")
            log.locks.forEach { println("  ${it.username} from ${it.address}: ${it.failures} failed attempts, for another ${(it.until - log.now + 999L) / 1000L} s") }
            println("Clients that are logged in at the moment: ${log.sessions}")
            println("Most recent attempts (${log.attempts.size} of ${log.total}):")
            log.attempts.forEach {
                val more = if (it.repeats > 1) " x${it.repeats}" else ""
                /* A login that has not ended is marked; a login that was ended from outside says why. */
                val state = if (it.active) "  (logged in)" else ""
                println("  ${java.time.Instant.ofEpochMilli(it.timestamp)}  ${it.outcome}$more  ${it.username}  ${it.address}${it.by?.let { by -> "  by $by" } ?: ""}$state${it.note?.let { note -> "  $note" } ?: ""}")
            }
        }
    }

    /**
     * [CliktCommand] to lift the locks after too many failed attempts to log in (see [LoginGuard]). The way out if
     * the administrators themselves cannot log in anymore.
     */
    inner class Unlock: CliktCommand(name = "unlock", help = "Lifts the lock after too many failed attempts to log in, for a user name or for all", printHelpOnEmptyArgs = true) {
        private val username: String? by option("-u", "--username", help = "Name of the user for whom logins are to be possible again")
        private val all: Boolean by option("-a", "--all", help = "Lift all locks").flag(default = false)
        override fun run() {
            val name = this.username
            val lifted = when {
                this.all -> LoginGuard.unlockAll("console")
                name != null -> LoginGuard.unlock(name, null, "console")
                else -> {
                    println("Either a user name (-u) or --all is required.")
                    return
                }
            }
            println("$lifted lock(s) lifted.")
        }
    }

    /**
     * [CliktCommand] to list all [DbRole]s.
     */
    inner class Roles: CliktCommand(name = "roles", help = "Lists all Roles") {
        override fun run() {
            println("Available roles: ${ApiRole.values().filter { it != ApiRole.ANYONE }.joinToString(", ")}")
        }
    }
}
