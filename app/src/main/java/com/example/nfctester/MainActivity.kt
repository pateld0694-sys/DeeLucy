package com.example.nfctester

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.nfc.NfcAdapter
import android.nfc.Tag
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/**
 * Bed Check: scan a person's RFID/NFC tag, look up their bed in the web app,
 * then record Awake / Sleeping / Tossing and send it back to the web app.
 */
class MainActivity : Activity(), NfcAdapter.ReaderCallback {

    private data class StatusOption(val key: String, val label: String, val color: Int)

    private val statusOptions = listOf(
        StatusOption("awake", "Awake", Color.parseColor("#D97706")),
        StatusOption("sleeping", "Sleeping", Color.parseColor("#2563EB")),
        StatusOption("tossing", "Tossing", Color.parseColor("#DC2626")),
    )

    private val io = Executors.newSingleThreadExecutor()
    private val prefs by lazy { getSharedPreferences("bedcheck", MODE_PRIVATE) }
    private val device = "${Build.MANUFACTURER} ${Build.MODEL}"

    private var nfcAdapter: NfcAdapter? = null
    private var current: Assignment? = null
    private var scanSeq = 0  // ignores results from an older scan if a new tag was tapped meanwhile

    private lateinit var serverView: TextView
    private lateinit var statusView: TextView
    private lateinit var personCard: LinearLayout
    private lateinit var nameView: TextView
    private lateinit var locationView: TextView
    private lateinit var notesView: TextView
    private lateinit var lastStatusView: TextView
    private lateinit var resultView: TextView
    private lateinit var detailsView: TextView
    private lateinit var nfcSettingsButton: Button
    private val statusButtons = mutableListOf<Button>()

