package dev.sebastiano.ciacola.studio

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.StandardProtocolFamily
import java.net.UnixDomainSocketAddress
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.SelectionKey
import java.nio.channels.Selector
import java.nio.channels.SocketChannel
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit

/** A method call on the session bus. [arguments] can hold texts and 32-bit numbers. */
internal data class BusCall(
    val destination: String,
    val path: String,
    val member: String,
    val arguments: List<Any> = emptyList(),
    val interfaceName: String = destination,
)

/**
 * A small client for D-Bus, the message bus of Linux desktops. It can call methods and see which calls
 * worked, and nothing more. The services drop what a client asked for when its connection closes. That is
 * why a command like `gdbus call` cannot do this job: its connection closes at once.
 *
 * Every wait ends at the deadline, because a service that hangs must not hold a thread for ever.
 */
internal class SessionBus private constructor(
    private val channel: SocketChannel,
    private val selector: Selector,
    private val deadline: Long,
) : AutoCloseable {
    private var lastSerial = 0

    /** Sends [calls] and returns the ones that a service accepted. */
    fun callAll(calls: List<BusCall>): List<BusCall> {
        val waiting = calls.associateBy { ++lastSerial }.toMutableMap()
        val messages = ByteArrayOutputStream()
        waiting.forEach { (serial, call) -> messages.write(encodeCall(serial, call)) }
        send(messages.toByteArray())
        val accepted = mutableListOf<BusCall>()
        while (waiting.isNotEmpty()) {
            // A service that does not answer in time does not undo what the others accepted.
            val answer = runCatching { readAnswer() }.getOrElse { if (accepted.isEmpty()) throw it else return accepted }
            val call = answer.replyTo?.let { waiting.remove(it) } ?: continue
            if (answer.type == METHOD_RETURN) accepted += call
        }
        return accepted
    }

    override fun close() {
        // The socket closes only when it has left the selector too.
        channel.use { selector.close() }
    }

    private fun logIn(uid: Int) {
        // The bus wants the user id as text, and that text as hexadecimal numbers.
        val id = uid.toString().map { "%02x".format(it.code) }.joinToString("")
        send("\u0000AUTH EXTERNAL $id\r\n".toByteArray(Charsets.US_ASCII))
        val answer = StringBuilder()
        while (!answer.endsWith("\r\n")) {
            if (answer.length > MAX_LINE) throw IOException("the session bus sent a login answer that is too long")
            answer.append(read(1).get().toInt().toChar())
        }
        if (!answer.startsWith("OK ")) throw IOException("the session bus refused the login")
        send("BEGIN\r\n".toByteArray(Charsets.US_ASCII))
        // The bus accepts no other message before this one.
        callAll(listOf(BusCall("org.freedesktop.DBus", "/org/freedesktop/DBus", "Hello")))
    }

    private class Answer(val type: Int, val replyTo: Int?)

    private fun readAnswer(): Answer {
        val start = read(FIXED_HEADER)
        val order = if (start.get(0) == LITTLE_ENDIAN) ByteOrder.LITTLE_ENDIAN else ByteOrder.BIG_ENDIAN
        start.order(order)
        val type = start.get(1).toInt()
        val bodySize = start.getInt(BODY_SIZE_OFFSET)
        val fieldsSize = start.getInt(FIELDS_SIZE_OFFSET)
        if (bodySize !in 0..MAX_MESSAGE || fieldsSize !in 0..MAX_MESSAGE) throw IOException("a message on the session bus is too large")
        val fields = read(aligned(fieldsSize, STRUCT_ALIGNMENT)).order(order)
        read(bodySize)
        return Answer(type, replySerial(fields, fieldsSize))
    }

    /** The header fields start at a multiple of 8 in the message, so positions in [fields] align the same. */
    private fun replySerial(fields: ByteBuffer, size: Int): Int? {
        while (fields.position() < size) {
            val code = fields.get().toInt()
            val signature = ByteArray(fields.get().toInt()).also(fields::get).toString(Charsets.US_ASCII)
            fields.get()
            when (signature) {
                "u" -> {
                    fields.position(aligned(fields.position(), INT_ALIGNMENT))
                    val value = fields.getInt()
                    if (code == REPLY_SERIAL) return value
                }
                "s", "o" -> {
                    fields.position(aligned(fields.position(), INT_ALIGNMENT))
                    val length = fields.getInt()
                    fields.position(fields.position() + length + 1)
                }
                "g" -> {
                    val length = fields.get().toInt()
                    fields.position(fields.position() + length + 1)
                }
                else -> return null
            }
            fields.position(aligned(fields.position(), STRUCT_ALIGNMENT).coerceAtMost(fields.limit()))
        }
        return null
    }

    private fun send(bytes: ByteArray) {
        val buffer = ByteBuffer.wrap(bytes)
        while (buffer.hasRemaining()) {
            if (channel.write(buffer) == 0) waitFor(SelectionKey.OP_WRITE)
        }
    }

    private fun read(size: Int): ByteBuffer {
        val buffer = ByteBuffer.allocate(size)
        while (buffer.hasRemaining()) {
            when (channel.read(buffer)) {
                -1 -> throw IOException("the session bus closed the connection")
                0 -> waitFor(SelectionKey.OP_READ)
            }
        }
        return buffer.flip()
    }

    private fun waitFor(operation: Int) {
        channel.keyFor(selector).interestOps(operation)
        val left = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime())
        if (left <= 0) throw IOException("the session bus did not answer in time")
        selector.select(left)
        selector.selectedKeys().clear()
    }

    companion object {
        private const val TIMEOUT_MILLIS = 3_000L

        fun connect(socket: Path, timeoutMillis: Long = TIMEOUT_MILLIS): SessionBus {
            val channel = SocketChannel.open(StandardProtocolFamily.UNIX)
            return try {
                channel.connect(UnixDomainSocketAddress.of(socket))
                channel.configureBlocking(false)
                val selector = Selector.open()
                channel.register(selector, SelectionKey.OP_READ)
                val bus = SessionBus(channel, selector, System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis))
                // The session bus and its socket belong to the user who logged in.
                runCatching { bus.logIn(Files.getAttribute(socket, "unix:uid") as Int) }
                    .onFailure { bus.close() }
                    .getOrThrow()
                bus
            } catch (failure: IOException) {
                channel.close()
                throw failure
            }
        }
    }
}

