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

import io.sip3.commons.vertx.test.VertxTest
import io.sip3.commons.vertx.util.localSend
import io.sip3.salto.ce.RoutesCE
import io.sip3.salto.ce.domain.Address
import io.sip3.salto.ce.domain.Component
import io.vertx.core.buffer.Buffer
import io.vertx.core.json.JsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.net.URI
import java.nio.charset.Charset

class AbstractServerTest : VertxTest() {

    companion object {

        const val MESSAGE_1 = "SIP3 is awesome!"
        const val MESSAGE_2 = "HEP3 is awesome!"
        val MESSAGE_3 = byteArrayOf(0x02, 0x10, 0x02, 0x42).toString(Charset.defaultCharset())
    }

    @Test
    fun `Handle SIP3 Packet from server`() {
        runTest(
            deploy = {
                vertx.deployTestVerticle(ServerTestImpl::class, JsonObject().apply {
                    put("a", "value1")
                    put("b", "value2")
                    put("message", MESSAGE_1)
                })
            },
            execute = {
                val component = Component("test", "test", "captain").apply {
                    uri = URI("http://127.0.1.2:3457")
                }
                vertx.eventBus().localSend(RoutesCE.component, Pair(component, Component.EVENT_ADDED))
            },
            assert = {
                vertx.eventBus().consumer<Pair<Address, Buffer>>(RoutesCE.sip3) { event ->
                    val (sender, buffer) = event.body()
                    context.verify {
                        assertEquals("127.0.1.2", sender.addr)
                        assertEquals(3458, sender.port)
                        assertEquals("$MESSAGE_1-value1-value2", buffer.toString())
                    }
                    context.completeNow()
                }
            }
        )
    }

    @Test
    fun `Handle HEP3 Packet from server`() {
        runTest(
            deploy = {
                vertx.deployTestVerticle(ServerTestImpl::class, JsonObject().apply {
                    put("a", "value1")
                    put("b", "value2")
                    put("message", MESSAGE_2)
                })
            },
            execute = {
                val component = Component("test", "test", "captain").apply {
                    uri = URI("http://127.0.1.2:3457")
                }
                vertx.eventBus().localSend(RoutesCE.component, Pair(component, Component.EVENT_ADDED))
            },
            assert = {
                vertx.eventBus().consumer<Pair<Address, Buffer>>(RoutesCE.hep3) { event ->
                    val (sender, buffer) = event.body()
                    context.verify {
                        assertEquals("127.0.1.2", sender.addr)
                        assertEquals(3458, sender.port)
                        assertEquals("$MESSAGE_2-value1-value2", buffer.toString())
                    }
                    context.completeNow()
                }
            }
        )
    }

    @Test
    fun `Handle HEP2 Packet from server`() {
        runTest(
            deploy = {
                vertx.deployTestVerticle(ServerTestImpl::class, JsonObject().apply {
                    put("a", "value1")
                    put("b", "value2")
                    put("message", MESSAGE_3)
                })
            },
            execute = {
                val component = Component("test", "test", "captain").apply {
                    uri = URI("http://127.0.1.2:3457")
                }
                vertx.eventBus().localSend(RoutesCE.component, Pair(component, Component.EVENT_ADDED))
            },
            assert = {
                vertx.eventBus().consumer<Pair<Address, Buffer>>(RoutesCE.hep2) { event ->
                    val (sender, buffer) = event.body()
                    context.verify {
                        assertEquals("127.0.1.2", sender.addr)
                        assertEquals(3458, sender.port)
                        assertEquals("$MESSAGE_3-value1-value2", buffer.toString())
                    }
                    context.completeNow()
                }
            }
        )
    }

    @Test
    fun `Restrict SIP3 packet by IP`() {
        runTest(
            deploy = {
                vertx.deployTestVerticle(ServerTestImpl::class, JsonObject().apply {
                    put("a", "value1")
                    put("b", "value2")
                    put("message", MESSAGE_1)
                    put("delay", 200L)
                })
            },
            execute = {
                val component1 = Component("component1_1", "component1", "captain").apply {
                    uri = URI("http://127.0.1.2:3457")
                }
                val component2 = Component("component1_2", "component1", "captain").apply {
                    uri = URI("http://127.0.1.2:3458")
                }
                val component3 = Component("component3", "component3", "captain").apply {
                    uri = URI("http://127.0.1.1:3458")
                }

                vertx.eventBus().localSend(RoutesCE.component, Pair(component1, Component.EVENT_ADDED))
                vertx.eventBus().localSend(RoutesCE.component, Pair(component2, Component.EVENT_ADDED))
                vertx.eventBus().localSend(RoutesCE.component, Pair(component3, "unknown_event"))
                vertx.eventBus().localSend(RoutesCE.component, Pair(component1, Component.EVENT_EXPIRED))

            },
            assert = {
                vertx.eventBus().consumer<Pair<Address, Buffer>>(RoutesCE.sip3) { event ->
                    val (sender, buffer) = event.body()
                    context.verify {
                        assertEquals("127.0.1.2", sender.addr)
                        assertEquals(3458, sender.port)
                        assertEquals("$MESSAGE_1-value1-value2", buffer.toString())
                    }
                    context.completeNow()
                }
            }
        )
    }
}

class ServerTestImpl : AbstractServer() {

    lateinit var a: String
    lateinit var b: String
    lateinit var message: String
    var delay = 100L

    lateinit var server: String

    override val protoTag = "test"

    override fun readConfig() {
        a = config().getString("a")
        b = config().getString("b")
        message = config().getString("message")
        config().getLong("delay")?.let { delay = it }
    }

    override fun startServer() {
        server = "SomeServer-$a-$b"

        val address = Address().apply {
            addr = "127.0.1.2"
            port = 3458
        }
        vertx.setPeriodic(delay, 100L) {
            onRawPacket(address, Buffer.buffer("$message-$a-$b"))
        }
    }
}