/*
 * Copyright 2018-2026 SIP3.IO, Corp.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package io.sip3.salto.ce.decoder

import io.github.oshai.kotlinlogging.KotlinLogging
import io.micrometer.core.instrument.Counter
import io.netty.buffer.ByteBufUtil
import io.sip3.commons.PacketTypes
import io.sip3.commons.micrometer.Metrics
import io.sip3.commons.util.IpUtil
import io.sip3.commons.vertx.annotations.Instance
import io.sip3.commons.vertx.util.byteBuf
import io.sip3.commons.vertx.util.localSend
import io.sip3.salto.ce.RoutesCE
import io.sip3.salto.ce.domain.Address
import io.sip3.salto.ce.domain.Packet
import io.vertx.core.AbstractVerticle
import io.vertx.core.buffer.Buffer
import java.io.ByteArrayInputStream
import java.util.zip.InflaterInputStream

/**
 * Decodes packets in SIP3 protocol
 */
@Instance
class Decoder : AbstractVerticle() {

    private val logger = KotlinLogging.logger {}

    companion object {

        const val HEADER_LENGTH = 4
    }

    private lateinit var packetsDecoded: Counter

    override fun start() {
        packetsDecoded = Metrics.counter(vertx, "packets_decoded", mapOf("proto" to "sip3"))
        vertx.eventBus().localConsumer<Pair<Address, Buffer>>(RoutesCE.sip3) { event ->
            val (sender, buffer) = event.body()
            try {
                decode(sender, buffer)
            } catch (e: Exception) {
                logger.error(e) { "Decoder 'decode()' failed."}
                logger.debug { "Packet buffer:\n${ByteBufUtil.prettyHexDump(buffer.byteBuf())}" }
            }
        }
    }

    private fun decode(sender: Address, buffer: Buffer) {
        require(buffer.length() >= HEADER_LENGTH + 2) { "SIP3 header is truncated" }
        var offset = HEADER_LENGTH

        // Protocol Version
        val protocolVersion = buffer.getByte(offset++)

        val packets = when (protocolVersion.toInt()) {
            2 -> {
                val compressed = (buffer.getByte(offset++).toInt() == 1)
                if (compressed) {
                    val payload = buffer.slice(offset, buffer.length()).bytes
                    InflaterInputStream(ByteArrayInputStream(payload)).use { inflater ->
                        val maxDecodedSize = 8 * 1024 * 1024
                    val output = java.io.ByteArrayOutputStream()
                    val chunk = ByteArray(8192)
                    var total = 0
                    while (true) {
                        val count = inflater.read(chunk)
                        if (count < 0) break
                        total += count
                        require(total <= maxDecodedSize) { "SIP3 decompressed payload exceeds $maxDecodedSize bytes" }
                        output.write(chunk, 0, count)
                    }
                    decode(Buffer.buffer(output.toByteArray()))
                    }
                } else {
                    decode(buffer.slice(offset, buffer.length()))
                }
            }
            else -> throw IllegalArgumentException("Unsupported protocol version. Version: $protocolVersion")
        }

        packetsDecoded.increment(packets.size.toDouble())
        vertx.eventBus().localSend(RoutesCE.router, Pair(sender, packets))
    }

    private fun decode(buffer: Buffer): List<Packet> {
        val packets = mutableListOf<Packet>()

        var offset = 0
        while (offset < buffer.length()) {
            require(buffer.length() - offset >= 4) { "Truncated SIP3 packet header at $offset" }
            var packetOffset = offset
            // Packet Type
            val packetType = buffer.getByte(packetOffset)
            // Packet Version
            packetOffset += 1
            val packetVersion = buffer.getByte(packetOffset)

            if ((packetType != PacketTypes.SIP3 && packetType != PacketTypes.RAW) || packetVersion.toInt() != 1) {
                throw IllegalArgumentException("Unknown SIP3 packet type or version. Type: $packetType, Version: $packetVersion")
            }

            var millis: Long? = null
            var nanos: Int? = null
            var srcAddr: ByteArray? = null
            var dstAddr: ByteArray? = null
            var srcPort: Int? = null
            var dstPort: Int? = null
            var protocolCode: Byte? = null
            var payload: ByteArray? = null

            // Packet Length
            packetOffset += 1
            val packetLength = buffer.getUnsignedShort(packetOffset)

            packetOffset += 2
            require(packetLength >= 4 && packetLength <= buffer.length() - offset) {
                "Invalid SIP3 packet length $packetLength at offset $offset"
            }
            while (packetOffset < offset + packetLength) {
                require(offset + packetLength - packetOffset >= 3) { "Truncated SIP3 field header" }
                // Type
                val type = buffer.getByte(packetOffset)
                // Length
                packetOffset += 1
                val length = buffer.getUnsignedShort(packetOffset) - 3
                // Value
                packetOffset += 2
                require(length >= 0 && length <= offset + packetLength - packetOffset) {
                    "Invalid SIP3 field length $length at offset $packetOffset"
                }
                when (type.toInt()) {
                    1 -> millis = buffer.getLong(packetOffset)
                    2 -> nanos = buffer.getInt(packetOffset)
                    3 -> srcAddr = buffer.getBytes(packetOffset, packetOffset + length)
                    4 -> dstAddr = buffer.getBytes(packetOffset, packetOffset + length)
                    5 -> srcPort = buffer.getUnsignedShort(packetOffset)
                    6 -> dstPort = buffer.getUnsignedShort(packetOffset)
                    7 -> protocolCode = buffer.getByte(packetOffset)
                    8 -> payload = buffer.getBytes(packetOffset, packetOffset + length)
                }
                packetOffset += length
            }

            val packet = Packet().apply {
                this.createdAt = millis!!
                this.nanos = nanos!!
                this.type = packetType
                this.payload = payload!!

                if (packetType == PacketTypes.SIP3) {
                    this.srcAddr = Address().apply {
                        addr = IpUtil.convertToString(srcAddr!!)
                        port = srcPort!!
                    }
                    this.dstAddr = Address().apply {
                        addr = IpUtil.convertToString(dstAddr!!)
                        port = dstPort!!
                    }

                    this.protocolCode = protocolCode!!
                }

                this.source = "sip3"
            }

            packets.add(packet)

            offset += packetLength
        }

        return packets
    }
}
