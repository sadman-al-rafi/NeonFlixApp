package com.neonflix.app.proxy

import android.util.Base64
import com.neonflix.app.NeonFlixConfig
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URI
import java.net.UnknownHostException
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.security.SecureRandom
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import javax.net.ssl.HttpsURLConnection

/**
 * Resolves target hostnames exclusively through AdGuard DNS filtering (DNS-over-HTTPS).
 * Ordinary system DNS is never used for target hostnames.
 */
internal class AdGuardDnsResolver(
    private val endpointUrl: String = "https://${NeonFlixConfig.ADGUARD_DNS_HOST}/dns-query",
    private val timeoutMs: Int = 5_000
) {

    private data class DnsResult(
        val addresses: List<InetAddress>,
        val ttlSeconds: Long,
        val blocked: Boolean,
        val nxDomain: Boolean
    )

    private data class CacheEntry(
        val addresses: List<InetAddress>,
        val blocked: Boolean,
        val notFound: Boolean,
        val expiresAtMillis: Long
    )

    private val cache = ConcurrentHashMap<String, CacheEntry>()
    private val secureRandom = SecureRandom()

    fun resolve(host: String): List<InetAddress> {
        val normalized = host.trim().trimEnd('.').lowercase(Locale.US)
        if (normalized.isEmpty() || normalized.length > 253) {
            throw UnknownHostException("Invalid hostname")
        }

        parseIpLiteral(normalized)?.let { return listOf(it) }

        val now = System.currentTimeMillis()
        cache[normalized]?.let { entry ->
            if (now < entry.expiresAtMillis) {
                when {
                    entry.blocked -> throw BlockedHostException(normalized)
                    entry.notFound -> throw UnknownHostException("Host not found: $normalized")
                    entry.addresses.isNotEmpty() -> return entry.addresses
                }
            } else {
                cache.remove(normalized, entry)
            }
        }

        val aResult = queryDns(normalized, TYPE_A)
        if (aResult.blocked) {
            cacheBlocked(normalized, aResult.ttlSeconds)
            throw BlockedHostException(normalized)
        }
        if (aResult.nxDomain) {
            cacheNotFound(normalized, aResult.ttlSeconds)
            throw UnknownHostException("Host not found: $normalized")
        }

        val aaaaResult: DnsResult? = try {
            queryDns(normalized, TYPE_AAAA)
        } catch (e: IOException) {
            if (aResult.addresses.isEmpty()) throw e
            null
        }
        if (aaaaResult?.blocked == true) {
            cacheBlocked(normalized, aaaaResult.ttlSeconds)
            throw BlockedHostException(normalized)
        }

        val addresses = ArrayList<InetAddress>(aResult.addresses)
        if (aaaaResult != null && !aaaaResult.nxDomain) {
            addresses.addAll(aaaaResult.addresses)
        }
        val distinctAddresses = addresses.distinct()

        val ttlSeconds = if (aaaaResult == null || aaaaResult.nxDomain) {
            aResult.ttlSeconds
        } else {
            minOf(aResult.ttlSeconds, aaaaResult.ttlSeconds)
        }

        if (distinctAddresses.isEmpty()) {
            cache[normalized] = CacheEntry(
                addresses = emptyList(),
                blocked = false,
                notFound = true,
                expiresAtMillis = now + cacheTtlMillis(ttlSeconds)
            )
            throw UnknownHostException("No address records for $normalized")
        }

        cache[normalized] = CacheEntry(
            addresses = distinctAddresses,
            blocked = false,
            notFound = false,
            expiresAtMillis = now + cacheTtlMillis(ttlSeconds)
        )
        return distinctAddresses
    }

    private fun cacheBlocked(host: String, ttlSeconds: Long) {
        cache[host] = CacheEntry(
            addresses = emptyList(),
            blocked = true,
            notFound = false,
            expiresAtMillis = System.currentTimeMillis() + cacheTtlMillis(ttlSeconds)
        )
    }

    private fun cacheNotFound(host: String, ttlSeconds: Long) {
        cache[host] = CacheEntry(
            addresses = emptyList(),
            blocked = false,
            notFound = true,
            expiresAtMillis = System.currentTimeMillis() + cacheTtlMillis(ttlSeconds)
        )
    }

    private fun cacheTtlMillis(ttlSeconds: Long): Long {
        return ttlSeconds.coerceIn(MIN_CACHE_TTL_SECONDS, MAX_CACHE_TTL_SECONDS) * 1000L
    }

    private fun parseIpLiteral(host: String): InetAddress? {
        if (IPV4_PATTERN.matches(host)) {
            val octets = host.split('.').map { part -> part.toIntOrNull() ?: return null }
            if (octets.any { it !in 0..255 }) return null
            return InetAddress.getByAddress(
                byteArrayOf(
                    octets[0].toByte(),
                    octets[1].toByte(),
                    octets[2].toByte(),
                    octets[3].toByte()
                )
            )
        }
        if (!host.contains(':')) return null
        return try {
            InetAddress.getByName(host)
        } catch (_: UnknownHostException) {
            null
        }
    }

    private fun queryDns(host: String, type: Int): DnsResult {
        val transactionId = secureRandom.nextInt(0x10000)
        val query = buildQuery(host, type, transactionId)
        val encoded = Base64.encodeToString(
            query,
            Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING
        )
        val requestUrl = "$endpointUrl?dns=$encoded"
        val connection = (URI.create(requestUrl).toURL().openConnection() as? HttpsURLConnection)
            ?: throw IOException("AdGuard DNS endpoint must use HTTPS")

        try {
            connection.requestMethod = "GET"
            connection.connectTimeout = timeoutMs
            connection.readTimeout = timeoutMs
            connection.instanceFollowRedirects = false
            connection.useCaches = false
            connection.setRequestProperty("Accept", "application/dns-message")
            connection.setRequestProperty("User-Agent", "NeonFlix-Android/1.0")

            val responseCode = connection.responseCode
            if (responseCode != HttpURLConnection.HTTP_OK) {
                connection.errorStream?.close()
                throw IOException("AdGuard DNS returned HTTP $responseCode")
            }

            val contentType = connection.contentType
                ?.substringBefore(';')
                ?.trim()
                ?.lowercase(Locale.US)
            if (!contentType.isNullOrEmpty() && contentType != "application/dns-message") {
                connection.inputStream.close()
                throw IOException("Unexpected AdGuard DNS content type: $contentType")
            }

            val responseBytes = connection.inputStream.use { readLimited(it) }
            return parseResponse(responseBytes, transactionId, host)
        } catch (e: Exception) {
            connection.disconnect()
            throw e
        }
    }

    private fun readLimited(input: InputStream): ByteArray {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(512)
        var total = 0
        while (true) {
            val read = input.read(buffer)
            if (read == -1) break
            total += read
            if (total > MAX_DNS_RESPONSE_BYTES) {
                throw IOException("AdGuard DNS response was too large")
            }
            out.write(buffer, 0, read)
        }
        return out.toByteArray()
    }

    private fun buildQuery(host: String, type: Int, transactionId: Int): ByteArray {
        val out = ByteArrayOutputStream()
        fun writeShort(value: Int) {
            out.write((value ushr 8) and 0xFF)
            out.write(value and 0xFF)
        }

        writeShort(transactionId)
        writeShort(0x0100)
        writeShort(1)
        writeShort(0)
        writeShort(0)
        writeShort(0)

        val labels = host.split('.')
        if (labels.any { it.isEmpty() || it.length > 63 }) {
            throw UnknownHostException("Invalid hostname")
        }
        for (label in labels) {
            val bytes = label.toByteArray(StandardCharsets.US_ASCII)
            if (bytes.any { (it.toInt() and 0xFF) > 127 }) {
                throw UnknownHostException("Invalid hostname")
            }
            out.write(bytes.size)
            out.write(bytes)
        }
        out.write(0)
        writeShort(type)
        writeShort(1)
        return out.toByteArray()
    }

    private fun parseResponse(
        response: ByteArray,
        expectedId: Int,
        host: String
    ): DnsResult {
        if (response.size < 12) throw IOException("Truncated DNS response")

        val buffer = ByteBuffer.wrap(response)
        val responseId = buffer.getShort().toInt() and 0xFFFF
        if (responseId != expectedId) throw IOException("DNS response ID mismatch")

        val flags = buffer.getShort().toInt() and 0xFFFF
        val rcode = flags and 0x0F
        val questionCount = buffer.getShort().toInt() and 0xFFFF
        val answerCount = buffer.getShort().toInt() and 0xFFFF
        buffer.getShort()
        buffer.getShort()

        if (rcode == RCODE_NXDOMAIN) {
            return DnsResult(emptyList(), DEFAULT_TTL_SECONDS, blocked = false, nxDomain = true)
        }
        if (rcode != RCODE_NOERROR) {
            throw IOException("AdGuard DNS returned error code $rcode for $host")
        }

        repeat(questionCount) {
            skipName(buffer)
            if (buffer.remaining() < 4) throw IOException("Truncated DNS question")
            buffer.position(buffer.position() + 4)
        }

        val addresses = mutableListOf<InetAddress>()
        var blocked = false
        var minTtl = Long.MAX_VALUE

        repeat(answerCount) {
            skipName(buffer)
            if (buffer.remaining() < 10) throw IOException("Truncated DNS answer")

            val type = buffer.getShort().toInt() and 0xFFFF
            val clazz = buffer.getShort().toInt() and 0xFFFF
            val ttl = buffer.getInt().toLong() and 0xFFFFFFFFL
            val dataLength = buffer.getShort().toInt() and 0xFFFF
            val dataStart = buffer.position()
            if (dataStart + dataLength > response.size) {
                throw IOException("Truncated DNS answer data")
            }

            if (clazz == CLASS_IN && type == TYPE_A && dataLength == 4) {
                val bytes = ByteArray(4)
                buffer.get(bytes)
                if (bytes.all { it == 0.toByte() }) {
                    blocked = true
                } else {
                    addresses.add(InetAddress.getByAddress(bytes))
                }
                minTtl = minOf(minTtl, ttl)
            } else if (clazz == CLASS_IN && type == TYPE_AAAA && dataLength == 16) {
                val bytes = ByteArray(16)
                buffer.get(bytes)
                if (bytes.all { it == 0.toByte() }) {
                    blocked = true
                } else {
                    addresses.add(InetAddress.getByAddress(bytes))
                }
                minTtl = minOf(minTtl, ttl)
            } else {
                buffer.position(dataStart + dataLength)
            }
        }

        val ttlSeconds = if (minTtl == Long.MAX_VALUE) DEFAULT_TTL_SECONDS else minTtl
        return DnsResult(
            addresses = addresses,
            ttlSeconds = ttlSeconds,
            blocked = blocked,
            nxDomain = false
        )
    }

    private fun skipName(buffer: ByteBuffer) {
        var steps = 0
        while (true) {
            if (!buffer.hasRemaining()) throw IOException("Truncated DNS name")
            val length = buffer.get().toInt() and 0xFF
            when {
                length == 0 -> return
                (length and 0xC0) == 0xC0 -> {
                    if (buffer.remaining() < 1) throw IOException("Truncated DNS pointer")
                    buffer.get()
                    return
                }
                (length and 0xC0) != 0 -> throw IOException("Invalid DNS label")
                else -> {
                    if (buffer.remaining() < length) throw IOException("Truncated DNS label")
                    buffer.position(buffer.position() + length)
                }
            }
            if (++steps > 128) throw IOException("DNS name too long")
        }
    }

    private companion object {
        const val TYPE_A = 1
        const val TYPE_AAAA = 28
        const val CLASS_IN = 1
        const val RCODE_NOERROR = 0
        const val RCODE_NXDOMAIN = 3
        const val DEFAULT_TTL_SECONDS = 60L
        const val MIN_CACHE_TTL_SECONDS = 30L
        const val MAX_CACHE_TTL_SECONDS = 3600L
        const val MAX_DNS_RESPONSE_BYTES = 16 * 1024

        val IPV4_PATTERN = Regex("^(\\d{1,3}\\.){3}\\d{1,3}$")
    }
}

internal class BlockedHostException(host: String) : IOException("Blocked by AdGuard DNS: $host")
