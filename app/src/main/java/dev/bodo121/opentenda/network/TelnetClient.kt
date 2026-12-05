package dev.bodo121.opentenda.network

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.security.SecureRandom
import java.util.concurrent.atomic.AtomicLong

data class CommandResult(val exitCode: Int, val output: String, val timedOut: Boolean = false)

open class TelnetException(message: String, cause: Throwable? = null) : Exception(message, cause)
class TelnetAuthenticationException(message: String) : TelnetException(message)

/**
 * Minimal Telnet client for BusyBox ash. No Telnet library is used.
 *
 * One instance belongs to one router and serializes all access. Telnet IAC
 * negotiations are refused; subnegotiation payloads are discarded.
 */
class TelnetClient(
    private val host: String,
    private val port: Int = 23,
    private val username: String,
    private val password: String,
    private val connectTimeoutMs: Int = 8_000,
    private val loginTimeoutMs: Long = 10_000,
    private val randomToken: () -> String = { java.lang.Long.toHexString(SecureRandom().nextLong()) }
) : Closeable {
    private val mutex = Mutex()
    private var socket: Socket? = null
    private var input: InputStream? = null
    private var output: OutputStream? = null
    private val sequence = AtomicLong()

    suspend fun execute(command: String, timeoutMs: Long = 25_000): CommandResult = mutex.withLock {
        require('\n' !in command && '\r' !in command) { "Commands must be a single shell line" }
        require(command.length <= 8_000) { "Command is too long" }

        var last: Throwable? = null
        for (attempt in 0..1) {
            try {
                ensureConnected()
                drain(80)
                val token = randomToken() + sequence.incrementAndGet().toString(16)
                val start = "S$token"
                val endPrefix = "E$token"
                val wrapped = "echo $start; $command; r=\$?; echo; echo ${endPrefix}\$r\n"
                output!!.write(wrapped.toByteArray(Charsets.UTF_8))
                output!!.flush()
                return@withLock readCommand(start, endPrefix, timeoutMs)
            } catch (e: TelnetAuthenticationException) {
                closeSocket()
                throw e
            } catch (e: Throwable) {
                last = e
                closeSocket()
                if (attempt == 1) throw TelnetException("Telnet command failed: ${e.message}", e)
            }
        }
        throw TelnetException("Telnet command failed", last)
    }

    private suspend fun ensureConnected() = withContext(Dispatchers.IO) {
        if (socket?.isConnected == true && socket?.isClosed == false) return@withContext
        closeSocket()
        val s = Socket()
        s.tcpNoDelay = true
        s.connect(InetSocketAddress(host, port), connectTimeoutMs)
        s.soTimeout = 500
        socket = s
        input = s.getInputStream()
        output = s.getOutputStream()
        login()
    }

    private suspend fun login() = withContext(Dispatchers.IO) {
        val deadline = System.nanoTime() + loginTimeoutMs * 1_000_000
        val transcript = StringBuilder()
        var sentUser = false
        var sentPassword = false
        while (System.nanoTime() < deadline) {
            val chunk = readAvailable(500)
            if (chunk.isNotEmpty()) transcript.append(chunk.toString(Charsets.UTF_8).replace("\r", ""))
            val tail = transcript.toString().takeLast(120).lowercase()
            when {
                Regex("(login|user ?name)\\s*:\\s*$").containsMatchIn(tail) -> {
                    if (sentUser) throw TelnetAuthenticationException("Router repeated the login prompt; credentials may be wrong")
                    writeLine(username)
                    sentUser = true
                    transcript.clear()
                }
                Regex("password\\s*:\\s*$").containsMatchIn(tail) -> {
                    if (!sentUser && username.isNotEmpty()) {
                        // Some BusyBox builds ask only for a password after a pre-authenticated user.
                    }
                    if (sentPassword) throw TelnetAuthenticationException("Router repeated the password prompt; credentials may be wrong")
                    writeLine(password)
                    sentPassword = true
                    transcript.clear()
                }
                transcript.contains("Login incorrect", ignoreCase = true) ||
                    transcript.contains("authentication failed", ignoreCase = true) ->
                    throw TelnetAuthenticationException("Router rejected the credentials")
                Regex("[#$>]\\s*$").containsMatchIn(transcript.toString()) -> return@withContext
            }
        }
        throw TelnetException("Timed out waiting for router shell prompt")
    }

    private suspend fun readCommand(start: String, endPrefix: String, timeoutMs: Long): CommandResult =
        withContext(Dispatchers.IO) {
            val data = StringBuilder()
            val deadline = System.nanoTime() + timeoutMs * 1_000_000
            while (System.nanoTime() < deadline) {
                val chunk = try { readAvailable(700) } catch (_: SocketTimeoutException) { ByteArray(0) }
                if (chunk.isNotEmpty()) data.append(chunk.toString(Charsets.UTF_8).replace("\r", ""))
                val parsed = ShellMarkerParser.parse(data.toString(), start, endPrefix)
                if (parsed != null) return@withContext CommandResult(parsed.exitCode, parsed.output)
            }
            val timeout = ShellMarkerParser.timeout(data.toString())
            CommandResult(timeout.exitCode, timeout.output, timedOut = true)
        }

    private fun readAvailable(timeoutMs: Int): ByteArray {
        val s = socket ?: return ByteArray(0)
        s.soTimeout = timeoutMs
        val buffer = ByteArray(4096)
        return try {
            val count = input?.read(buffer) ?: -1
            if (count < 0) throw TelnetException("Router closed the connection")
            if (count == 0) ByteArray(0) else filterTelnet(buffer.copyOf(count))
        } catch (_: SocketTimeoutException) {
            ByteArray(0)
        }
    }

    /** Strip IAC commands and refuse WILL/DO options. */
    private var pendingIac = ByteArray(0)

    private fun filterTelnet(bytes: ByteArray): ByteArray {
        val combined = pendingIac + bytes
        val visible = ByteArrayOutputStream()
        var i = 0
        while (i < combined.size) {
            val b = combined[i].toInt() and 0xff
            if (b != 255) {
                visible.write(b)
                i++
                continue
            }
            if (i + 1 >= combined.size) { pendingIac = combined.copyOfRange(i, combined.size); break }
            val command = combined[i + 1].toInt() and 0xff
            when (command) {
                251, 253 -> { // WILL / DO -> DONT / WONT
                    if (i + 2 < combined.size) {
                        output?.write(byteArrayOf(255.toByte(), (if (command == 251) 254 else 252).toByte(), combined[i + 2]))
                        output?.flush()
                        i += 3
                    } else { pendingIac = combined.copyOfRange(i, combined.size); break }
                }
                252, 254 -> i = (i + 3).coerceAtMost(combined.size) // WONT / DONT
                250 -> { // subnegotiation through IAC SE
                    val subStart = i
                    i += 2
                    var foundEnd = false
                    while (i + 1 < combined.size) {
                        if ((combined[i].toInt() and 0xff) == 255 && (combined[i + 1].toInt() and 0xff) == 240) {
                            i += 2
                            foundEnd = true
                            break
                        }
                        i++
                    }
                    if (!foundEnd) {
                        // Retain the whole subnegotiation so its terminator can arrive in a later TCP packet.
                        pendingIac = combined.copyOfRange(subStart, combined.size)
                        break
                    }
                }
                255 -> { visible.write(255); i += 2 }
                else -> i += 2
            }
        }
        return visible.toByteArray()
    }

    private fun writeLine(value: String) {
        output!!.write(value.toByteArray(Charsets.UTF_8))
        output!!.write(byteArrayOf(10))
        output!!.flush()
    }

    private fun drain(timeoutMs: Int) {
        val until = System.nanoTime() + timeoutMs * 1_000_000
        while (System.nanoTime() < until) {
            val b = readAvailable(50)
            if (b.isEmpty()) break
        }
    }

    private fun closeSocket() {
        pendingIac = ByteArray(0)
        try { socket?.close() } catch (_: Exception) { }
        socket = null
        input = null
        output = null
    }

    override fun close() { closeSocket() }
}
