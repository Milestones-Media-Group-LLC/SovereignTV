package org.sovereigntv.launcher

import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.OutputStream
import java.nio.charset.StandardCharsets

internal data class HttpRequest(
    val method: String,
    val path: String,
    val body: String,
)

internal data class HttpResponse(
    val statusCode: Int,
    val body: JSONObject,
)

/** Minimal bounded HTTP/1.1 JSON wire codec for LAN [PairingServer] connections. */
internal object HttpWireCodec {
    private const val MAX_HEADER_BYTES = 16 * 1024
    private const val MAX_BODY_BYTES = 64 * 1024

    fun readRequest(input: BufferedInputStream): HttpRequest? {
        val headerBytes = readUntilHeaderEnd(input) ?: return null
        val headerText = headerBytes.toString(StandardCharsets.UTF_8)
        val lines = headerText.split("\r\n")
        val requestLine = lines.firstOrNull()?.split(" ") ?: return null
        if (requestLine.size < 2) return null

        val method = requestLine[0].uppercase()
        val path = requestLine[1]
        var contentLength = 0
        for (line in lines.drop(1)) {
            val idx = line.indexOf(':')
            if (idx > 0 && line.substring(0, idx).equals("Content-Length", ignoreCase = true)) {
                contentLength = line.substring(idx + 1).trim().toIntOrNull() ?: 0
            }
        }
        if (contentLength < 0 || contentLength > MAX_BODY_BYTES) return null

        val bodyBytes = ByteArray(contentLength)
        var offset = 0
        while (offset < contentLength) {
            val read = input.read(bodyBytes, offset, contentLength - offset)
            if (read == -1) break
            offset += read
        }
        return HttpRequest(method, path, String(bodyBytes, 0, offset, StandardCharsets.UTF_8))
    }

    fun writeJsonResponse(output: OutputStream, statusCode: Int, json: JSONObject) {
        val payload = json.toString().toByteArray(StandardCharsets.UTF_8)
        val reason = when (statusCode) {
            200 -> "OK"
            400 -> "Bad Request"
            401 -> "Unauthorized"
            403 -> "Forbidden"
            404 -> "Not Found"
            else -> "Error"
        }
        val headers = buildString {
            append("HTTP/1.1 $statusCode $reason\r\n")
            append("Content-Type: application/json; charset=utf-8\r\n")
            append("Content-Length: ${payload.size}\r\n")
            append("Connection: close\r\n\r\n")
        }.toByteArray(StandardCharsets.UTF_8)

        output.write(headers)
        output.write(payload)
        output.flush()
    }

    private fun readUntilHeaderEnd(input: BufferedInputStream): ByteArray? {
        val buffer = ByteArray(MAX_HEADER_BYTES)
        var length = 0
        while (length < MAX_HEADER_BYTES) {
            val next = input.read()
            if (next == -1) return null
            buffer[length++] = next.toByte()
            if (length >= 4 &&
                buffer[length - 4] == '\r'.code.toByte() &&
                buffer[length - 3] == '\n'.code.toByte() &&
                buffer[length - 2] == '\r'.code.toByte() &&
                buffer[length - 1] == '\n'.code.toByte()
            ) {
                return buffer.copyOf(length - 4)
            }
        }
        return null
    }
}
