package dev.dres.data.model.config

import com.fasterxml.jackson.annotation.JsonIgnoreProperties
import com.fasterxml.jackson.databind.ObjectMapper
import dev.dres.DRES
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.nio.file.StandardOpenOption

@JsonIgnoreProperties(ignoreUnknown = true)
data class Config(
    /** HTTP Port */
    val httpPort: Int = 8080,
    /** HTTPS Port, only used when [enableSsl] is set to `true` */
    val httpsPort: Int = 8443,
    /** Whether to use secure connection or not. Requires keystore and keystore password */
    val enableSsl: Boolean = true,
    /** The path to the keystore file */
    val keystorePath: String = "keystore.jks",
    /** Keystore password */
    val keystorePassword: String = "password",
    /** The [CacheConfig] */
    val cache: CacheConfig = CacheConfig(),
    /** Folder that contains the database. Defaults to `$APPLICATION_ROOT/../data`*/
    val dataPath: Path = DRES.APPLICATION_ROOT.parent.resolve("data"),
    /** Folder that contains external media. Defaults to `$cwd/external` */
    val externalMediaLocation : Path = Paths.get("./external"),
    /** Folder that contains task type rpesets. Defaults to `$cwd/type-presets` */
    val presetsLocation: Path = Paths.get("./type-presets"),
    /** Folder for event data. Defaults to `$APPLICATION_ROOT/../events` */
    val eventsLocation: Path = DRES.APPLICATION_ROOT.parent.resolve("events"),
    /** Location for Audit event log. Defaults to `$APPLICATION_ROOT/../audit`*/
    val auditLocation: Path = DRES.APPLICATION_ROOT.parent.resolve("audit"),
    /** Folder for the maps of media collections (thumbnails and image tiles). Defaults to `$APPLICATION_ROOT/../maps` */
    val mapsLocation: Path = DRES.APPLICATION_ROOT.parent.resolve("maps"),
    /** Whether API endpoints for external media should be available */
    val externalMediaEndpointsEnabled: Boolean = false,
    /** Whether to enable http3 protocol, requires enableSsl to be true, to have an effect. THIS IS CURRENTLY NOT YET SUPPORTED */
    val enableHttp3: Boolean = false,
    /**
     * Whether pages of other websites may use the login of an administrator or judge that is kept in the browser
     * (see dev.dres.api.rest.AccessManager.isCrossSiteUseOfPrivilegedSession). Only needed if the user interface of
     * DRES is served from another website than its API; otherwise it should stay off.
     */
    val allowCrossSiteAdministration: Boolean = false,
    /**
     * The number of failed attempts to log in after which further attempts with that user name from that address
     * are refused for [loginLockSeconds] (see dev.dres.mgmt.admin.LoginGuard). 0 switches this off.
     */
    val loginMaxAttempts: Int = 5,
    /** How long logins are refused after [loginMaxAttempts] failed attempts, in seconds. */
    val loginLockSeconds: Int = 300,
) {

    companion object{

        /**
         * Reads a configuration file from the specified [Path]
         *
         * @param path The [Path]
         */
        fun read(file: Path): Config = Files.newInputStream(file, StandardOpenOption.READ).use {
            ObjectMapper().readValue(it, Config::class.java)
        }
    }

}
