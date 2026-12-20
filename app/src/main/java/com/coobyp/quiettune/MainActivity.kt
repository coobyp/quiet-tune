package com.coobyp.quiettune

import android.Manifest
import android.app.Activity
import android.content.ContentUris
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.MediaStore
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.*
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.*
import kotlin.math.*

class MainActivity : Activity() {
    // palette
    private val BG = 0xFF0F1A18.toInt(); private val CARD = 0xFF16241F.toInt(); private val HERO = 0xFF00463C.toInt()
    private val LIME = 0xFFE6F5C8.toInt(); private val CORAL = 0xFFFF6F59.toInt(); private val INK = 0xFFE9F2EE.toInt()
    private val LINE = 0xFF27403A.toInt(); private val MUTED = 0xFFA9BDB6.toInt()

    private val MIN_HZ = 250.0; private val MAX_HZ = 12000.0
    private val synth = Synth()
    private val ui = Handler(Looper.getMainLooper())
    private val prefs by lazy { getSharedPreferences("qt", MODE_PRIVATE) }

    // matching state
    private var cur = 5120.0
    private var noise = true
    private var ear = 0f
    private var q = 3.0
    private var volume = 0

    private lateinit var content: LinearLayout
    private lateinit var scroll: ScrollView
    private val tabs = ArrayList<Button>()
    private var tab = 0

    // fine-tune state
    private data class Opt(val hz: Double, val q: Double)
    private var tPhase = -1          // -1 intro, 0 octave, 1 narrowing, 2 width, 3 done
    private var tCenter = 5120.0
    private var tQ = 3.0
    private var tStep = 1.0 / 6
    private var tRound = 0
    private var tMoves = 0
    private var tOpts: List<Opt> = emptyList()
    private var tPlaying = -1

    // music state
    private var player: MediaPlayer? = null
    private var songs: List<Pair<Uri, String>> = emptyList()
    private var songIdx = -1
    private var shuffle = true
    private var working = false
    private var wake: PowerManager.WakeLock? = null

    private fun dp(v: Number) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()

