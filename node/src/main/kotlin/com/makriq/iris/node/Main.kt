package com.makriq.iris.node

import com.makriq.iris.protocol.node.NodeConnectionUri
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.slf4j.LoggerFactory
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.system.exitProcess

fun main(args: Array<String>) {
    val parsed = parseCliArgs(args)
    val configFile = File(parsed.configPath)

    when (parsed.command) {
        "serve" -> runServer(configFile)
        "init-config" -> initConfig(configFile)
        "access" -> runAccessCommand(configFile, parsed.positional)
        "help", "--help", "-h" -> printHelp()
        else -> {
            System.err.println("Unknown command: ${parsed.command}")
            printHelp()
            exitProcess(2)
        }
    }
}

private data class CliArgs(
    val command: String,
    val configPath: String,
    val positional: List<String>,
)

private fun parseCliArgs(args: Array<String>): CliArgs {
    var configPath = System.getenv("IRIS_CONFIG") ?: "/config/config.json"
    val remaining = mutableListOf<String>()
    var i = 0
    while (i < args.size) {
        when (args[i]) {
            "--config", "-c" -> {
                if (i + 1 < args.size) {
                    configPath = args[i + 1]
                    i += 2
                } else {
                    i++
                }
            }
            else -> {
                remaining += args[i]
                i++
            }
        }
    }
    val command = remaining.firstOrNull() ?: "serve"
    val positional = if (remaining.size > 1) remaining.drop(1) else emptyList()
    return CliArgs(command = command, configPath = configPath, positional = positional)
}

private fun runServer(configFile: File) {
    val log = LoggerFactory.getLogger("IrisNodeMain")
    val config = NodeConfig.load(configFile)
    val dataDir = File(config.storage.dir).apply { mkdirs() }
    val db = NodeDatabase(File(dataDir, "iris-node.db"))
    // Clean up any leftover temp muxer files from a previous unexpected shutdown.
    Mp4Muxer(dataDir, config.storage.ffmpegBin).cleanupOrphanedTempFiles(olderThanMs = 0L)

    val tlsMaterial = if (config.tls.enabled) {
        TlsBootstrap.ensureLoaded(config.tls).also {
            log.info("TLS enabled (SPKI pin={})", it.spkiPin)
        }
    } else {
        log.info("TLS disabled on node (expecting HTTPS reverse proxy in front)")
        null
    }

    // Bootstrap an initial named token on first boot so the operator can connect right away.
    if (db.listTokens().isEmpty()) {
        val raw = db.createToken("owner")
        val uri = NodeConnectionUri(
            baseUrl = config.resolvedPublicUrl(),
            token = raw,
            tlsPin = tlsMaterial?.spkiPin,
        ).toUriString()
        println()
        println("============================================================")
        println("  Iris Node initial access token created for: owner")
        println("  Connection URI:")
        println("  $uri")
        println()
        println(QrTerminal.render(uri))
        println("============================================================")
        println()
    }

    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val hub = CameraHub(config = config, db = db)
    val retention = RetentionWorker(config = config.storage, db = db)

    hub.start(scope)
    retention.start(scope)

    val server = buildIrisNodeServer(
        config = config,
        db = db,
        hub = hub,
        tlsMaterial = tlsMaterial,
    )

    Runtime.getRuntime().addShutdownHook(
        Thread {
            log.info("Shutting down Iris Node...")
            runCatching { server.stop(1_000, 3_000) }
            runCatching { hub.stop() }
            runCatching { scope.cancel() }
            runCatching { db.close() }
        },
    )

    val scheme = if (tlsMaterial != null) "https" else "http"
    log.info("Iris Node v{} listening on {}://{}:{}", IRIS_NODE_VERSION, scheme, config.listenHost, config.listenPort)
    server.start(wait = true)
}

private fun initConfig(configFile: File) {
    if (configFile.exists()) {
        println("Config already exists at ${configFile.absolutePath}")
        return
    }
    configFile.parentFile?.mkdirs()
    configFile.writeText(NodeConfig.json.encodeToString(NodeConfig.serializer(), NodeConfig.sample()) + "\n")
    println("Wrote sample config to ${configFile.absolutePath}")
}

private fun runAccessCommand(configFile: File, args: List<String>) {
    val sub = args.firstOrNull() ?: run {
        printHelp()
        exitProcess(2)
    }
    val config = NodeConfig.load(configFile)
    val dataDir = File(config.storage.dir).apply { mkdirs() }
    val db = NodeDatabase(File(dataDir, "iris-node.db"))

    db.use { database ->
        when (sub) {
            "add" -> {
                val name = args.getOrNull(1)?.trim()
                if (name.isNullOrBlank()) {
                    System.err.println("Usage: iris-node access add <name>")
                    exitProcess(2)
                }
                val raw = try {
                    database.createToken(name)
                } catch (err: Throwable) {
                    System.err.println("Could not create token '$name': ${err.message}")
                    exitProcess(1)
                }
                val pin = if (config.tls.enabled) {
                    TlsBootstrap.ensureLoaded(config.tls).spkiPin
                } else {
                    null
                }
                val uri = NodeConnectionUri(
                    baseUrl = config.resolvedPublicUrl(),
                    token = raw,
                    tlsPin = pin,
                ).toUriString()

                println("Created access for: $name")
                println("Token: $raw")
                println("Connection URI:")
                println(uri)
                println()
                println(QrTerminal.render(uri))
            }

            "list" -> {
                val tokens = database.listTokens()
                if (tokens.isEmpty()) {
                    println("No access tokens yet. Run: iris-node access add <name>")
                    return
                }
                val fmt = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(ZoneId.systemDefault())
                println(String.format("%-24s  %-19s  %-19s", "NAME", "CREATED", "LAST SEEN"))
                println("-".repeat(66))
                for (tok in tokens) {
                    val created = fmt.format(Instant.ofEpochMilli(tok.createdAtEpochMs))
                    val seen = if (tok.lastSeenAtEpochMs > 0L) {
                        fmt.format(Instant.ofEpochMilli(tok.lastSeenAtEpochMs))
                    } else {
                        "never"
                    }
                    println(String.format("%-24s  %-19s  %-19s", tok.name, created, seen))
                }
            }

            "revoke" -> {
                val name = args.getOrNull(1)?.trim()
                if (name.isNullOrBlank()) {
                    System.err.println("Usage: iris-node access revoke <name>")
                    exitProcess(2)
                }
                if (database.revokeToken(name)) {
                    println("Revoked access for: $name")
                } else {
                    System.err.println("No token found with name: $name")
                    exitProcess(1)
                }
            }

            else -> {
                System.err.println("Unknown access subcommand: $sub")
                printHelp()
                exitProcess(2)
            }
        }
    }
}

private fun printHelp() {
    println(
        """
        Iris Node v$IRIS_NODE_VERSION — self-hosted recorder & relay for Iris

        Commands:
          serve [--config PATH]              Start the Iris Node daemon (default)
          init-config [--config PATH]        Write a sample config.json
          access add <name> [--config PATH]  Create a named access token + QR URI
          access list [--config PATH]        List all named access tokens
          access revoke <name> [--config P]  Revoke a named access token immediately
        """.trimIndent(),
    )
}
