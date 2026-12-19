package fr.outils.mdsd460

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.media.AudioManager
import android.media.ToneGenerator
import android.nfc.NfcAdapter
import android.nfc.Tag
import android.nfc.TagLostException
import android.nfc.tech.NfcV
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ProgressBar
import android.widget.RadioButton
import android.widget.TextView
import android.widget.Toast
import java.io.IOException

class MainActivity : Activity(), NfcAdapter.ReaderCallback {

    private sealed class Action {
        object Read : Action()
        class Write(val address: Int, val data: ByteArray) : Action()
        object Erase : Action()
        object Clone : Action()
    }

    private var nfc: NfcAdapter? = null
    @Volatile private var pending: Action = Action.Read
    @Volatile private var busy = false
    @Volatile private var serialMode = false
    @Volatile private var lastDump: ByteArray? = null
    @Volatile private var lastUid: String = ""

    private lateinit var txtMode: TextView
    private lateinit var txtStatus: TextView
    private lateinit var txtInfo: TextView
    private lateinit var txtDump: TextView
    private lateinit var progress: ProgressBar
    private lateinit var edtAddress: EditText
    private lateinit var edtData: EditText
    private lateinit var rbHex: RadioButton
    private lateinit var chkSerial: CheckBox

    private val tone: ToneGenerator? by lazy {
        try { ToneGenerator(AudioManager.STREAM_NOTIFICATION, 80) } catch (e: RuntimeException) { null }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        txtMode = findViewById(R.id.txtMode)
        txtStatus = findViewById(R.id.txtStatus)
        txtInfo = findViewById(R.id.txtInfo)
        txtDump = findViewById(R.id.txtDump)
        progress = findViewById(R.id.progress)
        edtAddress = findViewById(R.id.edtAddress)
        edtData = findViewById(R.id.edtData)
        rbHex = findViewById(R.id.rbHex)
        chkSerial = findViewById(R.id.chkSerial)

        chkSerial.setOnCheckedChangeListener { _, checked -> serialMode = checked }
        findViewById<Button>(R.id.btnRead).setOnClickListener { setPending(Action.Read) }
        findViewById<Button>(R.id.btnWrite).setOnClickListener { prepareWrite() }
        findViewById<Button>(R.id.btnErase).setOnClickListener {
            confirm(getString(R.string.confirm_erase)) { setPending(Action.Erase) }
        }
        findViewById<Button>(R.id.btnClone).setOnClickListener {
            if (lastDump == null) toast(getString(R.string.no_dump))
            else confirm(getString(R.string.confirm_clone, lastUid)) { setPending(Action.Clone) }
        }
        findViewById<Button>(R.id.btnShare).setOnClickListener { shareDump() }

        nfc = NfcAdapter.getDefaultAdapter(this)
        if (nfc == null) txtStatus.text = getString(R.string.no_nfc)
        setPending(Action.Read)
        handleIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        val adapter = nfc ?: return
        if (!adapter.isEnabled) {
            txtStatus.text = getString(R.string.nfc_off)
            AlertDialog.Builder(this)
                .setMessage(R.string.nfc_off)
                .setPositiveButton(R.string.open_settings) { _, _ -> startActivity(Intent(Settings.ACTION_NFC_SETTINGS)) }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
            return
        }
        val options = Bundle().apply { putInt(NfcAdapter.EXTRA_READER_PRESENCE_CHECK_DELAY, 1000) }
        adapter.enableReaderMode(
            this, this,
            NfcAdapter.FLAG_READER_NFC_V or NfcAdapter.FLAG_READER_SKIP_NDEF_CHECK or NfcAdapter.FLAG_READER_NO_PLATFORM_SOUNDS,
            options
        )
    }