    override fun onCreate(s: Bundle?) {
        super.onCreate(s)
        window.statusBarColor = HERO
        window.navigationBarColor = BG
        cur = prefs.getFloat("lastHz", 5120f).toDouble()

        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(BG) }
        root.setOnApplyWindowInsetsListener { v, ins ->
            @Suppress("DEPRECATION")
            v.setPadding(0, ins.systemWindowInsetTop, 0, ins.systemWindowInsetBottom); ins
        }
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setBackgroundColor(HERO); setPadding(dp(20), dp(16), dp(20), dp(14))
        }
        header.addView(text("Quiet Tune", 30f, Color.WHITE, bold = true))
        header.addView(text("Find your sound, then take it out of your music.", 15f, LIME))
        updLine = text("", 13f, LIME).apply {
            setPadding(0, dp(6), 0, 0)
            setOnClickListener {
                if (!packageManager.canRequestPackageInstalls())
                    startActivity(Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName")))
                else checkUpdates()
            }
        }
        header.addView(updLine)
        root.addView(header)

        val tabRow = LinearLayout(this).apply { setBackgroundColor(HERO); setPadding(dp(12), 0, dp(12), dp(12)) }
        listOf("1. Find it", "2. Fine-tune", "3. My music").forEachIndexed { i, name ->
            val b = button(name, CARD, INK) { showTab(i) }
            tabRow.addView(b, LinearLayout.LayoutParams(0, dp(48), 1f).apply { setMargins(dp(4), 0, dp(4), 0) })
            tabs.add(b)
        }
        root.addView(tabRow)

        scroll = ScrollView(this)
        content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(18), dp(16), dp(18), dp(40)) }
        scroll.addView(content)
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)
        showTab(0)
        ui.postDelayed(ticker, 10_000)
        Updater.schedule(this)
        checkUpdates()
    }

    private var updLine: TextView? = null

    override fun onResume() { super.onResume(); refreshUpdLine(null) }

    private fun refreshUpdLine(status: String?) {
        val v = "Version ${Updater.installedName(this)}"
        updLine?.text = when {
            !packageManager.canRequestPackageInstalls() -> "$v · Tap here to allow automatic updates"
            status != null -> "$v · $status"
            else -> "$v · Updates on (tap to check)"
        }
    }

    private fun checkUpdates() {
        refreshUpdLine("Checking…")
        Thread {
            val s = try { Updater.checkAndInstall(this) } catch (e: Exception) { "Couldn't check right now" }
            ui.post { refreshUpdLine(s) }
        }.start()
    }

    override fun onPause() { super.onPause(); synth.stop(); tPlaying = -1 }
    override fun onDestroy() { super.onDestroy(); player?.release(); KeepAlive.set(this, false); ui.removeCallbacksAndMessages(null); wake?.let { if (it.isHeld) it.release() } }

    // ---------- small UI helpers ----------
    private fun text(s: String, size: Float = 17f, color: Int = INK, bold: Boolean = false) = TextView(this).apply {
        text = s; textSize = size; setTextColor(color); if (bold) typeface = Typeface.DEFAULT_BOLD
        setLineSpacing(0f, 1.15f)
    }

    private fun bg(color: Int, stroke: Int? = null) = GradientDrawable().apply {
        setColor(color); cornerRadius = dp(14).toFloat(); stroke?.let { setStroke(dp(2), it) }
    }

    private fun button(label: String, color: Int, txt: Int, onClick: () -> Unit) = Button(this).apply {
        text = label; isAllCaps = false; textSize = 16f; setTextColor(txt); background = bg(color)
        typeface = Typeface.DEFAULT_BOLD; stateListAnimator = null
        setOnClickListener { onClick() }
    }

    private fun add(v: View, top: Int = 10) {
        content.addView(v, LinearLayout.LayoutParams(-1, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(top) })
    }

    private fun bigButton(label: String, color: Int, txt: Int, top: Int = 12, onClick: () -> Unit): Button {
        val b = button(label, color, txt, onClick).apply { textSize = 19f }
        content.addView(b, LinearLayout.LayoutParams(-1, dp(60)).apply { topMargin = dp(top) })
        return b
    }

    private fun label(s: String) = add(text(s, 15f, MUTED, bold = true), 18)

    /** Segmented choice. */
    private fun seg(options: List<String>, selected: Int, onPick: (Int) -> Unit) {
        val row = LinearLayout(this)
        val btns = ArrayList<Button>()
        options.forEachIndexed { i, o ->
            val b = button(o, CARD, INK) {}
            btns.add(b)
            row.addView(b, LinearLayout.LayoutParams(0, dp(52), 1f).apply { setMargins(dp(3), 0, dp(3), 0) })
        }
        fun paint(sel: Int) = btns.forEachIndexed { j, b ->
            b.background = if (j == sel) bg(HERO) else bg(CARD, LINE); b.setTextColor(if (j == sel) Color.WHITE else INK)
        }
        paint(selected)
        btns.forEachIndexed { i, b -> b.setOnClickListener { paint(i); onPick(i) } }
        add(row, 6)
    }

    private fun volumeSlider() {
        label("Volume (start low, bring it up slowly)")
        val sb = SeekBar(this).apply {
            max = 100; progress = volume
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, p: Int, u: Boolean) { volume = p; synth.vol = p / 100f }
                override fun onStartTrackingTouch(s: SeekBar?) {}
                override fun onStopTrackingTouch(s: SeekBar?) {}
            })
        }
        content.addView(sb, LinearLayout.LayoutParams(-1, dp(48)))
        synth.vol = volume / 100f
    }

    private fun card(s: String, color: Int = CARD, txt: Int = INK) = add(text(s, 16f, txt).apply {
        background = bg(color); setPadding(dp(14), dp(12), dp(14), dp(12))
    }, 12)

    private fun fmt(hz: Double) = String.format(Locale.US, "%,d Hz", hz.roundToInt())
    private fun clampHz(h: Double) = h.coerceIn(MIN_HZ, MAX_HZ)
    private fun word(h: Double) = when { h < 500 -> "low hum"; h < 2000 -> "middle"; h < 6000 -> "high"; else -> "very high" }

    private fun applySynth(hz: Double, qq: Double) {
        synth.freq = hz; synth.q = qq; synth.noise = noise; synth.pan = ear
    }

    private fun showTab(i: Int) {
        synth.stop(); tPlaying = -1
        tab = i
        tabs.forEachIndexed { j, b ->
            b.background = if (j == i) bg(LIME) else bg(CARD); b.setTextColor(if (j == i) 0xFF14201D.toInt() else INK)
        }
        content.removeAllViews()
        when (i) { 0 -> buildFind(); 1 -> buildTune(); else -> buildMusic() }
        scroll.scrollTo(0, 0)
    }

    // ---------- 1. Find it ----------
    private fun buildFind() {
        card("Put on headphones. Start with the volume all the way down. Keep it quieter than your ringing.", CORAL, 0xFF1B0B07.toInt())
        label("What does it sound like?")
        seg(listOf("Static / hiss", "Ringing / whistle"), if (noise) 0 else 1) { noise = it == 0; showTab(0) }
        label("Which ear?")
        seg(listOf("Left", "Both", "Right"), (ear + 1).toInt()) { ear = (it - 1).toFloat(); synth.pan = ear }
        if (noise) {
            label("How wide is the static?")
            seg(listOf("Thin", "Medium", "Wide"), when { q >= 8 -> 0; q >= 3 -> 1; else -> 2 }) {
                q = listOf(8.0, 3.0, 0.9)[it]; synth.q = q
            }
        }

        val hzText = text(fmt(cur), 46f, Color.WHITE, bold = true).apply { gravity = Gravity.CENTER }
        val wordText = text(word(cur), 16f, MUTED).apply { gravity = Gravity.CENTER }
        add(hzText, 18); add(wordText, 0)
        fun update() {
            hzText.text = fmt(cur); wordText.text = word(cur); synth.freq = cur
            prefs.edit().putFloat("lastHz", cur.toFloat()).apply()
        }

        val knob = KnobView(this)
        knob.onTurn = { oct -> cur = clampHz(cur * 2.0.pow(oct)); update() }
        add(knob, 8)
        add(text("Turn the knob. Clockwise = higher.", 14f, MUTED).apply { gravity = Gravity.CENTER }, 0)

        val fineRow = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        val sw = Switch(this).apply {
            text = "Fine tuning (slow knob)"; textSize = 16f; setTextColor(INK); isChecked = knob.fine
            setOnCheckedChangeListener { _, c -> knob.fine = c }
        }
        fineRow.addView(sw, LinearLayout.LayoutParams(-1, dp(52)))
        add(fineRow, 4)

        val nud = LinearLayout(this)
        nud.addView(button("◀ a hair lower", CARD, INK) { cur = clampHz(cur * 0.99); update() }, LinearLayout.LayoutParams(0, dp(52), 1f).apply { rightMargin = dp(4) })
        nud.addView(button("a hair higher ▶", CARD, INK) { cur = clampHz(cur * 1.01); update() }, LinearLayout.LayoutParams(0, dp(52), 1f).apply { leftMargin = dp(4) })
        add(nud, 6)

        volumeSlider()

        var play: Button? = null
        play = bigButton(if (synth.isPlaying) "■ Stop" else "▶ Play", CORAL, 0xFF1B0B07.toInt()) {
            if (synth.isPlaying) { synth.stop(); play!!.text = "▶ Play"; play!!.background = bg(CORAL) }
            else { applySynth(cur, q); synth.start(); play!!.text = "■ Stop"; play!!.background = bg(LIME) }
        }
        bigButton("Close enough → fine-tune it", HERO, Color.WHITE) {
            tPhase = -1; tCenter = cur; tQ = q; showTab(1)
        }
        add(text("Tip: real tinnitus is often an octave off from where people first land. Step 2 checks for that.", 14f, MUTED), 14)
    }

    // ---------- 2. Fine-tune ----------
    private fun newRound() {
        tPlaying = -1; synth.stop()
        tRound++
        val opts = when (tPhase) {
            0 -> listOf(tCenter / 2, tCenter, tCenter * 2).map { Opt(clampHz(it), tQ) }.distinct()
            1 -> listOf(tCenter * 2.0.pow(-tStep), tCenter, tCenter * 2.0.pow(tStep)).map { Opt(clampHz(it), tQ) }.distinct()
            else -> listOf(8.0, 3.0, 0.9).map { Opt(tCenter, it) }
        }
        tOpts = opts.shuffled()
    }

    private fun pick(o: Opt) {
        when (tPhase) {
            0 -> { tCenter = o.hz; tPhase = 1; tStep = 1.0 / 6; tMoves = 0 }
            1 -> {
                if (abs(o.hz - tCenter) < 0.01) { tStep /= 2; tMoves = 0 }
                else { tCenter = o.hz; tMoves++; if (tMoves >= 3) { tStep /= 2; tMoves = 0 } }
                if (tStep < 1.0 / 60 || tRound >= 16) tPhase = if (noise) 2 else 3
            }
            2 -> { tQ = o.q; tPhase = 3 }
        }
        if (tPhase != 3) newRound() else { synth.stop(); tPlaying = -1 }
        showTabKeepScroll()
    }

    private fun showTabKeepScroll() { content.removeAllViews(); buildTune() }

    private fun buildTune() {
        when (tPhase) {
            -1 -> {
                add(text("Fine-tune", 28f, Color.WHITE, bold = true), 4)
                add(text("Starting from ${fmt(tCenter)}. Each round plays three sounds, A, B and C, in a random order. " +
                    "Tap each one as often as you like, then pick the one most like your sound. About 10 rounds, 5 minutes.\n\n" +
                    "First round checks you're in the right octave. Then the steps get smaller and smaller.", 17f), 10)
                if (noise) add(text("Last round picks how wide your static is.", 17f), 8)
                volumeSlider()
                bigButton("Start", CORAL, 0xFF1B0B07.toInt()) { tPhase = 0; tRound = 0; newRound(); showTabKeepScroll() }
            }
            3 -> {
                val hz = tCenter
                add(text("Your match", 16f, MUTED, bold = true), 4)
                add(text(fmt(hz), 48f, Color.WHITE, bold = true).apply { gravity = Gravity.CENTER }, 6)
                if (noise) add(text("Static, " + widthName(tQ) + " band", 16f, MUTED).apply { gravity = Gravity.CENTER }, 0)
                bigButton("Save this match", LIME, 0xFF14201D.toInt()) {
                    saveMatch(hz, tQ); Toast.makeText(this, "Saved", Toast.LENGTH_SHORT).show(); tPhase = -1; tCenter = hz; showTabKeepScroll()
                }
                bigButton("Do it again", CARD, INK) { tPhase = 0; tRound = 0; newRound(); showTabKeepScroll() }
            }
            else -> {
                val stage = when (tPhase) { 0 -> "Octave check"; 1 -> "Narrowing in"; else -> "How wide is it?" }
                add(text("Round $tRound · $stage", 22f, Color.WHITE, bold = true), 4)
                add(text("Tap A, B and C to hear each. Then pick the closest.", 16f, MUTED), 6)
                volumeSlider()
                val names = listOf("A", "B", "C")
                tOpts.forEachIndexed { i, o ->
                    val row = LinearLayout(this)
                    val playing = tPlaying == i
                    val pb = button(if (playing) "■ ${names[i]} playing" else "▶ Play ${names[i]}", if (playing) LIME else CARD,
                        if (playing) 0xFF14201D.toInt() else INK) {
                        if (tPlaying == i) { synth.stop(); tPlaying = -1 }
                        else { applySynth(o.hz, o.q); synth.start(); tPlaying = i }
                        showTabKeepScroll()
                    }
                    if (!playing) pb.background = bg(CARD, LINE)
                    row.addView(pb, LinearLayout.LayoutParams(0, dp(64), 1.4f).apply { rightMargin = dp(6) })
                    row.addView(button("This one", HERO, Color.WHITE) { pick(o) }, LinearLayout.LayoutParams(0, dp(64), 1f))
                    add(row, 12)
                }
                add(text("Can't tell them apart? Pick any. The steps get smaller as you go, so near-ties are normal at the end.", 14f, MUTED), 16)
                bigButton("Start over", CARD, INK, 20) { tPhase = -1; synth.stop(); tPlaying = -1; showTabKeepScroll() }
            }
        }
        history()
    }

    private fun widthName(qq: Double) = when { qq >= 8 -> "thin"; qq >= 3 -> "medium"; else -> "wide" }

    private fun matches(): JSONArray = try { JSONArray(prefs.getString("matches", "[]")) } catch (_: Exception) { JSONArray() }

    private fun saveMatch(hz: Double, qq: Double) {
        val a = matches()
        a.put(JSONObject().put("hz", hz).put("q", qq).put("noise", noise).put("ear", ear.toDouble())
            .put("t", SimpleDateFormat("MMM d, h:mm a", Locale.US).format(Date())))
        prefs.edit().putString("matches", a.toString()).putFloat("useHz", (medianHz() ?: hz).toFloat()).apply()
    }

    /** Median of the last 5 matches. Tinnitus matches wobble day to day, so we average sessions. */
    private fun medianHz(): Double? {
        val a = matches(); if (a.length() == 0) return null
        val xs = (max(0, a.length() - 5) until a.length()).map { a.getJSONObject(it).getDouble("hz") }.sorted()
        return if (xs.size % 2 == 1) xs[xs.size / 2] else sqrt(xs[xs.size / 2 - 1] * xs[xs.size / 2])
    }

    private fun history() {
        val a = matches()
        if (a.length() == 0) return
        add(text("Saved matches", 20f, Color.WHITE, bold = true), 28)
        for (i in a.length() - 1 downTo max(0, a.length() - 8)) {
            val o = a.getJSONObject(i)
            val kind = if (o.optBoolean("noise", true)) "static, ${widthName(o.optDouble("q", 3.0))}" else "tone"
            add(text("${fmt(o.getDouble("hz"))}  ·  $kind  ·  ${o.optString("t")}", 15f, INK), 4)
        }
        medianHz()?.let { card("Your number: ${fmt(it)} (middle of your last ${min(5, a.length())}). Do a few sessions on different days for the best number.", HERO, Color.WHITE) }
        val clear = TextView(this).apply {
            text = "Clear saved matches"; textSize = 15f; setTextColor(CORAL); setPadding(0, dp(12), 0, dp(12))
            setOnClickListener { prefs.edit().remove("matches").apply(); showTabKeepScroll() }
        }
        add(clear, 4)
    }

    // ---------- 3. My music ----------
    private val pickSongs = 41

    private fun buildMusic() {
        val use = prefs.getFloat("useHz", (medianHz() ?: cur).toFloat()).toDouble()
        add(text("Quiet my songs", 28f, Color.WHITE, bold = true), 4)
        add(text("Pick songs you love. Quiet Tune cuts out the band around your number and saves new copies in Music › Quiet Tune.", 16f, MUTED), 6)

        label("Frequency to remove (Hz)")
        val row = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        val et = EditText(this).apply {
            setText(use.roundToInt().toString()); inputType = InputType.TYPE_CLASS_NUMBER; textSize = 24f
            setTextColor(Color.WHITE); background = bg(CARD, LINE); setPadding(dp(14), dp(8), dp(14), dp(8))
        }
        row.addView(et, LinearLayout.LayoutParams(0, dp(60), 1f).apply { rightMargin = dp(8) })
        medianHz()?.let { m ->
            row.addView(button("Use my match", HERO, Color.WHITE) { et.setText(m.roundToInt().toString()) }, LinearLayout.LayoutParams(-2, dp(60)))
        }
        add(row, 6)

        label("How much to cut")
        val widths = listOf(1.0 / 3, 0.5, 1.0)
        var wSel = prefs.getInt("wSel", 1)
        seg(listOf("Narrow", "Half octave ★", "Wide"), wSel) { wSel = it; prefs.edit().putInt("wSel", it).apply() }

        val status = text("", 16f, LIME)
        val bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { max = 1000; visibility = View.GONE }
        bigButton(if (working) "Working…" else "Choose songs…", CORAL, 0xFF1B0B07.toInt()) {
            if (working) return@bigButton
            val hz = et.text.toString().toDoubleOrNull()
            if (hz == null || hz < MIN_HZ || hz > MAX_HZ) { status.text = "Enter a number between 250 and 12000."; return@bigButton }
            prefs.edit().putFloat("useHz", hz.toFloat()).apply()
            startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE); type = "audio/*"; putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
            }, pickSongs)
        }
        add(bar, 10); add(status, 6)
        statusView = status; barView = bar
        widthGetter = { widths[wSel] }

        // listen
        add(text("Listen", 28f, Color.WHITE, bold = true), 30)
        val mins = todaySeconds() / 60
        add(text("Today: $mins of 120 minutes", 18f, if (mins >= 120) LIME else INK, bold = true), 6)
        val p = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { max = 120; progress = mins.toInt().coerceAtMost(120) }
        add(p, 6)
        add(text("The studies used about 2 hours a day for 3 months, at a comfortable volume. Only songs made here are quieted.", 14f, MUTED), 6)

        loadSongs()
        val nowPlaying = text(if (songIdx in songs.indices) "▶ " + songs[songIdx].second else "", 16f, LIME)
        val ctl = LinearLayout(this)
        val playing = player?.isPlaying == true
        ctl.addView(button(if (playing) "❚❚ Pause" else "▶ Play", LIME, 0xFF14201D.toInt()) { togglePlay() }, LinearLayout.LayoutParams(0, dp(60), 1.2f).apply { rightMargin = dp(6) })
        ctl.addView(button("Next ▶▶", CARD, INK) { next() }, LinearLayout.LayoutParams(0, dp(60), 1f).apply { rightMargin = dp(6) })
        ctl.addView(button(if (shuffle) "Shuffle on" else "Shuffle off", if (shuffle) HERO else CARD, INK) { shuffle = !shuffle; showTab(2) }, LinearLayout.LayoutParams(0, dp(60), 1f))
        add(ctl, 12)
        add(nowPlaying, 8)

        if (songs.isEmpty()) add(text("No quieted songs yet. Choose some above.", 15f, MUTED), 10)
        songs.forEachIndexed { i, (_, name) ->
            add(text(name.removeSuffix(".m4a"), 16f, if (i == songIdx) LIME else INK).apply {
                background = bg(CARD); setPadding(dp(14), dp(12), dp(14), dp(12))
                setOnClickListener { playAt(i) }
            }, 6)
        }
        if (checkSelfPermission(Manifest.permission.READ_MEDIA_AUDIO) != PackageManager.PERMISSION_GRANTED && !prefs.getBoolean("askedPerm", false)) {
            prefs.edit().putBoolean("askedPerm", true).apply()
            requestPermissions(arrayOf(Manifest.permission.READ_MEDIA_AUDIO, Manifest.permission.POST_NOTIFICATIONS), 7)
        }
    }

    private var statusView: TextView? = null
    private var barView: ProgressBar? = null
    private var widthGetter: () -> Double = { 0.5 }

    override fun onRequestPermissionsResult(r: Int, p: Array<out String>, g: IntArray) {
        super.onRequestPermissionsResult(r, p, g); if (tab == 2) showTab(2)
    }

    @Deprecated("simple activity result")
    override fun onActivityResult(req: Int, res: Int, data: Intent?) {
        super.onActivityResult(req, res, data)
        if (req != pickSongs || res != RESULT_OK || data == null) return
        val uris = ArrayList<Uri>()
        data.clipData?.let { cd -> for (i in 0 until cd.itemCount) uris.add(cd.getItemAt(i).uri) }
        if (uris.isEmpty()) data.data?.let { uris.add(it) }
        if (uris.isEmpty()) return
        val hz = prefs.getFloat("useHz", 5120f).toDouble()
        val w = widthGetter()
        working = true
        wake = (getSystemService(POWER_SERVICE) as PowerManager).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "qt:work").apply { acquire(60 * 60 * 1000L) }
        barView?.visibility = View.VISIBLE
        Thread {
            var done = 0; var failed = 0
            for ((i, u) in uris.withIndex()) {
                val name = Notcher.displayName(this, u)
                ui.post { statusView?.text = "Song ${i + 1} of ${uris.size}: $name" }
                try {
                    Notcher.process(this, u, hz, w) { f -> ui.post { barView?.progress = (f * 1000).toInt() } }
                    done++
                } catch (e: Exception) { failed++ }
            }
            ui.post {
                working = false; wake?.let { if (it.isHeld) it.release() }
                val msg = "Done: $done song${if (done == 1) "" else "s"} quieted at ${hz.roundToInt()} Hz." + if (failed > 0) " $failed couldn't be read." else ""
                if (tab == 2) showTab(2)
                statusView?.text = msg
            }
        }.start()
    }

    private fun loadSongs() {
        val list = ArrayList<Pair<Uri, String>>()
        try {
            contentResolver.query(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                arrayOf(MediaStore.Audio.Media._ID, MediaStore.Audio.Media.DISPLAY_NAME),
                "${MediaStore.Audio.Media.RELATIVE_PATH} LIKE ?", arrayOf("${Notcher.FOLDER}%"),
                "${MediaStore.Audio.Media.DISPLAY_NAME} ASC")?.use { c ->
                while (c.moveToNext()) list.add(ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, c.getLong(0)) to c.getString(1))
            }
        } catch (_: Exception) {}
        val playingUri = songs.getOrNull(songIdx)?.first
        songs = list
        songIdx = if (playingUri != null) list.indexOfFirst { it.first == playingUri } else -1
    }

    private fun togglePlay() {
        val p = player
        if (p != null && p.isPlaying) { p.pause(); KeepAlive.set(this, false) }
        else if (p != null && songIdx >= 0) { p.start(); KeepAlive.set(this, true) }
        else if (songs.isNotEmpty()) playAt(if (shuffle) songs.indices.random() else 0)
        showTab(2)
    }

    private fun next() {
        if (songs.isEmpty()) return
        playAt(if (shuffle && songs.size > 1) (songs.indices - songIdx).random() else (songIdx + 1) % songs.size)
    }

    private fun playAt(i: Int) {
        player?.release()
        songIdx = i
        player = MediaPlayer().apply {
            setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
            setWakeMode(this@MainActivity, PowerManager.PARTIAL_WAKE_LOCK)
            setDataSource(this@MainActivity, songs[i].first)
            setOnCompletionListener { next() }
            setOnPreparedListener { it.start(); KeepAlive.set(this@MainActivity, true); if (tab == 2) showTab(2) }
            prepareAsync()
        }
    }

    private fun dayKey() = "sec_" + SimpleDateFormat("yyyyMMdd", Locale.US).format(Date())
    private fun todaySeconds() = prefs.getLong(dayKey(), 0L)

    private val ticker = object : Runnable {
        override fun run() {
            if (player?.isPlaying == true) prefs.edit().putLong(dayKey(), todaySeconds() + 10).apply()
            ui.postDelayed(this, 10_000)
        }
    }
}
