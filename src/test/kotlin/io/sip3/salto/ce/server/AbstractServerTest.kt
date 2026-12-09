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
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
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
                        assertEquals(3456, sender.port)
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
                        assertEquals(3456, sender.port)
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
                        assertEquals(3456, sender.port)
                        assertEquals("$MESSAGE_3-value1-value2", buffer.toString())
                    }
                    context.completeNow()
                }
            }
        )
    }
    private fun captain(deploymentId: String, host: String) =
        Component(deploymentId, deploymentId, Component.TYPE_CAPTAIN).apply {
            uri = URI("tcp://$host:15090")
        }

    @Test
    fun `Expired old deployment does not revoke replacement using same IP`() {
        val server = ServerTestImpl()
        val previous = captain("old", "198.19.4.24")
        val replacement = captain("new", "198.19.4.24")

        server.handle(previous, Component.EVENT_ADDED)
        server.handle(replacement, Component.EVENT_ADDED)
        server.handle(previous, Component.EVENT_EXPIRED)

        assertTrue(server.isRegisteredCaptain("198.19.4.24"))

        server.handle(replacement, Component.EVENT_EXPIRED)
        assertFalse(server.isRegisteredCaptain("198.19.4.24"))
    }

    @Test
    fun `Repeated heartbeat does not increment authorization references`() {
        val server = ServerTestImpl()
        val component = captain("active", "198.19.4.24")

        repeat(5) { server.handle(component, Component.EVENT_ADDED) }
        assertTrue(server.isRegisteredCaptain("198.19.4.24"))

        server.handle(component, Component.EVENT_EXPIRED)
        assertFalse(server.isRegisteredCaptain("198.19.4.24"))
    }

    @Test
    fun `Re-registration heals an expired local authorization`() {
        val server = ServerTestImpl()
        val component = captain("active", "198.19.4.24")

        server.handle(component, Component.EVENT_ADDED)
        server.handle(component, Component.EVENT_EXPIRED)
        assertFalse(server.isRegisteredCaptain("198.19.4.24"))

        server.handle(component, Component.EVENT_ADDED)
        assertTrue(server.isRegisteredCaptain("198.19.4.24"))
    }

    @Test
    fun `CE limit counts distinct addresses and allows duplicate deployments`() {
        val server = ServerTestImpl().apply { componentLimit = 2 }
        val first = captain("one", "198.19.4.24")
        val duplicate = captain("two", "198.19.4.24")
        val second = captain("three", "198.19.4.25")
        val rejected = captain("four", "198.19.4.26")

        server.handle(first, Component.EVENT_ADDED)
        server.handle(duplicate, Component.EVENT_ADDED)
        server.handle(second, Component.EVENT_ADDED)
        server.handle(rejected, Component.EVENT_ADDED)

        assertTrue(server.isRegisteredCaptain("198.19.4.24"))
        assertTrue(server.isRegisteredCaptain("198.19.4.25"))
        assertFalse(server.isRegisteredCaptain("198.19.4.26"))

        server.handle(first, Component.EVENT_EXPIRED)
        assertTrue(server.isRegisteredCaptain("198.19.4.24"))
        server.handle(duplicate, Component.EVENT_EXPIRED)
        assertFalse(server.isRegisteredCaptain("198.19.4.24"))

        server.handle(rejected, Component.EVENT_ADDED)
        assertTrue(server.isRegisteredCaptain("198.19.4.26"))
    }

    @Test
    fun `Stale expiration cannot remove the new address of same deployment`() {
        val server = ServerTestImpl()
        val previous = captain("same", "198.19.4.24")
        val moved = captain("same", "198.19.4.25")

        server.handle(previous, Component.EVENT_ADDED)
        server.handle(moved, Component.EVENT_ADDED)
        server.handle(previous, Component.EVENT_EXPIRED)

        assertFalse(server.isRegisteredCaptain("198.19.4.24"))
        assertTrue(server.isRegisteredCaptain("198.19.4.25"))

        server.handle(moved, Component.EVENT_EXPIRED)
        assertFalse(server.isRegisteredCaptain("198.19.4.25"))
    }

}

class ServerTestImpl : AbstractServer() {

    lateinit var a: String
    lateinit var b: String
    lateinit var message: String

    lateinit var server: String

    override val protoTag = "test"

    override fun readConfig() {
        a = config().getString("a")
        b = config().getString("b")
        message = config().getString("message")
    }

    override fun startServer() {
        server = "SomeServer-$a-$b"

        val address = Address().apply {
            addr = "127.0.1.2"
            port = 3456
        }
        vertx.setPeriodic(100L, 100L) {
            onRawPacket(address, Buffer.buffer("$message-$a-$b"))
        }
    }
}