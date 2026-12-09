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

package io.sip3.salto.ce.server

import io.github.oshai.kotlinlogging.KotlinLogging
import io.netty.buffer.ByteBufUtil
import io.sip3.commons.transport.Sip3ZstdStream
import io.vertx.core.buffer.Buffer
import io.vertx.core.net.NetSocket
import io.sip3.commons.vertx.annotations.ConditionalOnProperty
import io.sip3.commons.vertx.annotations.Instance
import io.sip3.commons.vertx.util.byteBuf
import io.sip3.salto.ce.domain.Address
import io.vertx.core.net.NetServerOptions
import io.vertx.core.parsetools.RecordParser
import java.net.URI

/**
 * Retrieves SIP3 and HEP3 packets via TCP
 */
@ConditionalOnProperty(pointer = "/server", matcher = ".*: ?\"?tcp://.*")
@Instance(worker = true)
open class TcpServer : AbstractServer() {

    private val logger = KotlinLogging.logger {}

    private lateinit var uri: URI
    private var bufferSize: Int? = null
    private var stream = false
    private var delimiter = "\r\n\r\n3PIS\r\n\r\n"

    override val protoTag = "tcp"

    override fun readConfig() {
        config().getJsonObject("server")?.let { server ->
            val config = server.getJsonObject("tcp") ?: server
            uri = URI(config.getString("uri") ?: throw IllegalArgumentException("uri"))
            bufferSize = config.getInteger("buffer_size")
            stream = config.getBoolean("stream", false)
            if (stream) require(config.getString("compression", "zstd") == "zstd") { "Streaming transport requires zstd" }
            config.getString("delimiter")?.let { delimiter = it }
        }
    }

    override fun startServer() {
        val options = tcpConnectionOptions()
        vertx.createNetServer(options)
            .connectHandler { socket ->
                val sender = Address().apply {
                    addr = socket.remoteAddress().host()
                    port = socket.remoteAddress().port()
                }
                logger.debug { "TCP connection established from $sender" }

                if (stream) {
                    startStream(socket, sender)
                    return@connectHandler
                }

                val parser = RecordParser.newDelimited(delimiter) { buffer ->
                    try {
                        onRawPacket(sender, buffer)
                    } catch (e: Exception) {
                        logger.error(e) { "Server 'onRawPacket()' failed." }
                        logger.debug { "Sender: $sender, buffer: ${ByteBufUtil.prettyHexDump(buffer.byteBuf())}" }
                    }
                }

                socket.handler { buffer ->
                    try {
                        parser.handle(buffer)
                    } catch (e: Exception) {
                        logger.error(e) { "RecordParser 'handle()' failed." }
                        logger.debug { "Sender: $sender, buffer: ${ByteBufUtil.prettyHexDump(buffer.byteBuf())}" }
                    }
                }
            }
            .listen(uri.port, uri.host)
            .onFailure { t ->
                logger.error(t) { "TCP connection failed. URI: $uri" }
                throw t
            }
            .onSuccess { logger.info { "Listening on $uri" } }
    }

    private fun startStream(socket: NetSocket, sender: Address) {
        val decompressor = try {
            Sip3ZstdStream.Decompressor()
        } catch (e: Throwable) {
            logger.error(e) { "Unable to initialize Zstd stream from $sender" }
            socket.close()
            return
        }
        val records = Sip3ZstdStream.Records()
        var closed = false
        fun closeStream() {
            if (closed) return
            closed = true
            decompressor.close()
        }
        socket.closeHandler {
            if (records.pendingBytes > 0) logger.debug { "Discarding incomplete SIP3 record from $sender" }
            closeStream()
        }
        socket.exceptionHandler { e ->
            logger.error(e) { "TCP Zstd stream failed from $sender" }
            closeStream()
            socket.close()
        }
        socket.handler { input ->
            if (!closed) {
                try {
                    // Reconstruct the legacy SIP3 v2 envelope only locally.
                    // The existing registration checks and Decoder stay unchanged.
                    var batch = Buffer.buffer().appendString("SIP3").appendByte(2.toByte()).appendByte(0.toByte())
                    fun flush() {
                        if (batch.length() > 6) {
                            onRawPacket(sender, batch)
                            batch = Buffer.buffer().appendString("SIP3").appendByte(2.toByte()).appendByte(0.toByte())
                        }
                    }
                    decompressor.accept(input.bytes) { chunk, size ->
                        records.accept(chunk, size) { record ->
                            if (batch.length() + record.size > Sip3ZstdStream.BATCH_BYTES + 6) flush()
                            batch.appendBytes(record)
                        }
                    }
                    flush()
                } catch (e: Exception) {
                    logger.error(e) { "Invalid TCP Zstd stream from $sender" }
                    closeStream()
                    socket.close()
                }
            }
        }
    }

    open fun tcpConnectionOptions(): NetServerOptions {
        return NetServerOptions().apply {
            bufferSize?.let { receiveBufferSize = it }
        }
    }
}