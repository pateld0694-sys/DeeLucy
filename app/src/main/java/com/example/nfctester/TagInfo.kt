package com.example.nfctester

import android.nfc.NdefRecord
import android.nfc.Tag
import android.nfc.tech.IsoDep
import android.nfc.tech.MifareClassic
import android.nfc.tech.MifareUltralight
import android.nfc.tech.Ndef
import android.nfc.tech.NfcA
import android.nfc.tech.NfcB
import android.nfc.tech.NfcF
import android.nfc.tech.NfcV

/** Builds a human-readable technical report about a tag (shown under "Tag details"). */
object TagInfo {

    fun uidHex(tag: Tag): String = (tag.id ?: ByteArray(0)).toHex()

    fun describe(tag: Tag): String = try {
        buildReport(tag)
    } catch (e: Exception) {
        "Error reading tag: ${e.javaClass.simpleName}: ${e.message}"
    }

    private fun buildReport(tag: Tag): String {
        val sb = StringBuilder()
        val id = tag.id ?: ByteArray(0)
        sb.appendLine("UID (hex): ${id.toHex(":")}")
        sb.appendLine("UID length: ${id.size} bytes")
        if (id.isNotEmpty() && id.size <= 8) {
            sb.appendLine("UID (dec, reversed): ${id.reversedArray().toULong()}")
        }
        sb.appendLine("Technologies: " + tag.techList.joinToString { it.substringAfterLast('.') })

        NfcA.get(tag)?.let {
            sb.appendLine("[NfcA] ATQA=${it.atqa.toHex()} SAK=0x%02X max transceive=%d".format(it.sak.toInt(), it.maxTransceiveLength))
        }
        NfcB.get(tag)?.let {
            sb.appendLine("[NfcB] appData=${it.applicationData.toHex()} protocolInfo=${it.protocolInfo.toHex()}")
        }
        NfcF.get(tag)?.let {
            sb.appendLine("[NfcF] manufacturer=${it.manufacturer.toHex()} systemCode=${it.systemCode.toHex()}")
        }
        NfcV.get(tag)?.let {
            sb.appendLine("[NfcV] DSFID=0x%02X responseFlags=0x%02X".format(it.dsfId.toInt(), it.responseFlags.toInt()))
        }
        MifareClassic.get(tag)?.let {
            val type = when (it.type) {
                MifareClassic.TYPE_CLASSIC -> "Classic"
                MifareClassic.TYPE_PLUS -> "Plus"
                MifareClassic.TYPE_PRO -> "Pro"
                else -> "Unknown"
            }
            sb.appendLine("[MIFARE Classic] type=$type size=${it.size} sectors=${it.sectorCount}")
        }
        MifareUltralight.get(tag)?.let {
            val type = if (it.type == MifareUltralight.TYPE_ULTRALIGHT_C) "Ultralight C" else "Ultralight"
            sb.appendLine("[MIFARE Ultralight] type=$type")
        }
        IsoDep.get(tag)?.let {
            sb.appendLine("[IsoDep] historical=${it.historicalBytes?.toHex() ?: "-"} hiLayer=${it.hiLayerResponse?.toHex() ?: "-"}")
        }
        val ndef = Ndef.get(tag)
        if (ndef == null) {
            sb.appendLine("[NDEF] not NDEF formatted")
        } else {
            sb.appendLine("[NDEF] type=${ndef.type.substringAfterLast('.')} maxSize=${ndef.maxSize} writable=${ndef.isWritable}")
            ndef.cachedNdefMessage?.records?.forEachIndexed { i, r ->
                sb.appendLine("       Record ${i + 1}: ${describeRecord(r)}")
            }
        }
        return sb.toString().trimEnd()
    }

    private fun describeRecord(r: NdefRecord): String {
        r.toUri()?.let { return "URI=$it" }
        if (r.tnf == NdefRecord.TNF_WELL_KNOWN && r.type.contentEquals(NdefRecord.RTD_TEXT) && r.payload.isNotEmpty()) {
            val status = r.payload[0].toInt()
            val langLen = status and 0x3F
            val charset = if (status and 0x80 == 0) Charsets.UTF_8 else Charsets.UTF_16
            return "Text=\"${String(r.payload, 1 + langLen, r.payload.size - 1 - langLen, charset)}\""
        }
        return "TNF=${r.tnf} type=${String(r.type)} payload=${r.payload.toHex().take(48)}"
    }
}

fun ByteArray.toHex(separator: String = ""): String =
    joinToString(separator) { "%02X".format(it) }

private fun ByteArray.toULong(): ULong =
    fold(0UL) { acc, b -> (acc shl 8) or (b.toUByte().toULong()) }