private const val METHOD_CALL = 1
private const val METHOD_RETURN = 2
private const val PROTOCOL_VERSION = 1

/** Do not start a service for this call: a service that does not run cannot turn the display off. */
private const val NO_AUTO_START = 2
private const val LITTLE_ENDIAN = 'l'.code.toByte()

// Codes of the header fields.
private const val PATH = 1
private const val INTERFACE = 2
private const val MEMBER = 3
private const val REPLY_SERIAL = 5
private const val DESTINATION = 6
private const val SIGNATURE = 8

private const val FIXED_HEADER = 16
private const val BODY_SIZE_OFFSET = 4
private const val FIELDS_SIZE_OFFSET = 12
private const val INT_ALIGNMENT = 4
private const val STRUCT_ALIGNMENT = 8
private const val MAX_LINE = 1_000
private const val MAX_MESSAGE = 1 shl 20

private fun aligned(position: Int, alignment: Int): Int = (position + alignment - 1) / alignment * alignment

private fun encodeCall(serial: Int, call: BusCall): ByteArray {
    val body = MessageWriter()
    call.arguments.forEach { argument ->
        when (argument) {
            is String -> body.text(argument)
            is Int -> body.int(argument)
            else -> error("unsupported argument: ${argument::class}")
        }
    }
    val fields = MessageWriter()
    fields.field(PATH, "o") { text(call.path) }
    fields.field(INTERFACE, "s") { text(call.interfaceName) }
    fields.field(MEMBER, "s") { text(call.member) }
    fields.field(DESTINATION, "s") { text(call.destination) }
    if (call.arguments.isNotEmpty()) {
        val signature = call.arguments.joinToString("") { if (it is String) "s" else "u" }
        fields.field(SIGNATURE, "g") { signature(signature) }
    }
    return MessageWriter().apply {
        byte(LITTLE_ENDIAN.toInt())
        byte(METHOD_CALL)
        byte(NO_AUTO_START)
        byte(PROTOCOL_VERSION)
        int(body.size)
        int(serial)
        int(fields.size)
        bytes(fields.toByteArray())
        align(STRUCT_ALIGNMENT)
        bytes(body.toByteArray())
    }.toByteArray()
}

/** Writes values the way D-Bus wants them: numbers start at a multiple of their size. */
private class MessageWriter {
    private val out = ByteArrayOutputStream()
    val size: Int get() = out.size()

    fun byte(value: Int) = out.write(value)

    fun bytes(value: ByteArray) = out.write(value, 0, value.size)

    fun align(alignment: Int) = repeat(aligned(size, alignment) - size) { byte(0) }

    fun int(value: Int) {
        align(INT_ALIGNMENT)
        repeat(Int.SIZE_BYTES) { byte(value ushr (it * Byte.SIZE_BITS)) }
    }

    fun text(value: String) {
        val encoded = value.toByteArray(Charsets.UTF_8)
        int(encoded.size)
        bytes(encoded)
        byte(0)
    }

    fun signature(value: String) {
        byte(value.length)
        bytes(value.toByteArray(Charsets.US_ASCII))
        byte(0)
    }

    fun field(code: Int, type: String, value: MessageWriter.() -> Unit) {
        align(STRUCT_ALIGNMENT)
        byte(code)
        signature(type)
        value()
    }

    fun toByteArray(): ByteArray = out.toByteArray()
}
