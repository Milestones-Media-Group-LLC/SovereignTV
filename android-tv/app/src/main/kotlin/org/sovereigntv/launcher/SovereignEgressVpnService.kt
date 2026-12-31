package org.sovereigntv.launcher

import android.content.Intent
import android.net.VpnService
import android.os.ParcelFileDescriptor
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.sovereigntv.policy.TvEvent
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.time.Instant

/**
 * Local-only DNS telemetry sinkhole built on Android's [VpnService].
 *
 * Security & privacy invariants:
 * - Zero cloud relay or remote VPN server; traffic never leaves the device through a third party.
 * - Routes only a local DNS sinkhole address (`10.250.0.2/32`), parses DNS queries, replies
 *   locally with `NXDOMAIN` for telemetry/ACR hosts, and emits [TvEvent.NetworkEgressBlocked]
 *   into [SovereignTvApp.engine] (persisted in [org.sovereigntv.policy.AuditLedgerStore]).
 */
class SovereignEgressVpnService : VpnService() {
    private val engine by lazy { (application as SovereignTvApp).engine }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private var tunInterface: ParcelFileDescriptor? = null
    private var readerJob: Job? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSinkhole()
            stopSelf()
            return START_NOT_STICKY
        }
        startSinkhole()
        return START_STICKY
    }

    override fun onRevoke() {
        stopSinkhole()
        super.onRevoke()
    }

    override fun onDestroy() {
        stopSinkhole()
        scope.cancel()
        super.onDestroy()
    }

    private fun startSinkhole() {
        if (tunInterface != null) return
        val descriptor = Builder()
            .setSession("SovereignTV Egress Sinkhole")
            .setMtu(DEFAULT_MTU)
            .addAddress(LOCAL_TUN_ADDRESS, 32)
            .addDnsServer(LOCAL_DNS_SINKHOLE)
            .addRoute(LOCAL_DNS_SINKHOLE, 32)
            .establish()

        if (descriptor == null) {
            Log.w(TAG, "VPN permission not granted; egress sinkhole not established.")
            return
        }
        tunInterface = descriptor
        readerJob = scope.launch { runPacketLoop(descriptor) }
        Log.i(TAG, "Local DNS telemetry egress sinkhole active on $LOCAL_DNS_SINKHOLE")
    }

    private fun stopSinkhole() {
        readerJob?.cancel()
        readerJob = null
        val descriptor = tunInterface
        tunInterface = null
        if (descriptor != null) {
            try {
                descriptor.close()
            } catch (e: IOException) {
                Log.w(TAG, "Error closing TUN descriptor", e)
            }
        }
    }

    private fun runPacketLoop(descriptor: ParcelFileDescriptor) {
        val input = FileInputStream(descriptor.fileDescriptor)
        val output = FileOutputStream(descriptor.fileDescriptor)
        val packet = ByteArray(DEFAULT_MTU)

        while (scope.isActive) {
            val length = try {
                input.read(packet)
            } catch (e: IOException) {
                Log.w(TAG, "TUN read loop terminated: ${e.message}", e)
                break
            }
            if (length <= 0) continue

            val query = parseIpv4UdpDnsQuery(packet, length) ?: continue
            if (isBlockedTelemetryHost(query.domain)) {
                engine.dispatch(
                    TvEvent.NetworkEgressBlocked(
                        timestamp = Instant.now(),
                        packageName = SINKHOLE_SOURCE,
                        host = query.domain,
                        reason = "telemetry_blocklist",
                    ),
                )
                val nxdomain = buildNxdomainResponse(packet, length, query.ipHeaderLen)
                if (nxdomain != null) {
                    try {
                        output.write(nxdomain)
                    } catch (e: IOException) {
                        Log.w(TAG, "Failed writing NXDOMAIN sinkhole response", e)
                    }
                }
            }
        }
    }

    private data class DnsQueryPacket(
        val domain: String,
        val ipHeaderLen: Int,
    )

    companion object {
        private const val TAG = "SovereignEgressVpn"
        private const val DEFAULT_MTU = 1500
        private const val LOCAL_TUN_ADDRESS = "10.250.0.1"
        private const val LOCAL_DNS_SINKHOLE = "10.250.0.2"
        private const val SINKHOLE_SOURCE = "lan.dns.sinkhole"
        private const val PROTOCOL_UDP = 17
        private const val DNS_PORT = 53

        const val ACTION_START = "org.sovereigntv.launcher.ACTION_START_EGRESS_VPN"
        const val ACTION_STOP = "org.sovereigntv.launcher.ACTION_STOP_EGRESS_VPN"

        /** Local-only telemetry & ACR domain suffixes blocked by default. */
        val TELEMETRY_BLOCKLIST_SUFFIXES: Set<String> = setOf(
            "doubleclick.net",
            "google-analytics.com",
            "app-measurement.com",
            "firebaseinstallations.googleapis.com",
            "samba.tv",
            "logs.netflix.com",
            "ichnaea.netflix.com",
            "metrics.icloud.com",
            "telemetry.mozilla.org",
        )

        val TELEMETRY_BLOCKLIST_PREFIXES: Set<String> = setOf(
            "telemetry.",
            "analytics.",
            "metrics.",
            "acr.",
            "ads.",
        )

        /** Returns `true` when [host] matches the local telemetry/ACR blocklist. */
        fun isBlockedTelemetryHost(host: String): Boolean {
            val normalized = host.trim().trimEnd('.').lowercase()
            if (normalized.isEmpty()) return false
            if (TELEMETRY_BLOCKLIST_PREFIXES.any { normalized.startsWith(it) }) return true
            return TELEMETRY_BLOCKLIST_SUFFIXES.any { suffix ->
                normalized == suffix || normalized.endsWith(".$suffix")
            }
        }

        private fun parseIpv4UdpDnsQuery(packet: ByteArray, length: Int): DnsQueryPacket? {
            if (length < 28) return null
            val version = (packet[0].toInt() ushr 4) and 0x0F
            if (version != 4) return null
            val ipHeaderLen = (packet[0].toInt() and 0x0F) * 4
            if (ipHeaderLen < 20 || length < ipHeaderLen + 20) return null
            if ((packet[9].toInt() and 0xFF) != PROTOCOL_UDP) return null

            val dstPort = ((packet[ipHeaderLen + 2].toInt() and 0xFF) shl 8) or
                (packet[ipHeaderLen + 3].toInt() and 0xFF)
            if (dstPort != DNS_PORT) return null

            val dnsStart = ipHeaderLen + 8
            val domain = parseDnsQuestionName(packet, dnsStart + 12, length) ?: return null
            return DnsQueryPacket(domain = domain, ipHeaderLen = ipHeaderLen)
        }

        private fun parseDnsQuestionName(packet: ByteArray, startOffset: Int, length: Int): String? {
            val labels = mutableListOf<String>()
            var offset = startOffset
            while (offset < length) {
                val labelLen = packet[offset].toInt() and 0xFF
                if (labelLen == 0) break
                if (labelLen > 63 || offset + 1 + labelLen > length) return null
                labels.add(String(packet, offset + 1, labelLen, Charsets.US_ASCII))
                offset += 1 + labelLen
            }
            return if (labels.isEmpty()) null else labels.joinToString(".")
        }

        /** Synthesizes an IPv4/UDP DNS NXDOMAIN response swapping source/destination addresses. */
        private fun buildNxdomainResponse(request: ByteArray, length: Int, ipHeaderLen: Int): ByteArray? {
            val dnsStart = ipHeaderLen + 8
            if (length < dnsStart + 12) return null
            val response = request.copyOf(length)

            // Swap IPv4 source (12..15) and destination (16..19).
            for (i in 0 until 4) {
                val tmp = response[12 + i]
                response[12 + i] = response[16 + i]
                response[16 + i] = tmp
            }
            // Swap UDP source and destination ports.
            for (i in 0 until 2) {
                val tmp = response[ipHeaderLen + i]
                response[ipHeaderLen + i] = response[ipHeaderLen + 2 + i]
                response[ipHeaderLen + 2 + i] = tmp
            }
            // Zero UDP checksum (valid in IPv4) and set DNS QR=1, RA=1, RCODE=3 (NXDOMAIN).
            response[ipHeaderLen + 6] = 0
            response[ipHeaderLen + 7] = 0
            response[dnsStart + 2] = ((response[dnsStart + 2].toInt() and 0xFF) or 0x80).toByte()
            response[dnsStart + 3] = 0x83.toByte()
            recomputeIpv4Checksum(response, ipHeaderLen)
            return response
        }

        private fun recomputeIpv4Checksum(packet: ByteArray, ipHeaderLen: Int) {
            packet[10] = 0
            packet[11] = 0
            var sum = 0
            var i = 0
            while (i < ipHeaderLen) {
                val word = ((packet[i].toInt() and 0xFF) shl 8) or (packet[i + 1].toInt() and 0xFF)
                sum += word
                i += 2
            }
            while ((sum ushr 16) != 0) {
                sum = (sum and 0xFFFF) + (sum ushr 16)
            }
            val checksum = sum.inv() and 0xFFFF
            packet[10] = (checksum ushr 8).toByte()
            packet[11] = (checksum and 0xFF).toByte()
        }
    }
}
