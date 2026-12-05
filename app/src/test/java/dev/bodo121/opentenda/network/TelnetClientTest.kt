package dev.bodo121.opentenda.network

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.net.ServerSocket
import java.net.Socket
import kotlin.concurrent.thread

class TelnetClientTest {
    private fun server(handler: (Socket) -> Unit): Pair<ServerSocket, Thread> {
        val server = ServerSocket(0)
        val worker = thread(isDaemon = true) {
            server.accept().use(handler)
        }
        return server to worker
    }

    private fun readTelnetLine(socket: Socket, preserveCarriageReturn: Boolean = false): String {
        val bytes = java.io.ByteArrayOutputStream()
        while (true) {
            val value = socket.getInputStream().read()
            if (value < 0 || value == 10) break
            bytes.write(value)
        }
        val line = bytes.toString("UTF-8")
        return if (preserveCarriageReturn) line else line.removeSuffix("\r")
    }

    private fun markerResponse(token: String, body: String, exitCode: Int = 0): String =
        "S$token\n$body\nE${token}$exitCode\n"

    @Test fun loginAndMarkerParsing() = runBlocking {
        val (server, worker) = server { socket ->
            val out = socket.getOutputStream()
            out.write("login as: ".toByteArray()); out.flush()
            assertEquals("admin", readTelnetLine(socket))
            out.write("Password: ".toByteArray()); out.flush()
            assertEquals("secret", readTelnetLine(socket))
            out.write("# ".toByteArray()); out.flush()
            val command = readTelnetLine(socket, preserveCarriageReturn = true)
            assertTrue("Telnet command must end in CRLF", command.endsWith("\r"))
            val token = Regex("echo S([^;]+);").find(command)!!.groupValues[1]
            out.write(markerResponse(token, "hello world").toByteArray())
            out.flush()
            Thread.sleep(100)
        }
        try {
            TelnetClient("127.0.0.1", server.localPort, "admin", "secret",
                randomToken = { "testtoken" }).use { client ->
                val result = client.execute("echo hello")
                assertEquals(0, result.exitCode)
                assertTrue(result.output.contains("hello world"))
            }
            worker.join(1000)
        } finally { server.close() }
    }

    @Test fun refusesWillAndDoAndSkipsSubnegotiation() = runBlocking {
        val (server, _) = server { socket ->
            val out = socket.getOutputStream()
            out.write(byteArrayOf(255.toByte(), 251.toByte(), 1, 255.toByte(), 253.toByte(), 3))
            out.write("login: ".toByteArray()); out.flush()
            // The server's WILL/DO options trigger DONT/WONT replies before the username.
            assertTrue(readTelnetLine(socket).endsWith("u"))
            out.write("Password: ".toByteArray()); out.flush()
            assertEquals("p", readTelnetLine(socket))
            out.write("# ".toByteArray()); out.flush()
            val command = readTelnetLine(socket)
            val token = Regex("echo S([^;]+);").find(command)!!.groupValues[1]
            out.write(byteArrayOf(255.toByte(), 250.toByte(), 24, 1, 2, 255.toByte(), 240.toByte()))
            out.write(markerResponse(token, "ok").toByteArray()); out.flush()
            Thread.sleep(200)
        }
        try {
            TelnetClient("127.0.0.1", server.localPort, "u", "p",
                randomToken = { "iac" }).use { client ->
                val result = client.execute("true")
                assertEquals(0, result.exitCode)
                assertTrue(result.output.contains("ok"))
            }
        } finally { server.close() }
    }


    @Test fun supportsPasswordOnlyPromptAndAnsiShellPromptWithoutNewlines() = runBlocking {
        val (server, _) = server { socket ->
            val out = socket.getOutputStream()
            out.write("Tenda router ready\r\nPassword: ".toByteArray()); out.flush()
            assertEquals("router-secret", readTelnetLine(socket))
            out.write("\u001B[32mroot@tenda:/#\u001B[0m ".toByteArray()); out.flush()
            val command = readTelnetLine(socket)
            val token = Regex("echo S([^;]+);").find(command)!!.groupValues[1]
            out.write(markerResponse(token, "router-shell-ok").toByteArray()); out.flush()
            Thread.sleep(100)
        }
        try {
            TelnetClient("127.0.0.1", server.localPort, "root", "router-secret").use { client ->
                val result = client.execute("echo test")
                assertEquals(0, result.exitCode)
                assertTrue(result.output.contains("router-shell-ok"))
            }
        } finally { server.close() }
    }

    @Test fun repeatedLoginPromptIsWrongCredentials() = runBlocking {
        val (server, _) = server { socket ->
            val out = socket.getOutputStream()
            out.write("login: ".toByteArray()); out.flush()
            assertEquals("bad", readTelnetLine(socket))
            out.write("login: ".toByteArray()); out.flush()
            Thread.sleep(200)
        }
        try {
            val client = TelnetClient("127.0.0.1", server.localPort, "bad", "bad", loginTimeoutMs = 1500)
            try {
                client.execute("true")
                fail("Expected auth exception")
            } catch (e: TelnetAuthenticationException) {
                assertTrue(e.message!!.contains("login"))
            } finally { client.close() }
        } finally { server.close() }
    }

    @Test fun unterminatedOutputTimesOut() = runBlocking {
        val (server, _) = server { socket ->
            val out = socket.getOutputStream()
            out.write("login: ".toByteArray()); out.flush()
            assertEquals("u", readTelnetLine(socket))
            out.write("Password: ".toByteArray()); out.flush()
            assertEquals("p", readTelnetLine(socket))
            out.write("# ".toByteArray()); out.flush()
            readTelnetLine(socket)
            out.write("partial output".toByteArray()); out.flush()
            Thread.sleep(600)
        }
        try {
            TelnetClient("127.0.0.1", server.localPort, "u", "p").use { client ->
                val result = client.execute("sleep 1", timeoutMs = 250)
                assertTrue(result.timedOut)
                assertEquals(-1, result.exitCode)
            }
        } finally { server.close() }
    }

    @Test fun reconnectsAfterSocketDrops() = runBlocking {
        val server = ServerSocket(0)
        var accepted = 0
        val worker = thread(isDaemon = true) {
            repeat(2) { index ->
                server.accept().use { socket ->
                    accepted++
                    val out = socket.getOutputStream()
                            out.write("login: ".toByteArray()); out.flush()
                    assertEquals("u", readTelnetLine(socket))
                    out.write("Password: ".toByteArray()); out.flush()
                    assertEquals("p", readTelnetLine(socket))
                    out.write("# ".toByteArray()); out.flush()
                    val command = readTelnetLine(socket)
                    val token = Regex("echo S([^;]+);").find(command)!!.groupValues[1]
                    out.write(markerResponse(token, "ok").toByteArray()); out.flush()
                    if (index == 0) socket.shutdownOutput()
                    else Thread.sleep(100)
                }
            }
        }
        try {
            TelnetClient("127.0.0.1", server.localPort, "u", "p").use { client ->
                assertEquals(0, client.execute("true").exitCode)
                assertEquals(0, client.execute("true").exitCode)
            }
            worker.join(2000)
            assertEquals(2, accepted)
        } finally { server.close() }
    }
}