    private val serverUrl: String
        get() = prefs.getString("server_url", "") ?: ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        nfcAdapter = NfcAdapter.getDefaultAdapter(this)
        buildUi()
        refreshServerLabel()
        if (serverUrl.isBlank()) showServerDialog()
        handleIntent(intent)
    }

    override fun onDestroy() {
        super.onDestroy()
        io.shutdown()
    }

    // ------------------------------------------------------------------ UI

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun rounded(color: Int, strokeColor: Int? = null) = GradientDrawable().apply {
        cornerRadius = dp(12).toFloat()
        setColor(color)
        if (strokeColor != null) setStroke(dp(1), strokeColor)
    }

    private fun buildUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(24), dp(16), dp(16))
        }

        // Server row
        val serverRow = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        serverView = TextView(this).apply { textSize = 12f }
        val setServer = Button(this).apply {
            text = "Server"
            setOnClickListener { showServerDialog() }
        }
        val testServer = Button(this).apply {
            text = "Test"
            setOnClickListener { testConnection() }
        }
        serverRow.addView(serverView, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        serverRow.addView(setServer)
        serverRow.addView(testServer)

        statusView = TextView(this).apply {
            textSize = 18f
            setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(0, dp(16), 0, dp(12))
        }
        nfcSettingsButton = Button(this).apply {
            text = "Open NFC settings"
            visibility = View.GONE
            setOnClickListener { startActivity(Intent(Settings.ACTION_NFC_SETTINGS)) }
        }

        // Person card
        personCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(16))
            background = rounded(Color.parseColor("#F3F4F6"), Color.parseColor("#E5E7EB"))
            visibility = View.GONE
        }
        nameView = TextView(this).apply {
            textSize = 24f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.parseColor("#111827"))
        }
        locationView = TextView(this).apply { textSize = 16f; setTextColor(Color.parseColor("#374151")) }
        notesView = TextView(this).apply { textSize = 14f; setTextColor(Color.parseColor("#B45309")) }
        lastStatusView = TextView(this).apply { textSize = 13f; setTextColor(Color.parseColor("#6B7280")) }
        personCard.addView(nameView)
        personCard.addView(locationView)
        personCard.addView(notesView)
        personCard.addView(lastStatusView)

        // Three status buttons
        val buttonRow = LinearLayout(this).apply { setPadding(0, dp(16), 0, dp(8)) }
        statusOptions.forEach { opt ->
            val b = Button(this).apply {
                text = opt.label
                textSize = 16f
                setTextColor(Color.WHITE)
                setTypeface(typeface, Typeface.BOLD)
                background = rounded(opt.color)
                isEnabled = false
                alpha = 0.35f
                setOnClickListener { sendStatus(opt) }
            }
            statusButtons += b
            buttonRow.addView(b, LinearLayout.LayoutParams(0, dp(72), 1f).apply {
                marginStart = dp(4); marginEnd = dp(4)
            })
        }

        resultView = TextView(this).apply {
            textSize = 15f
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(0, dp(8), 0, dp(8))
        }

        // Technical tag details (collapsed by default)
        detailsView = TextView(this).apply {
            typeface = Typeface.MONOSPACE
            textSize = 11f
            setTextIsSelectable(true)
            visibility = View.GONE
        }
        val detailsToggle = Button(this).apply {
            text = "Show tag details"
            setOnClickListener {
                val show = detailsView.visibility != View.VISIBLE
                detailsView.visibility = if (show) View.VISIBLE else View.GONE
                text = if (show) "Hide tag details" else "Show tag details"
            }
        }

        val content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        content.addView(statusView)
        content.addView(nfcSettingsButton)
        content.addView(personCard)
        content.addView(buttonRow)
        content.addView(resultView)
        content.addView(detailsToggle)
        content.addView(detailsView)
        val scroll = ScrollView(this).apply { addView(content) }

        root.addView(serverRow, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        root.addView(scroll, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        setContentView(root)
    }

    private fun refreshServerLabel() {
        serverView.text = if (serverUrl.isBlank()) "Server: not set" else "Server: $serverUrl"
    }

    private fun showServerDialog() {
        val input = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            setText(serverUrl.ifBlank { "http://192.168.1.10:8000" })
            setSelection(text.length)
        }
        val box = LinearLayout(this).apply {
            setPadding(dp(20), dp(8), dp(20), 0)
            addView(input, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
        AlertDialog.Builder(this)
            .setTitle("Web app address")
            .setMessage("Use the \"Server URL for the phone\" printed when you start the web app. Phone and computer must be on the same Wi-Fi.")
            .setView(box)
            .setPositiveButton("Save") { _, _ ->
                var url = input.text.toString().trim().trimEnd('/')
                if (url.isNotEmpty() && !url.startsWith("http")) url = "http://$url"
                prefs.edit().putString("server_url", url).apply()
                refreshServerLabel()
                testConnection()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun testConnection() {
        if (serverUrl.isBlank()) { showServerDialog(); return }
        resultView.text = "Testing connection…"
        val client = ApiClient(serverUrl, device)
        io.execute {
            val msg = try { client.health() } catch (e: Exception) { "Cannot reach server (${e.javaClass.simpleName})" }
            runOnUiThread { resultView.text = msg }
        }
    }

    private fun setButtonsEnabled(enabled: Boolean, highlight: String? = null) {
        statusButtons.forEachIndexed { i, b ->
            b.isEnabled = enabled
            b.alpha = when {
                !enabled -> 0.35f
                highlight == null || highlight == statusOptions[i].key -> 1f
                else -> 0.55f
            }
        }
    }

    // ------------------------------------------------------------------ NFC

    override fun onResume() {
        super.onResume()
        val adapter = nfcAdapter
        when {
            adapter == null -> {
                statusView.text = "This device has no NFC hardware"
            }
            !adapter.isEnabled -> {
                statusView.text = "NFC is OFF – turn it on in Settings"
                nfcSettingsButton.visibility = View.VISIBLE
            }
            else -> {
                nfcSettingsButton.visibility = View.GONE
                if (current == null) statusView.text = "Scan a resident's tag"
                var flags = NfcAdapter.FLAG_READER_NFC_A or NfcAdapter.FLAG_READER_NFC_B or
                    NfcAdapter.FLAG_READER_NFC_F or NfcAdapter.FLAG_READER_NFC_V
                if (Build.VERSION.SDK_INT >= 29) flags = flags or NfcAdapter.FLAG_READER_NFC_BARCODE
                val extras = Bundle().apply { putInt(NfcAdapter.EXTRA_READER_PRESENCE_CHECK_DELAY, 250) }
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

    /** Handles the app being launched by tapping a tag while it was closed. */
    private fun handleIntent(intent: Intent?) {
        val tag: Tag? = if (Build.VERSION.SDK_INT >= 33) {
            intent?.getParcelableExtra(NfcAdapter.EXTRA_TAG, Tag::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent?.getParcelableExtra(NfcAdapter.EXTRA_TAG)
        }
        if (tag != null) onTagDiscovered(tag)
    }

    /** Called on a background (binder) thread by reader mode. */
    override fun onTagDiscovered(tag: Tag) {
        val uid = TagInfo.uidHex(tag)
        val details = TagInfo.describe(tag)
        runOnUiThread { startLookup(uid, details) }
    }

    private fun startLookup(uid: String, details: String) {
        val seq = ++scanSeq
        current = null
        detailsView.text = details
        personCard.visibility = View.GONE
        setButtonsEnabled(false)
        resultView.text = ""
        if (serverUrl.isBlank()) {
            statusView.text = "Tag $uid read – set the server address first"
            showServerDialog()
            return
        }
        statusView.text = "Tag $uid – looking up…"
        val client = ApiClient(serverUrl, device)
        io.execute {
            val result = client.lookup(uid)
            runOnUiThread { if (seq == scanSeq) showLookup(result) }
        }
    }

    private fun showLookup(result: LookupResult) {
        when (result) {
            is LookupResult.Found -> {
                val a = result.assignment
                current = a
                statusView.text = "Resident found – choose a status"
                nameView.text = a.name
                locationView.text = buildString {
                    append("Room ${a.room} · Bed ${a.bed}")
                    if (a.ward.isNotBlank()) append(" · ${a.ward}")
                    if (a.residentId.isNotBlank()) append("\nID ${a.residentId}")
                }
                notesView.text = a.notes
                notesView.visibility = if (a.notes.isBlank()) View.GONE else View.VISIBLE
                lastStatusView.text = if (a.lastStatus != null)
                    "Last check: ${a.lastStatus.replaceFirstChar { it.uppercase() }} at ${a.lastStatusTime}"
                else "No previous check"
                personCard.visibility = View.VISIBLE
                setButtonsEnabled(true)
            }
            is LookupResult.NotAssigned -> {
                statusView.text = "Tag not assigned"
                resultView.text = "UID ${result.uid} is not in the Excel sheet.\nAdd it to residents.xlsx and scan again."
            }
            is LookupResult.Error -> {
                statusView.text = "Lookup failed"
                resultView.text = result.message
            }
        }
    }

    private fun sendStatus(opt: StatusOption) {
        val a = current ?: return
        val seq = scanSeq
        setButtonsEnabled(false)
        resultView.text = "Sending ${opt.label}…"
        val client = ApiClient(serverUrl, device)
        // Time of the check in the phone's own local timezone.
        val now = Date()
        val checkedAt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(now)
        val timezone = "${java.util.TimeZone.getDefault().id} (${SimpleDateFormat("XXX", Locale.US).format(now)})"
        io.execute {
            val error = client.sendStatus(a.tagUid, opt.key, checkedAt, timezone)
            runOnUiThread {
                if (seq != scanSeq) return@runOnUiThread
                if (error == null) {
                    val time = checkedAt
                    resultView.text = "✓ ${opt.label} recorded for ${a.name} at $time"
                    lastStatusView.text = "Last check: ${opt.label} at $time"
                    statusView.text = "Saved – scan the next tag"
                    setButtonsEnabled(true, highlight = opt.key)
                } else {
                    resultView.text = "Not saved: $error"
                    setButtonsEnabled(true)
                }
            }
        }
    }
}
