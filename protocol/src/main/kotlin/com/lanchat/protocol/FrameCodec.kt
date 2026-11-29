package com.lanchat.protocol

import java.nio.charset.Charset
import java.nio.charset.StandardCharsets

/**
 * 手写扁平 JSON 编解码。协议层因此保持零运行时依赖（R1 + development.md §2）。
 *
 * 错误策略（design.md D6 / review.md §3.1）：
 * - [encode] 遇到非法报文或超出单包上限返回 null，不抛异常；
 * - [decode] 任何解析失败、版本不符、缺字段、超长正文均返回 null，不抛异常。
 */
object FrameCodec {

    private val UTF8: Charset = StandardCharsets.UTF_8

    fun encode(frame: Frame): ByteArray? {
        if (!validate(frame)) return null

        val json = buildString(160) {
            append('{')
            appendField("v", frame.v.toString(), first = true)
            appendField("type", frame.type.name)
            appendField("from", frame.from)
            appendField("ts", frame.ts.toString())
            when (frame.type) {
                FrameType.DATA -> {
                    appendField("msgId", frame.msgId!!)
                    appendField("seq", frame.seq.toString())
                    appendField("body", frame.body!!)
                }

                FrameType.ACK -> appendField("ackMsgId", frame.ackMsgId!!)
                FrameType.HELLO -> frame.name?.let { appendField("name", it) }
                FrameType.PING, FrameType.PONG -> Unit
            }
            append('}')
        }

        val bytes = json.toByteArray(UTF8)
        return if (bytes.size <= Protocol.MAX_PACKET_BYTES) bytes else null
    }

    fun decode(bytes: ByteArray, length: Int = bytes.size): Frame? {
        if (length <= 0 || length > bytes.size) return null
        if (length > Protocol.MAX_PACKET_BYTES) return null
        // UTF-8 解码不会抛异常，坏字节会被替换为 U+FFFD，后续字段校验会拒绝。
        return decode(String(bytes, 0, length, UTF8))
    }

    fun decode(text: String): Frame? {
        if (text.isBlank() || text.toByteArray(UTF8).size > Protocol.MAX_PACKET_BYTES) return null
        val fields = try {
            FlatJson.parseObject(text)
        } catch (_: Exception) {
            return null
        } ?: return null

        val v = fields["v"]?.asIntOrNull() ?: return null
        if (v != Protocol.VERSION) return null

        val type = fields["type"]?.asStringOrNull()?.let(FrameType::fromWire) ?: return null
        val from = fields["from"]?.asStringOrNull() ?: return null
        if (from.isBlank() || from.length > Protocol.MAX_ID_CHARS) return null

        val ts = fields["ts"]?.asLongOrNull() ?: 0L
        if (ts < 0) return null

        val frame = when (type) {
            FrameType.DATA -> {
                val msgId = fields["msgId"]?.asStringOrNull() ?: return null
                val body = fields["body"]?.asStringOrNull() ?: return null
                val seq = fields["seq"]?.asLongOrNull() ?: return null
                if (msgId.isBlank() || msgId.length > Protocol.MAX_ID_CHARS) return null
                if (seq <= 0L) return null
                if (body.isEmpty() || charCount(body) > Protocol.MAX_BODY_CHARS) return null
                Frame(type = type, from = from, msgId = msgId, seq = seq, ts = ts, body = body)
            }

            FrameType.ACK -> {
                val ackMsgId = fields["ackMsgId"]?.asStringOrNull() ?: return null
                if (ackMsgId.isBlank() || ackMsgId.length > Protocol.MAX_ID_CHARS) return null
                Frame(type = type, from = from, ts = ts, ackMsgId = ackMsgId)
            }

            FrameType.HELLO -> {
                val name = fields["name"]?.asStringOrNull()
                if (name != null && (name.isBlank() || name.length > Protocol.MAX_NAME_CHARS)) return null
                Frame(type = type, from = from, ts = ts, name = name)
            }

            FrameType.PING, FrameType.PONG ->
                Frame(type = type, from = from, ts = ts)
        }

        return frame
    }

    /** 正文长度按码点计，"300 字"中含 emoji 也算一个。 */
    fun charCount(text: String): Int = text.codePointCount(0, text.length)

    private fun validate(frame: Frame): Boolean {
        if (frame.v != Protocol.VERSION) return false
        if (frame.from.isBlank() || frame.from.length > Protocol.MAX_ID_CHARS) return false
        if (frame.ts < 0) return false
        return when (frame.type) {
            FrameType.DATA -> {
                val msgId = frame.msgId
                val body = frame.body
                msgId != null && msgId.isNotBlank() && msgId.length <= Protocol.MAX_ID_CHARS &&
                    frame.seq > 0L &&
                    body != null && body.isNotEmpty() && charCount(body) <= Protocol.MAX_BODY_CHARS
            }

            FrameType.ACK -> !frame.ackMsgId.isNullOrBlank() && frame.ackMsgId.length <= Protocol.MAX_ID_CHARS
            FrameType.HELLO ->
                frame.name == null ||
                    (frame.name.isNotBlank() && frame.name.length <= Protocol.MAX_NAME_CHARS)
            FrameType.PING, FrameType.PONG -> true
        }
    }

