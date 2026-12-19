package fr.outils.mdsd460

import android.nfc.TagLostException
import android.nfc.tech.NfcV
import java.io.ByteArrayOutputStream
import java.io.IOException

/** Erreur renvoyée par le tag lui-même (octet de flags avec le bit d'erreur). */
class TagErrorException(val code: Int) : IOException("Erreur du tag : " + describe(code)) {
    companion object {
        fun describe(code: Int): String = when (code) {
            0x01 -> "commande non supportée (0x01)"
            0x02 -> "commande non reconnue (0x02)"
            0x03 -> "option non supportée (0x03)"
            0x0F -> "erreur inconnue (0x0F)"
            0x10 -> "bloc inexistant (0x10)"
            0x11 -> "bloc déjà verrouillé (0x11)"
            0x12 -> "bloc verrouillé, écriture impossible (0x12)"
            0x13 -> "échec de programmation (0x13)"
            0x14 -> "échec de verrouillage (0x14)"
            -1 -> "réponse d'erreur sans code"
            else -> "code 0x%02X".format(code)
        }
    }
}

/**
 * Pilote ISO 15693 pour les transpondeurs Siemens MDS D460
 * (puce Fujitsu MB89R118, FRAM, blocs de 8 octets, 2000 octets utilisateur = blocs 0 à 249).
 *
 * L'adresse 0..1999 utilisée ici est la même que celle vue par l'automate
 * via un lecteur SIMATIC RF200 / RF300 (mode ISO).
 */
class Iso15693Tag(private val nfcV: NfcV, private val uid: ByteArray) {

    companion object {
        const val BLOCK_SIZE = 8
        const val USER_BLOCKS = 250
        const val USER_BYTES = USER_BLOCKS * BLOCK_SIZE // 2000

        private const val FLAG_HIGH_RATE = 0x02
        private const val FLAG_ADDRESSED = 0x20
        private const val CMD_READ_SINGLE = 0x20
        private const val CMD_WRITE_SINGLE = 0x21
        private const val CMD_READ_MULTIPLE = 0x23
        private const val CMD_GET_SYSTEM_INFO = 0x2B
        private const val MAX_MULTI_BLOCKS = 8
    }

    /** Certains contrôleurs NFC gèrent mal le mode adressé : on bascule en non adressé si besoin. */
    var addressed = true
        private set
    private var multiReadSupported = true

    private fun transceive(cmd: Int, params: ByteArray = ByteArray(0)): ByteArray {
        val flags = FLAG_HIGH_RATE or (if (addressed) FLAG_ADDRESSED else 0)
        val header = byteArrayOf(flags.toByte(), cmd.toByte())
        val request = if (addressed) header + uid + params else header + params
        val resp = nfcV.transceive(request)
        if (resp.isEmpty()) throw IOException("Réponse vide du tag")
        if (resp[0].toInt() and 0x01 != 0) {
            throw TagErrorException(if (resp.size > 1) resp[1].toInt() and 0xFF else -1)
        }
        return resp.copyOfRange(1, resp.size)
    }

    /** Premier échange avec le tag : choisit le mode adressé ou non adressé. */
    fun probe() {
        try {
            readBlock(0)
        } catch (e: TagErrorException) {
            throw e
        } catch (e: IOException) {
            addressed = false
            try {
                readBlock(0)
            } catch (e2: IOException) {
                throw e
            }
        }
    }

    fun readBlock(block: Int): ByteArray {
        val d = transceive(CMD_READ_SINGLE, byteArrayOf(block.toByte()))
        if (d.size < BLOCK_SIZE) throw IOException("Bloc $block : réponse trop courte (${d.size} octets)")
        return d.copyOf(BLOCK_SIZE)
    }

    fun writeBlock(block: Int, data: ByteArray) {
        require(data.size == BLOCK_SIZE)
        require(block in 0 until USER_BLOCKS) { "Bloc $block hors zone utilisateur" }
        transceive(CMD_WRITE_SINGLE, byteArrayOf(block.toByte()) + data)
    }

    private fun readBlocks(first: Int, count: Int): ByteArray {
        if (count > 1 && multiReadSupported) {
            try {
                val d = transceive(CMD_READ_MULTIPLE, byteArrayOf(first.toByte(), (count - 1).toByte()))
                if (d.size >= count * BLOCK_SIZE) return d.copyOf(count * BLOCK_SIZE)
                multiReadSupported = false
            } catch (e: TagLostException) {
                throw e
            } catch (e: IOException) {
                multiReadSupported = false // on repasse en lecture bloc par bloc
            }
        }
        val out = ByteArrayOutputStream()
        for (b in first until first + count) out.write(readBlock(b))
        return out.toByteArray()
    }