    override fun onPause() {
        super.onPause()
        nfc?.let { if (it.isEnabled) it.disableReaderMode(this) }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    /** L'appli peut aussi être lancée automatiquement en posant un tag ISO 15693. */
    private fun handleIntent(intent: Intent?) {
        if (intent?.action != NfcAdapter.ACTION_TECH_DISCOVERED) return
        val tag: Tag? = if (Build.VERSION.SDK_INT >= 33) {
            intent.getParcelableExtra(NfcAdapter.EXTRA_TAG, Tag::class.java)
        } else {
            @Suppress("DEPRECATION") intent.getParcelableExtra<Tag>(NfcAdapter.EXTRA_TAG)
        }
        if (tag != null) Thread { onTagDiscovered(tag) }.start()
    }

    // ---------------------------------------------------------------- NFC

    override fun onTagDiscovered(tag: Tag) {
        if (busy) return
        busy = true
        val action = pending
        ui {
            progress.progress = 0
            progress.visibility = View.VISIBLE
            txtStatus.setTextColor(Color.DKGRAY)
            txtStatus.text = getString(R.string.tag_found)
        }
        val nfcV = NfcV.get(tag)
        if (nfcV == null) {
            fail(getString(R.string.not_iso15693))
            busy = false
            return
        }
        try {
            nfcV.connect()
            val t = Iso15693Tag(nfcV, tag.id)
            t.probe()
            val uid = t.uidString()
            val info = t.describe()
            ui { txtInfo.text = info }

            val message: String = when (action) {
                is Action.Read -> {
                    readAll(t, uid)
                    getString(R.string.read_ok)
                }
                is Action.Write -> {
                    writeAndVerify(t, action.address, action.data)
                    readAll(t, uid)
                    if (!serialMode) setPendingFromWorker(Action.Read)
                    getString(R.string.write_ok, action.data.size, action.address)
                }
                is Action.Erase -> {
                    writeAndVerify(t, 0, ByteArray(Iso15693Tag.USER_BYTES))
                    readAll(t, uid)
                    setPendingFromWorker(Action.Read)
                    getString(R.string.erase_ok)
                }
                is Action.Clone -> {
                    val src = lastDump ?: throw IOException(getString(R.string.no_dump))
                    writeAndVerify(t, 0, src)
                    readAll(t, uid)
                    setPendingFromWorker(Action.Read)
                    getString(R.string.clone_ok)
                }
            }
            success(message)
        } catch (e: TagLostException) {
            fail(getString(R.string.tag_lost))
        } catch (e: IOException) {
            fail(e.message ?: e.toString())
        } catch (e: IllegalArgumentException) {
            fail(e.message ?: e.toString())
        } finally {
            try { nfcV.close() } catch (e: IOException) { /* ignoré */ }
            busy = false
            ui { progress.visibility = View.INVISIBLE }
        }
    }

    private fun readAll(t: Iso15693Tag, uid: String) {
        val data = t.readRange(0, Iso15693Tag.USER_BYTES) { done, total ->
            ui { progress.progress = done * 100 / total }
        }
        lastDump = data
        lastUid = uid
        val text = Hex.dump(data)
        ui { txtDump.text = text }
    }

    private fun writeAndVerify(t: Iso15693Tag, address: Int, data: ByteArray) {
        t.writeBytes(address, data) { done, total ->
            ui {
                progress.progress = done * 100 / total
                txtStatus.text = getString(R.string.writing, done, total)
            }
        }
        val check = t.readRange(address, data.size)
        if (!check.contentEquals(data)) throw IOException(getString(R.string.verify_failed))
    }

    // ---------------------------------------------------------------- UI

    private fun prepareWrite() {
        val address = edtAddress.text.toString().trim().toIntOrNull()
        if (address == null || address !in 0 until Iso15693Tag.USER_BYTES) {
            toast(getString(R.string.bad_address)); return
        }
        val data = try {
            val raw = edtData.text.toString()
            if (rbHex.isChecked) Hex.parse(raw) else Hex.textToBytes(raw)
        } catch (e: IllegalArgumentException) {
            toast(e.message ?: "Données invalides"); return
        }
        if (data.isEmpty()) { toast(getString(R.string.nothing_to_write)); return }
        if (address + data.size > Iso15693Tag.USER_BYTES) {
            toast(getString(R.string.too_long, Iso15693Tag.USER_BYTES - address)); return
        }
        setPending(Action.Write(address, data))
    }

    private fun setPending(action: Action) {
        pending = action
        val (text, color) = when (action) {
            is Action.Read -> getString(R.string.mode_read) to Color.parseColor("#1565C0")
            is Action.Write -> getString(R.string.mode_write, action.data.size, action.address) to Color.parseColor("#E65100")
            is Action.Erase -> getString(R.string.mode_erase) to Color.parseColor("#C62828")
            is Action.Clone -> getString(R.string.mode_clone, lastUid) to Color.parseColor("#C62828")
        }
        txtMode.text = text
        txtMode.setBackgroundColor(color)
    }

    private fun setPendingFromWorker(action: Action) {
        pending = action
        ui { setPending(action) }
    }

    private fun success(message: String) {
        tone?.startTone(ToneGenerator.TONE_PROP_ACK, 150)
        ui {
            txtStatus.setTextColor(Color.parseColor("#2E7D32"))
            txtStatus.text = message
        }
    }

    private fun fail(message: String) {
        tone?.startTone(ToneGenerator.TONE_PROP_NACK, 300)
        ui {
            txtStatus.setTextColor(Color.parseColor("#C62828"))
            txtStatus.text = getString(R.string.error_prefix, message)
        }
    }

    private fun shareDump() {
        val d = lastDump ?: run { toast(getString(R.string.no_dump)); return }
        val body = "MDS D460 - UID $lastUid\n" + Hex.dump(d)
        val send = Intent(Intent.ACTION_SEND)
            .setType("text/plain")
            .putExtra(Intent.EXTRA_SUBJECT, "Dump MDS D460 $lastUid")
            .putExtra(Intent.EXTRA_TEXT, body)
        startActivity(Intent.createChooser(send, getString(R.string.share)))
    }

    private fun confirm(message: String, onYes: () -> Unit) {
        AlertDialog.Builder(this)
            .setMessage(message)
            .setPositiveButton(android.R.string.ok) { _, _ -> onYes() }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_LONG).show()

    private fun ui(block: () -> Unit) = runOnUiThread(block)
}
