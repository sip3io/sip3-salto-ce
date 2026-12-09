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
import io.micrometer.core.instrument.Counter
import io.sip3.commons.micrometer.Metrics
import io.sip3.commons.vertx.util.localSend
import io.sip3.salto.ce.RoutesCE
import io.sip3.salto.ce.domain.Address
import io.sip3.salto.ce.domain.Component
import io.vertx.core.AbstractVerticle
import io.vertx.core.buffer.Buffer

/**
 * Abstract server that retrieves SIP3 and HEP3 packets
 */
abstract class AbstractServer : AbstractVerticle() {

    private val logger = KotlinLogging.logger {}

    companion object {

        const val PROTO_SIP3 = "SIP3"
        const val PROTO_HEP3 = "HEP3"
        val PROTO_HEP2 = byteArrayOf(0x02, 0x10, 0x02)
    }

    private lateinit var packetsReceived: Counter
    private lateinit var packetsRejected: Counter
    private var components = mutableSetOf<String>()
    open var componentLimit = 2

    override fun start() {
        packetsReceived = Metrics.counter(vertx, "packets_received", mapOf("proto" to protoTag))
        packetsRejected = Metrics.counter(vertx, "packets_rejected", mapOf("proto" to protoTag, "reason" to "unregistered_captain"))

        vertx.eventBus().localConsumer<Pair<Component, String>>(RoutesCE.component) { event ->
            val (component, eventType) = event.body()
            handle(component, eventType)
        }

        readConfig()
        startServer()
    }

    abstract fun readConfig()

    abstract fun startServer()
    abstract val protoTag: String

    open fun handle(component: Component, eventType: String) {
        if (component.type != Component.TYPE_CAPTAIN) return

        val addr = component.uri.host
        when (eventType) {
            Component.EVENT_ADDED -> if (components.size < componentLimit) components.add(addr)
            Component.EVENT_EXPIRED -> components.remove(addr)
            else -> logger.debug { "Unknown event type $eventType for component $component" }
        }
    }

    open fun onRawPacket(sender: Address, buffer: Buffer) {
        packetsReceived.increment()

        if (buffer.length() < 4) return

        // SIP3 and HEP3
        when (buffer.getString(0, 4)) {
            PROTO_SIP3 -> if (sender.addr in components) {
                vertx.eventBus().localSend(RoutesCE.sip3, Pair(sender, buffer))
            } else {
                packetsRejected.increment()
                logger.debug { "Dropping SIP3 packet from unregistered Captain: ${sender.addr}" }
            }
            PROTO_HEP3 -> vertx.eventBus().localSend(RoutesCE.hep3, Pair(sender, buffer))
            else -> {
                // HEP2
                val prefix = buffer.getBytes(0, 3)
                if (prefix.contentEquals(PROTO_HEP2)) {
                    vertx.eventBus().localSend(RoutesCE.hep2, Pair(sender, buffer))
                }
            }
        }
    }
}