    /** Lit [length] octets à partir de l'adresse [address] (0..1999). */
    fun readRange(address: Int, length: Int, onProgress: (Int, Int) -> Unit = { _, _ -> }): ByteArray {
        require(address >= 0 && length >= 0 && address + length <= USER_BYTES) { "Plage hors mémoire" }
        if (length == 0) return ByteArray(0)
        val firstBlock = address / BLOCK_SIZE
        val lastBlock = (address + length - 1) / BLOCK_SIZE
        val total = lastBlock - firstBlock + 1
        val out = ByteArrayOutputStream()
        var b = firstBlock
        while (b <= lastBlock) {
            val n = minOf(MAX_MULTI_BLOCKS, lastBlock - b + 1)
            out.write(readBlocks(b, n))
            b += n
            onProgress(b - firstBlock, total)
        }
        val all = out.toByteArray()
        val offset = address - firstBlock * BLOCK_SIZE
        return all.copyOfRange(offset, offset + length)
    }

    /**
     * Écrit [data] à l'adresse [address]. Les blocs partiellement concernés
     * sont relus puis réécrits pour ne pas écraser les octets voisins.
     */
    fun writeBytes(address: Int, data: ByteArray, onProgress: (Int, Int) -> Unit = { _, _ -> }) {
        require(address >= 0 && address + data.size <= USER_BYTES) { "Écriture hors mémoire" }
        var pos = 0
        while (pos < data.size) {
            val abs = address + pos
            val block = abs / BLOCK_SIZE
            val offset = abs % BLOCK_SIZE
            val n = minOf(BLOCK_SIZE - offset, data.size - pos)
            val buf = if (offset == 0 && n == BLOCK_SIZE) {
                data.copyOfRange(pos, pos + BLOCK_SIZE)
            } else {
                readBlock(block).also { System.arraycopy(data, pos, it, offset, n) }
            }
            writeBlock(block, buf)
            pos += n
            onProgress(pos, data.size)
        }
    }

    /** UID dans l'ordre d'affichage habituel (E0 08 ...). */
    fun uidString(): String = Hex.toHex(uid.reversedArray())

    fun describe(): String {
        val sb = StringBuilder()
        val uidMsbFirst = uid.reversedArray()
        sb.append("UID : ").append(uidString()).append('\n')
        val manufacturer = when (uidMsbFirst.getOrNull(1)?.toInt()?.and(0xFF)) {
            0x08 -> "Fujitsu (MB89R118, OK pour MDS D4xx)"
            0x04 -> "NXP"
            0x07 -> "Texas Instruments"
            0x02 -> "STMicroelectronics"
            0x16 -> "EM Microelectronic"
            null -> "?"
            else -> "code 0x%02X".format(uidMsbFirst[1].toInt() and 0xFF)
        }
        sb.append("Fabricant puce : ").append(manufacturer).append('\n')
        try {
            val r = transceive(CMD_GET_SYSTEM_INFO)
            val infoFlags = r[0].toInt()
            var i = 1 + 8
            if (infoFlags and 0x01 != 0) { sb.append("DSFID : %02X\n".format(r[i].toInt() and 0xFF)); i++ }
            if (infoFlags and 0x02 != 0) { sb.append("AFI : %02X\n".format(r[i].toInt() and 0xFF)); i++ }
            if (infoFlags and 0x04 != 0) {
                val blocks = (r[i].toInt() and 0xFF) + 1
                val size = (r[i + 1].toInt() and 0x1F) + 1
                sb.append("Mémoire puce : $blocks blocs × $size octets\n")
                i += 2
            }
            if (infoFlags and 0x08 != 0) sb.append("Réf. IC : %02X\n".format(r[i].toInt() and 0xFF))
        } catch (e: TagErrorException) {
            sb.append("Infos système : non disponibles\n")
        } catch (e: IndexOutOfBoundsException) {
            sb.append("Infos système : réponse incomplète\n")
        }
        sb.append("Zone utilisateur : $USER_BYTES octets (adresses 0 à ${USER_BYTES - 1})\n")
        sb.append("Mode : ").append(if (addressed) "adressé" else "non adressé")
        return sb.toString()
    }
}
