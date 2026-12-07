package com.example.nfctester

import android.app.Activity
import android.content.Intent
import android.graphics.Typeface
import android.nfc.NdefMessage
import android.nfc.NdefRecord
import android.nfc.NfcAdapter
import android.nfc.Tag
import android.nfc.tech.IsoDep
import android.nfc.tech.MifareClassic
import android.nfc.tech.MifareUltralight
import android.nfc.tech.Ndef
import android.nfc.tech.NfcA
import android.nfc.tech.NfcB
import android.nfc.tech.NfcF
import android.nfc.tech.NfcV
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : Activity(), NfcAdapter.ReaderCallback {

    private var nfcAdapter: NfcAdapter? = null
    private lateinit var statusView: TextView
    private lateinit var logView: TextView
    private lateinit var settingsButton: Button
    private var scanCount = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        nfcAdapter = NfcAdapter.getDefaultAdapter(this)
        buildUi()
        handleIntent(intent)
    }

    private fun buildUi() {
        val pad = (16 * resources.displayMetrics.density).toInt()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad * 2, pad, pad)
        }
        statusView = TextView(this).apply {
            textSize = 20f
            setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(0, 0, 0, pad)
        }
        settingsButton = Button(this).apply {
            text = "Open NFC settings"
            setOnClickListener { startActivity(Intent(Settings.ACTION_NFC_SETTINGS)) }
        }
        val clearButton = Button(this).apply {
            text = "Clear log"
            setOnClickListener {
                logView.text = ""
                scanCount = 0
            }
        }
        logView = TextView(this).apply {
            typeface = Typeface.MONOSPACE
            textSize = 13f
            setTextIsSelectable(true)
        }
        val scroll = ScrollView(this).apply { addView(logView) }

        root.addView(statusView, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        root.addView(settingsButton, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        root.addView(clearButton, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        root.addView(scroll, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        setContentView(root)
    }

    override fun onResume() {
        super.onResume()
        val adapter = nfcAdapter
        when {
            adapter == null -> {
                statusView.text = "This device has no NFC hardware"
                settingsButton.isEnabled = false
            }
            !adapter.isEnabled -> {
                statusView.text = "NFC is OFF – turn it on in Settings"
                settingsButton.isEnabled = true
            }
            else -> {
                statusView.text = "Ready – hold a tag to the back of the phone"
                settingsButton.isEnabled = true
                var flags = NfcAdapter.FLAG_READER_NFC_A or
                    NfcAdapter.FLAG_READER_NFC_B or
                    NfcAdapter.FLAG_READER_NFC_F or
                    NfcAdapter.FLAG_READER_NFC_V
                if (Build.VERSION.SDK_INT >= 29) flags = flags or NfcAdapter.FLAG_READER_NFC_BARCODE
                val extras = Bundle().apply {
                    // Poll less aggressively so a tag left on the phone isn't re-read constantly.
                    putInt(NfcAdapter.EXTRA_READER_PRESENCE_CHECK_DELAY, 250)
                }
                adapter.enableReaderMode(this, this, flags, extras)
            }
        }
    }

    override fun onPause() {
        super.onPause()
        nfcAdapter?.disableReaderMode(this)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    /** Handles the case where tapping a tag launched the app. */
    private fun handleIntent(intent: Intent?) {
        val tag: Tag? = if (Build.VERSION.SDK_INT >= 33) {
            intent?.getParcelableExtra(NfcAdapter.EXTRA_TAG, Tag::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent?.getParcelableExtra(NfcAdapter.EXTRA_TAG)
        }
        if (tag != null) onTagDiscovered(tag)
    }

    /** Called on a background thread by reader mode. */
    override fun onTagDiscovered(tag: Tag) {
        val report = try {
            describeTag(tag)
        } catch (e: Exception) {
            "Error reading tag: ${e.javaClass.simpleName}: ${e.message}"
        }
        runOnUiThread {
            scanCount++
            val time = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())
            statusView.text = "Tag read! (scan #$scanCount)"
            logView.text = "── Scan #$scanCount at $time ──\n$report\n\n${logView.text}"
        }
    }

    private fun describeTag(tag: Tag): String {
        val sb = StringBuilder()
        val id = tag.id ?: ByteArray(0)
        sb.appendLine("UID (hex): ${id.toHex(":")}")
        sb.appendLine("UID length: ${id.size} bytes")
        if (id.isNotEmpty() && id.size <= 8) {
            sb.appendLine("UID (dec, reversed): ${id.reversedArray().toULong()}")
        }
        sb.appendLine("Technologies:")
        tag.techList.forEach { sb.appendLine("  • ${it.substringAfterLast('.')}") }

        NfcA.get(tag)?.let {
            sb.appendLine("[NfcA] ATQA=${it.atqa.toHex()} SAK=0x%02X".format(it.sak.toInt()))
            sb.appendLine("       max transceive=${it.maxTransceiveLength} bytes")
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
            sb.appendLine("[MIFARE Classic] type=$type size=${it.size} bytes sectors=${it.sectorCount} blocks=${it.blockCount}")
        }
        MifareUltralight.get(tag)?.let {
            val type = when (it.type) {
                MifareUltralight.TYPE_ULTRALIGHT -> "Ultralight"
                MifareUltralight.TYPE_ULTRALIGHT_C -> "Ultralight C"
                else -> "Unknown"
            }
            sb.appendLine("[MIFARE Ultralight] type=$type")
        }
        IsoDep.get(tag)?.let { describeIsoDep(it, sb) }
        Ndef.get(tag)?.let { describeNdef(it, sb) }
        if (Ndef.get(tag) == null) sb.appendLine("[NDEF] not NDEF formatted")

        return sb.toString().trimEnd()
    }

    private fun describeIsoDep(isoDep: IsoDep, sb: StringBuilder) {
        sb.appendLine("[IsoDep] historical=${isoDep.historicalBytes?.toHex() ?: "-"} hiLayer=${isoDep.hiLayerResponse?.toHex() ?: "-"}")
        sb.appendLine("         extended APDU supported=${isoDep.isExtendedLengthApduSupported}")
        // Send a SELECT for the payment directory (PPSE) to prove two-way communication works.
        try {
            isoDep.connect()
            isoDep.timeout = 2000
            val aid = "2PAY.SYS.DDF01".toByteArray()
            val apdu = byteArrayOf(0x00, 0xA4.toByte(), 0x04, 0x00, aid.size.toByte()) + aid + byteArrayOf(0x00)
            val resp = isoDep.transceive(apdu)
            val sw = if (resp.size >= 2) resp.copyOfRange(resp.size - 2, resp.size).toHex() else resp.toHex()
            sb.appendLine("         SELECT PPSE → SW=$sw (${resp.size} bytes)" +
                if (sw == "9000") " – payment card / emulated card responded" else "")
        } catch (e: Exception) {
            sb.appendLine("         APDU test failed: ${e.javaClass.simpleName}")
        } finally {
            runCatching { isoDep.close() }
        }
    }

    private fun describeNdef(ndef: Ndef, sb: StringBuilder) {
        sb.appendLine("[NDEF] type=${ndef.type.substringAfterLast('.')} maxSize=${ndef.maxSize} writable=${ndef.isWritable}")
        val msg: NdefMessage? = ndef.cachedNdefMessage
        if (msg == null || msg.records.isEmpty()) {
            sb.appendLine("       (empty)")
            return
        }
        msg.records.forEachIndexed { i, r ->
            sb.appendLine("       Record ${i + 1}: TNF=${r.tnf} type=${String(r.type)} ${describeRecord(r)}")
        }
    }

    private fun describeRecord(r: NdefRecord): String {
        r.toUri()?.let { return "URI=$it" }
        if (r.tnf == NdefRecord.TNF_WELL_KNOWN && r.type.contentEquals(NdefRecord.RTD_TEXT) && r.payload.isNotEmpty()) {
            val status = r.payload[0].toInt()
            val langLen = status and 0x3F
            val charset = if (status and 0x80 == 0) Charsets.UTF_8 else Charsets.UTF_16
            return "Text=\"${String(r.payload, 1 + langLen, r.payload.size - 1 - langLen, charset)}\""
        }
        if (r.tnf == NdefRecord.TNF_MIME_MEDIA) {
            return "MIME payload (${r.payload.size} bytes): ${String(r.payload).take(80)}"
        }
        return "payload=${r.payload.toHex().take(64)}"
    }
}

private fun ByteArray.toHex(separator: String = ""): String =
    joinToString(separator) { "%02X".format(it) }

private fun ByteArray.toULong(): ULong =
    fold(0UL) { acc, b -> (acc shl 8) or (b.toUByte().toULong()) }