    private fun StringBuilder.appendField(name: String, value: String, first: Boolean = false) {
        if (!first) append(',')
        append('"').append(name).append('"').append(':')
        appendString(value)
    }

    private fun StringBuilder.appendString(value: String) {
        append('"')
        for (ch in value) {
            when (ch) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                '\b' -> append("\\b")
                '\u000C' -> append("\\f")
                else -> {
                    if (ch < ' ') {
                        append("\\u")
                        append(ch.code.toString(16).padStart(4, '0'))
                    } else {
                        append(ch)
                    }
                }
            }
        }
        append('"')
    }
}

/**
 * 极简 JSON：只接受扁平对象，值只允许字符串、整数、布尔与 null。
 * 嵌套结构、数组、浮点一律视为非法报文（返回 null），满足"坏包不抛异常"。
 */
internal object FlatJson {

    sealed interface Value {
        fun asStringOrNull(): String?
        fun asIntOrNull(): Int?
        fun asLongOrNull(): Long?
    }

    private data class Str(val value: String) : Value {
        override fun asStringOrNull(): String = value
        override fun asIntOrNull(): Int? = value.toIntOrNull()
        override fun asLongOrNull(): Long? = value.toLongOrNull()
    }

    private data class Num(val raw: String) : Value {
        override fun asStringOrNull(): String = raw
        override fun asIntOrNull(): Int? = raw.toIntOrNull()
        override fun asLongOrNull(): Long? = raw.toLongOrNull()
    }

    fun parseObject(text: String): Map<String, Value>? {
        val parser = Parser(text)
        return try {
            parser.parse()
        } catch (_: ParseException) {
            null
        } catch (_: Exception) {
            null
        }
    }

    private class ParseException : Exception()

    private class Parser(private val s: String) {
        private var i = 0

        fun parse(): Map<String, Value>? {
            skipWs()
            if (!consume('{')) throw ParseException()
            val map = LinkedHashMap<String, Value>()
            skipWs()
            if (consume('}')) {
                finish()
                return map
            }
            while (true) {
                skipWs()
                val key = readString()
                skipWs()
                if (!consume(':')) throw ParseException()
                skipWs()
                val value = readValue()
                // 重复键视为非法报文：不同解析器对"后者覆盖"的处理不一致，会被用来绕过校验。
                if (map.put(key, value) != null) throw ParseException()
                skipWs()
                if (consume(',')) continue
                if (consume('}')) break
                throw ParseException()
            }
            finish()
            return map
        }

        private fun finish() {
            skipWs()
            if (i != s.length) throw ParseException()
        }

        private fun skipWs() {
            while (i < s.length && s[i].isWhitespace()) i++
        }

        private fun consume(c: Char): Boolean {
            if (i < s.length && s[i] == c) {
                i++
                return true
            }
            return false
        }

        private fun readValue(): Value {
            if (i >= s.length) throw ParseException()
            return when (s[i]) {
                '"' -> Str(readString())
                't' -> {
                    expect("true"); Num("1")
                }

                'f' -> {
                    expect("false"); Num("0")
                }

                'n' -> {
                    expect("null"); Str("")
                }

                else -> readNumber()
            }
        }

        private fun expect(word: String) {
            if (!s.startsWith(word, i)) throw ParseException()
            i += word.length
        }

        private fun readNumber(): Value {
            val start = i
            if (i < s.length && (s[i] == '-' || s[i] == '+')) i++
            var digits = 0
            while (i < s.length && s[i].isDigit()) {
                i++
                digits++
            }
            if (digits == 0) throw ParseException()
            if (i < s.length && (s[i] == '.' || s[i] == 'e' || s[i] == 'E')) throw ParseException()
            return Num(s.substring(start, i))
        }

        private fun readString(): String {
            if (!consume('"')) throw ParseException()
            val sb = StringBuilder()
            while (true) {
                if (i >= s.length) throw ParseException()
                val c = s[i++]
                when (c) {
                    '"' -> return sb.toString()
                    '\\' -> {
                        if (i >= s.length) throw ParseException()
                        when (val esc = s[i++]) {
                            '"' -> sb.append('"')
                            '\\' -> sb.append('\\')
                            '/' -> sb.append('/')
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000C')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'u' -> {
                                if (i + 4 > s.length) throw ParseException()
                                val hex = s.substring(i, i + 4)
                                i += 4
                                val code = hex.toIntOrNull(16) ?: throw ParseException()
                                sb.append(code.toChar())
                            }

                            else -> throw ParseException()
                        }
                    }

                    else -> {
                        if (c < ' ') throw ParseException()
                        sb.append(c)
                    }
                }
            }
        }
    }
}
