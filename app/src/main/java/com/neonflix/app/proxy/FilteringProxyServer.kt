package com.neonflix.app.proxy

import android.util.Log
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.net.URI
import java.net.UnknownHostException
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Loopback-only HTTP proxy supporting HTTPS CONNECT tunnelling without TLS interception.
 * All target hostnames are resolved through AdGuard DNS filtering.
 */
internal class FilteringProxyServer(
    private val dnsResolver: AdGuardDnsResolver = AdGuardDnsResolver(),
    private val connectTimeoutMs: Int = 10_000
) {

    private val running = AtomicBoolean(false)
    private val loopbackAddress = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))

    @Volatile
    private var serverSocket: ServerSocket? = null
    private var acceptThread: Thread? = null
    private var clientExecutor: ExecutorService? = null
    private var tunnelExecutor: ExecutorService? = null

    val port: Int
        get() = serverSocket?.localPort ?: -1

    @Throws(IOException::class)
    fun start(): Int {
        if (!running.compareAndSet(false, true)) return port

        var socket: ServerSocket? = null
        try {
            socket = ServerSocket().apply {
                reuseAddress = true
                bind(InetSocketAddress(loopbackAddress, 0), MAX_PENDING_CLIENTS)
            }
            val clients = Executors.newCachedThreadPool { runnable ->
                Thread(runnable, "NeonFlixProxy-Client").apply { isDaemon = true }
            }
            val tunnels = Executors.newCachedThreadPool { runnable ->
                Thread(runnable, "NeonFlixProxy-Tunnel").apply { isDaemon = true }
            }
            clientExecutor = clients
            tunnelExecutor = tunnels
            serverSocket = socket

            val thread = Thread({ acceptLoop(socket, clients) }, "NeonFlixProxy-Accept").apply {
                isDaemon = true
                start()
            }
            acceptThread = thread
            return socket.localPort
        } catch (e: Exception) {
            running.set(false)
            runCatching { socket?.close() }
            serverSocket = null
            clientExecutor?.shutdownNow()
            clientExecutor = null
            tunnelExecutor?.shutdownNow()
            tunnelExecutor = null
            throw if (e is IOException) e else IOException("Unable to start local proxy", e)
        }
    }

    fun stop() {
        if (!running.compareAndSet(true, false)) return
        val thread = acceptThread
        acceptThread = null
        runCatching { serverSocket?.close() }
        serverSocket = null
        runCatching { thread?.interrupt() }
        clientExecutor?.shutdownNow()
        clientExecutor = null
        tunnelExecutor?.shutdownNow()
        tunnelExecutor = null
        runCatching { thread?.join(1_000) }
    }

    private fun acceptLoop(socket: ServerSocket, clients: ExecutorService) {
        while (running.get() && !socket.isClosed) {
            try {
                val client = socket.accept()
                try {
                    clients.execute { handleClient(client) }
                } catch (_: RuntimeException) {
                    closeQuietly(client)
                }
            } catch (e: SocketException) {
                if (running.get()) Log.w(TAG, "Proxy accept failed", e)
                break
            } catch (e: IOException) {
                if (running.get()) Log.w(TAG, "Proxy accept failed", e)
            }
        }
    }

    private fun handleClient(client: Socket) {
        var output: OutputStream? = null
        try {
            client.tcpNoDelay = true
            client.soTimeout = CLIENT_READ_TIMEOUT_MS
            val input = BufferedInputStream(client.getInputStream())
            output = client.getOutputStream()

            val requestLine = readAsciiLine(input) ?: return
            val parts = requestLine.split(' ', limit = 3)
            if (parts.size < 3) {
                sendSimpleResponse(output, 400, "Bad Request", "Invalid proxy request")
                return
            }
            val method = parts[0].uppercase(Locale.US)
            val target = parts[1]
            val version = parts[2]

            if (method == "CONNECT") {
                handleConnect(client, input, output, target)
            } else {
                handleHttpProxy(input, output, method, target, version)
            }
        } catch (e: ProxyHttpException) {
            output?.let { out ->
                runCatching {
                    sendSimpleResponse(out, e.statusCode, e.statusText, e.message ?: e.statusText)
                }
            }
            if (e.statusCode != 403) {
                Log.w(TAG, "Proxy request failed: ${e.message}")
            }
        } catch (e: IOException) {
            Log.w(TAG, "Proxy client error", e)
        } finally {
            closeQuietly(client)
        }
    }

    private fun handleConnect(
        client: Socket,
        input: InputStream,
        output: OutputStream,
        target: String
    ) {
        readHeaders(input)
        val (host, port) = parseHostPort(target)
        val upstream = connectUpstream(host, port)
        try {
            val established = "HTTP/1.1 200 Connection Established\r\nProxy-Agent: NeonFlix/1.0\r\n\r\n"
            output.write(established.toByteArray(StandardCharsets.ISO_8859_1))
            output.flush()
            client.soTimeout = 0
            runCatching { relay(client, input, output, upstream) }
        } finally {
            closeQuietly(upstream)
        }
    }

    private fun handleHttpProxy(
        input: InputStream,
        output: OutputStream,
        method: String,
        target: String,
        version: String
    ) {
        val uri = try {
            URI(target)
        } catch (_: Exception) {
            throw ProxyHttpException(400, "Bad Request", "Invalid request URL")
        }
        val scheme = uri.scheme?.lowercase(Locale.US)
        if (scheme != "http") {
            throw ProxyHttpException(400, "Bad Request", "Unsupported proxy scheme")
        }
        val host = uri.host ?: throw ProxyHttpException(400, "Bad Request", "Missing host")
        val port = if (uri.port > 0) uri.port else 80

        val headers = readHeaders(input)
        val transferEncoding = headers
            .firstOrNull { it.startsWith("transfer-encoding:", ignoreCase = true) }
            ?.substringAfter(':')
            ?.trim()
            .orEmpty()
        if (transferEncoding.contains("chunked", ignoreCase = true)) {
            throw ProxyHttpException(501, "Not Implemented", "Chunked request bodies are not supported")
        }
        val contentLength = headers
            .firstOrNull { it.startsWith("content-length:", ignoreCase = true) }
            ?.substringAfter(':')
            ?.trim()
            ?.toLongOrNull()
            ?: 0L
        if (contentLength < 0) {
            throw ProxyHttpException(400, "Bad Request", "Invalid Content-Length")
        }

        val upstream = connectUpstream(host, port)
        upstream.use { upstreamSocket ->
            val upstreamOutput = upstreamSocket.getOutputStream()
            val path = buildString {
                val rawPath = uri.rawPath
                append(if (rawPath.isNullOrEmpty()) "/" else rawPath)
                uri.rawQuery?.let { append('?').append(it) }
            }
            val request = buildString {
                append(method)
                    .append(' ')
                    .append(path)
                    .append(' ')
                    .append(if (version.startsWith("HTTP/")) version else "HTTP/1.1")
                    .append("\r\n")
                for (header in headers) {
                    val name = header.substringBefore(':').trim().lowercase(Locale.US)
                    if (name in HOP_BY_HOP_HEADERS || name == "proxy-connection") continue
                    append(header).append("\r\n")
                }
                append("Connection: close\r\n\r\n")
            }
            upstreamOutput.write(request.toByteArray(StandardCharsets.ISO_8859_1))
            if (contentLength > 0) {
                copyExactly(input, upstreamOutput, contentLength)
            }
            upstreamOutput.flush()

            val upstreamInput = BufferedInputStream(upstreamSocket.getInputStream())
            copy(upstreamInput, output)
        }
    }

    private fun connectUpstream(host: String, port: Int): Socket {
        if (port !in 1..65535) {
            throw ProxyHttpException(400, "Bad Request", "Invalid port")
        }
        val addresses = try {
            dnsResolver.resolve(host)
        } catch (_: BlockedHostException) {
            Log.d(TAG, "Blocked host: $host")
            throw ProxyHttpException(403, "Forbidden", "Blocked by AdGuard DNS")
        } catch (_: UnknownHostException) {
            throw ProxyHttpException(502, "Bad Gateway", "Unable to resolve host")
        } catch (_: IOException) {
            throw ProxyHttpException(502, "Bad Gateway", "AdGuard DNS resolution failed")
        }

        var lastError: IOException? = null
        for (address in addresses) {
            val upstream = Socket()
            try {
                upstream.tcpNoDelay = true
                upstream.keepAlive = true
                upstream.connect(InetSocketAddress(address, port), connectTimeoutMs)
                return upstream
            } catch (e: IOException) {
                lastError = e
                closeQuietly(upstream)
            }
        }
        throw ProxyHttpException(
            502,
            "Bad Gateway",
            lastError?.message ?: "Unable to connect to upstream"
        )
    }

    private fun relay(
        client: Socket,
        clientInput: InputStream,
        clientOutput: OutputStream,
        upstream: Socket
    ) {
        val tunnels = tunnelExecutor ?: return
        val upstreamInput = BufferedInputStream(upstream.getInputStream())
        val upstreamOutput = upstream.getOutputStream()

        val serverToClient: Future<*> = tunnels.submit(Runnable {
            try {
                copy(upstreamInput, clientOutput)
            } catch (_: IOException) {
                // Connection closed.
            } finally {
                closeQuietly(client)
            }
        })

        try {
            copy(clientInput, upstreamOutput)
        } catch (_: IOException) {
            // Connection closed.
        } finally {
            runCatching { upstream.shutdownOutput() }
        }

        try {
            serverToClient.get(RELAY_GRACE_PERIOD_MS, TimeUnit.MILLISECONDS)
        } catch (_: Exception) {
            serverToClient.cancel(true)
        }
    }

    private fun copy(input: InputStream, output: OutputStream) {
        val buffer = ByteArray(COPY_BUFFER_SIZE)
        while (true) {
            val read = input.read(buffer)
            if (read == -1) break
            output.write(buffer, 0, read)
            output.flush()
        }
    }

    private fun copyExactly(input: InputStream, output: OutputStream, byteCount: Long) {
        var remaining = byteCount
        val buffer = ByteArray(COPY_BUFFER_SIZE)
        while (remaining > 0) {
            val toRead = minOf(remaining, buffer.size.toLong()).toInt()
            val read = input.read(buffer, 0, toRead)
            if (read == -1) throw IOException("Unexpected end of request body")
            output.write(buffer, 0, read)
            remaining -= read
        }
    }

    private fun readAsciiLine(input: InputStream): String? {
        val out = ByteArrayOutputStream()
        while (true) {
            val byte = input.read()
            if (byte == -1) {
                if (out.size() == 0) return null
                return String(out.toByteArray(), StandardCharsets.ISO_8859_1)
            }
            if (byte == '\n'.code) {
                val bytes = out.toByteArray()
                val length = if (bytes.isNotEmpty() && bytes.last() == '\r'.code.toByte()) {
                    bytes.size - 1
                } else {
                    bytes.size
                }
                return String(bytes, 0, length, StandardCharsets.ISO_8859_1)
            }
            if (out.size() >= MAX_HEADER_LINE_BYTES) {
                throw IOException("Proxy request line or header too long")
            }
            out.write(byte)
        }
    }

    private fun readHeaders(input: InputStream): List<String> {
        val headers = mutableListOf<String>()
        while (true) {
            val line = readAsciiLine(input) ?: break
            if (line.isEmpty()) break
            if (headers.size >= MAX_HEADER_COUNT) {
                throw IOException("Too many proxy headers")
            }
            headers.add(line)
        }
        return headers
    }

    private fun parseHostPort(authority: String): Pair<String, Int> {
        val host: String
        val portPart: String?
        if (authority.startsWith("[")) {
            val closing = authority.indexOf(']')
            if (closing < 0) throw ProxyHttpException(400, "Bad Request", "Invalid IPv6 host")
            host = authority.substring(1, closing)
            portPart = if (closing + 1 < authority.length && authority[closing + 1] == ':') {
                authority.substring(closing + 2)
            } else {
                null
            }
        } else {
            val colon = authority.lastIndexOf(':')
            if (colon < 0) {
                host = authority
                portPart = null
            } else {
                host = authority.substring(0, colon)
                portPart = authority.substring(colon + 1)
            }
        }
        if (host.isBlank()) throw ProxyHttpException(400, "Bad Request", "Missing host")
        val port = if (portPart.isNullOrEmpty()) 443 else {
            portPart.toIntOrNull() ?: throw ProxyHttpException(400, "Bad Request", "Invalid port")
        }
        if (port !in 1..65535) {
            throw ProxyHttpException(400, "Bad Request", "Invalid port")
        }
        return host to port
    }

    private fun sendSimpleResponse(
        output: OutputStream,
        statusCode: Int,
        statusText: String,
        message: String
    ) {
        val body = message.toByteArray(StandardCharsets.UTF_8)
        val head = "HTTP/1.1 $statusCode $statusText\r\n" +
            "Content-Type: text/plain; charset=utf-8\r\n" +
            "Content-Length: ${body.size}\r\n" +
            "Connection: close\r\n\r\n"
        output.write(head.toByteArray(StandardCharsets.ISO_8859_1))
        output.write(body)
        output.flush()
    }

    private fun closeQuietly(socket: Socket?) {
        if (socket == null) return
        runCatching { socket.close() }
    }

    private class ProxyHttpException(
        val statusCode: Int,
        val statusText: String,
        message: String
    ) : IOException(message)

    private companion object {
        const val TAG = "NeonFlixProxy"
        const val MAX_PENDING_CLIENTS = 50
        const val CLIENT_READ_TIMEOUT_MS = 30_000
        const val RELAY_GRACE_PERIOD_MS = 5_000L
        const val COPY_BUFFER_SIZE = 16 * 1024
        const val MAX_HEADER_LINE_BYTES = 16 * 1024
        const val MAX_HEADER_COUNT = 128

        val HOP_BY_HOP_HEADERS = setOf(
            "connection",
            "keep-alive",
            "proxy-authenticate",
            "proxy-authorization",
            "te",
            "trailer",
            "transfer-encoding",
            "upgrade"
        )
    }
}
