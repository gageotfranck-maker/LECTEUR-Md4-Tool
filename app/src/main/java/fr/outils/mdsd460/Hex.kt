package fr.outils.mdsd460

object Hex {

    fun toHex(bytes: ByteArray, separator: String = " "): String =
        bytes.joinToString(separator) { "%02X".format(it.toInt() and 0xFF) }

    /** Accepte "01 02 0A", "01020a", "0x01,0x02", "01:02"... */
    fun parse(input: String): ByteArray {
        val clean = input.replace(Regex("0[xX]"), "").replace(Regex("[\\s:,;\\-]"), "")
        require(clean.all { it in '0'..'9' || it.uppercaseChar() in 'A'..'F' }) { "Caractère non hexadécimal" }
        require(clean.length % 2 == 0) { "Nombre de caractères hexa impair" }
        return ByteArray(clean.length / 2) { clean.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
    }

    /** Texte → octets (Latin-1 : 1 caractère = 1 octet, comme les CHAR/STRING S7). */
    fun textToBytes(text: String): ByteArray {
        val bad = text.firstOrNull { it.code > 0xFF }
        require(bad == null) { "Caractère non supporté : '$bad'" }
        return text.toByteArray(Charsets.ISO_8859_1)
    }

    /** Vidage lisible : adresse décimale, 8 octets hexa, puis ASCII. */
    fun dump(data: ByteArray, baseAddress: Int = 0, perLine: Int = 8): String {
        val sb = StringBuilder()
        var i = 0
        while (i < data.size) {
            val end = minOf(i + perLine, data.size)
            val chunk = data.copyOfRange(i, end)
            sb.append("%04d  ".format(baseAddress + i))
            sb.append(toHex(chunk).padEnd(perLine * 3 - 1))
            sb.append("  ")
            chunk.forEach {
                val c = it.toInt() and 0xFF
                sb.append(if (c in 0x20..0x7E) c.toChar() else '.')
            }
            sb.append('\n')
            i = end
        }
        return sb.toString()
    }
}
