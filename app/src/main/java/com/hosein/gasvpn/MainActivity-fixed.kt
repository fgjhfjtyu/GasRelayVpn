package com.hosein.gasvpn

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Intent
import android.content.SharedPreferences
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.*
import org.json.JSONObject
import java.io.File
import java.net.InetSocketAddress
import java.net.Socket

/** Server list in the style of v2rayNG: profiles, a "+" menu, one big connect button and a choice of engine. */
class MainActivity : Activity() {
    private lateinit var prefs: SharedPreferences
    private lateinit var listBox: LinearLayout
    private lateinit var status: TextView
    private lateinit var engineChip: TextView
    private lateinit var fab: TextView
    private val pings = HashMap<String, String>()
    private var pending: (() -> Unit)? = null

    // ---------------------------------------------------------------- look & feel
    private val cBg = Color.parseColor("#0E1120")
    private val cCard = Color.parseColor("#161A2D")
    private val cSel = Color.parseColor("#1B2142")
    private val cStroke = Color.parseColor("#252B4A")
    private val cInput = Color.parseColor("#0E1224")
    private val cText = Color.parseColor("#E8EAF8")
    private val cMuted = Color.parseColor("#8E97C2")
    private val cIndigo = Color.parseColor("#4F46E5")
    private val cTeal = Color.parseColor("#14B8A6")
    private val cDanger = Color.parseColor("#F87171")

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun shape(color: Int, radius: Int, strokeColor: Int = 0, strokeDp: Int = 0) = GradientDrawable().apply {
        setColor(color); cornerRadius = dp(radius).toFloat()
        if (strokeDp > 0) setStroke(dp(strokeDp), strokeColor)
    }
    private fun ripple(bg: android.graphics.drawable.Drawable) =
        RippleDrawable(ColorStateList.valueOf(Color.parseColor("#33FFFFFF")), bg, null)
    private fun lp(top: Int = 0, bottom: Int = 0, w: Int = ViewGroup.LayoutParams.MATCH_PARENT) =
        LinearLayout.LayoutParams(w, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(top); bottomMargin = dp(bottom) }
    private fun label(t: String, size: Float, color: Int, bold: Boolean = false) = TextView(this).apply {
        text = t; textSize = size; setTextColor(color)
        if (bold) typeface = Typeface.DEFAULT_BOLD
    }
    private fun iconButton(glyph: String, size: Float = 22f, onClick: (View) -> Unit) = TextView(this).apply {
        text = glyph; textSize = size; setTextColor(cText); gravity = Gravity.CENTER
        background = ripple(shape(Color.TRANSPARENT, 22))
        layoutParams = LinearLayout.LayoutParams(dp(44), dp(44))
        setOnClickListener(onClick)
    }
    private fun field(hint: String, value: String, ltr: Boolean = true) = EditText(this).apply {
        this.hint = hint; setText(value); textSize = 14f
        setTextColor(cText); setHintTextColor(Color.parseColor("#5C6590"))
        background = shape(cInput, 12, cStroke, 1)
        setPadding(dp(14), dp(12), dp(14), dp(12)); setSingleLine(true)
        if (ltr) { textDirection = View.TEXT_DIRECTION_LTR; gravity = Gravity.START }
    }
    private fun dialog() = AlertDialog.Builder(this, AlertDialog.THEME_DEVICE_DEFAULT_DARK)

    // ---------------------------------------------------------------- screen
    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        prefs = getSharedPreferences("cfg", MODE_PRIVATE)
        if (Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf("android.permission.POST_NOTIFICATIONS"), 0)
        migrate()

        val root = FrameLayout(this).apply { setBackgroundColor(cBg); layoutDirection = View.LAYOUT_DIRECTION_RTL; textDirection = View.TEXT_DIRECTION_RTL }
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        // toolbar: logo + title, "+" and overflow
        val logo = FrameLayout(this).apply {
            clipToOutline = true
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(v: View, o: android.graphics.Outline) { o.setRoundRect(0, 0, v.width, v.height, dp(12).toFloat()) }
            }
        }
        logo.addView(ImageView(this).apply { setImageResource(R.drawable.ic_launcher_background); scaleType = ImageView.ScaleType.CENTER_CROP }, FrameLayout.LayoutParams(dp(40), dp(40)))
        logo.addView(ImageView(this).apply { setImageResource(R.drawable.ic_launcher_foreground); scaleType = ImageView.ScaleType.CENTER_CROP }, FrameLayout.LayoutParams(dp(60), dp(60), Gravity.CENTER))
        val bar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(16), dp(14), dp(10), dp(8)) }
        bar.addView(logo, LinearLayout.LayoutParams(dp(40), dp(40)).apply { marginEnd = dp(12) })
        val titles = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        titles.addView(label("GasRelay VPN", 19f, cText, true))
        titles.addView(label("فهرست سرورها", 12f, cMuted))
        bar.addView(titles, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        bar.addView(iconButton("＋", 26f) { showAddMenu(it) })
        bar.addView(iconButton("⋮", 24f) { showMoreMenu(it) })
        col.addView(bar)

        listBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(14), dp(2), dp(14), dp(120)) }
        col.addView(ScrollView(this).apply { addView(listBox) }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        root.addView(col, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        // bottom bar: status + engine chip + connect button
        status = label("قطع است", 14f, cText, true).apply { setSingleLine(false) }
        engineChip = label("", 12f, cTeal, true).apply {
            background = shape(Color.parseColor("#12203A"), 12, Color.parseColor("#1E5A5A"), 1)
            setPadding(dp(12), dp(6), dp(12), dp(6))
            setOnClickListener { chooseEngine() }
        }
        fab = TextView(this).apply {
            textSize = 24f; setTextColor(Color.WHITE); gravity = Gravity.CENTER; typeface = Typeface.DEFAULT_BOLD
            setOnClickListener { toggle() }
        }
        val info = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        info.addView(status, lp())
        info.addView(engineChip, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) })
        val bottom = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            background = shape(cCard, 26, cStroke, 1); setPadding(dp(18), dp(12), dp(12), dp(12))
        }
        bottom.addView(info, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        bottom.addView(fab, LinearLayout.LayoutParams(dp(62), dp(62)))
        root.addView(bottom, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM).apply {
            setMargins(dp(14), 0, dp(14), dp(14))
        })
        setContentView(root)
        render()
    }

    private fun active() = prefs.getString(VpnState.ACTIVE, "").orEmpty()
    private fun engine() = prefs.getString("engine", "singbox").orEmpty()
    private fun selectedId() = prefs.getString("selected", "").orEmpty()

    private fun render() {
        listBox.removeAllViews()
        val list = Profiles.load(prefs)
        if (list.isEmpty()) {
            val e = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; setPadding(dp(24), dp(60), dp(24), dp(24)) }
            e.addView(label("هنوز سروری اضافه نکرده‌ای", 16f, cText, true).apply { gravity = Gravity.CENTER })
            e.addView(label("با دکمه ＋ بالا لینک را از کلیپ‌بورد وارد کن یا یک Google Apps Script اضافه کن.", 13f, cMuted).apply { gravity = Gravity.CENTER }, lp(top = 8))
            listBox.addView(e)
        }
        val sel = selectedId()
        for (p in list) listBox.addView(row(p, p.id == sel), lp(top = 10))
        refreshState()
    }

    private fun row(p: Profile, selected: Boolean): View {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            background = ripple(shape(if (selected) cSel else cCard, 16, if (selected) cIndigo else cStroke, if (selected) 2 else 1))
            setPadding(dp(12), dp(12), dp(4), dp(12))
            setOnClickListener { prefs.edit().putString("selected", p.id).apply(); render() }
        }
        card.addView(View(this).apply { background = shape(if (selected) cTeal else Color.TRANSPARENT, 4) },
            LinearLayout.LayoutParams(dp(4), dp(38)).apply { marginEnd = dp(12) })
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(label(p.name, 15f, cText, true).apply { setSingleLine(true); ellipsize = android.text.TextUtils.TruncateAt.END })
        val sub = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        sub.addView(label(p.tag(), 11f, cTeal, true).apply {
            background = shape(Color.parseColor("#12203A"), 6); setPadding(dp(6), dp(1), dp(6), dp(1))
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(8) })
        sub.addView(label(p.subtitle(), 12f, cMuted).apply { setSingleLine(true); ellipsize = android.text.TextUtils.TruncateAt.END; textDirection = View.TEXT_DIRECTION_LTR })
        col.addView(sub, lp(top = 4))
        card.addView(col, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        pings[p.id]?.let { t ->
            card.addView(label(t, 12f, if (t.endsWith("ms")) cTeal else if (t == "…") cMuted else cDanger, true),
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(4); marginStart = dp(4) })
        }
        card.addView(iconButton("⋮", 20f) { showRowMenu(it, p) })
        return card
    }

    private fun refreshState() {
        val on = active().isNotEmpty()
        fab.text = if (on) "■" else "▶"
        fab.background = ripple(if (on) shape(cDanger, 31) else GradientDrawable(GradientDrawable.Orientation.RIGHT_LEFT, intArrayOf(cIndigo, cTeal)).apply { cornerRadius = dp(31).toFloat() })
        engineChip.text = "موتور: " + (if (engine() == "xray") "Xray" else "sing-box") + "  ▾"
        status.text = prefs.getString(VpnState.STATUS, "").orEmpty().ifEmpty { if (on) "متصل" else "قطع است" }
    }

    // ---------------------------------------------------------------- menus
    private fun showAddMenu(anchor: View) {
        val m = PopupMenu(this, anchor)
        m.menu.add(0, 1, 0, "وارد کردن از کلیپ‌بورد")
        m.menu.add(0, 2, 1, "افزودن Google Apps Script")
        m.menu.add(0, 3, 2, "افزودن دستی لینک یا JSON")
        m.menu.add(0, 4, 3, "وارد کردن از فایل JSON")
        m.setOnMenuItemClickListener {
            when (it.itemId) {
                1 -> {
                    val cm = getSystemService(ClipboardManager::class.java)
                    val t = cm.primaryClip?.takeIf { c -> c.itemCount > 0 }?.getItemAt(0)?.coerceToText(this)?.toString().orEmpty()
                    if (t.isBlank()) toast("کلیپ‌بورد خالی است") else importText(t)
                }
                2 -> editGas(null)
                3 -> addManual()
                4 -> startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply { addCategory(Intent.CATEGORY_OPENABLE); type = "*/*" }, 2)
            }
            true
        }
        m.show()
    }

    private fun showMoreMenu(anchor: View) {
        val m = PopupMenu(this, anchor)
        m.menu.add(0, 1, 0, "تست همه سرورها")
        m.menu.add(0, 2, 1, "انتخاب موتور")
        m.menu.add(0, 3, 2, "خروجی گواهی CA رله")
        m.menu.add(0, 4, 3, "حذف همه سرورها")
        m.setOnMenuItemClickListener {
            when (it.itemId) {
                1 -> testAll()
                2 -> chooseEngine()
                3 -> exportCa()
                4 -> dialog().setTitle("حذف همه سرورها؟").setNegativeButton("لغو", null)
                    .setPositiveButton("حذف") { _, _ -> Profiles.save(prefs, emptyList()); prefs.edit().putString("selected", "").apply(); render() }.show()
            }
            true
        }
        m.show()
    }

    private fun showRowMenu(anchor: View, p: Profile) {
        val m = PopupMenu(this, anchor)
        m.menu.add(0, 1, 0, "تست تأخیر")
        m.menu.add(0, 2, 1, "ویرایش")
        if (p.data.has("uri")) m.menu.add(0, 3, 2, "کپی لینک")
        m.menu.add(0, 4, 3, "حذف")
        m.setOnMenuItemClickListener {
            when (it.itemId) {
                1 -> testOne(p)
                2 -> if (p.type == "gas") editGas(p) else rename(p)
                3 -> { getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("link", p.data.optString("uri"))); toast("لینک کپی شد") }
                4 -> { val l = Profiles.load(prefs).filter { x -> x.id != p.id }; Profiles.save(prefs, l)
                    if (selectedId() == p.id) prefs.edit().putString("selected", l.firstOrNull()?.id ?: "").apply(); render() }
            }
            true
        }
        m.show()
    }

    private fun chooseEngine() {
        val names = arrayOf("sing-box", "Xray (هسته v2rayNG)")
        dialog().setTitle("موتور پروکسی").setSingleChoiceItems(names, if (engine() == "xray") 1 else 0) { d, w ->
            prefs.edit().putString("engine", if (w == 1) "xray" else "singbox").apply()
            d.dismiss(); refreshState()
            if (active().isNotEmpty()) toast("موتور جدید در اتصال بعدی اعمال می‌شود")
        }.show()
    }

    // ---------------------------------------------------------------- add / edit
    private fun add(p: Profile) {
        val l = Profiles.load(prefs); l.add(p); Profiles.save(prefs, l)
        if (selectedId().isEmpty()) prefs.edit().putString("selected", p.id).apply()
    }

    private fun importText(raw: String, quiet: Boolean = false) {
        val t = raw.trim()
        var ok = 0; var bad = 0
        try {
            if (t.startsWith("{")) {
                JSONObject(t)
                add(Profile(Profiles.newId(), "sbjson", "sing-box JSON", JSONObject().put("cfg", t))); ok++
            } else if (t.startsWith("[")) {
                SingBoxProfile.parse(t).forEach { add(Profile(Profiles.newId(), "proxy", it.name, JSONObject().put("ob", it.outbound))); ok++ }
            } else {
                t.lineSequence().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }.forEach { line ->
                    try {
                        val pr = SingBoxProfile.parse(line).first()
                        add(Profile(Profiles.newId(), "proxy", pr.name, JSONObject().put("ob", pr.outbound).put("uri", line))); ok++
                    } catch (_: Exception) { bad++ }
                }
            }
        } catch (e: Exception) { if (!quiet) toast("ورودی نامعتبر: ${e.message}"); return }
        if (quiet) return
        toast(if (ok == 0) "هیچ سرور معتبری پیدا نشد" else "$ok سرور اضافه شد" + if (bad > 0) " ($bad خط نامعتبر)" else "")
        render()
    }

    private fun addManual() {
        val f = EditText(this).apply {
            hint = "vless://… vmess://… trojan://… ss://… hysteria2://… یا JSON"
            minLines = 5; gravity = Gravity.TOP or Gravity.START; textSize = 13f
            setTextColor(cText); setHintTextColor(Color.parseColor("#5C6590")); textDirection = View.TEXT_DIRECTION_LTR
            background = shape(cInput, 12, cStroke, 1); setPadding(dp(14), dp(12), dp(14), dp(12))
        }
        dialog().setTitle("افزودن لینک یا JSON").setView(FrameLayout(this).apply { setPadding(dp(20), dp(8), dp(20), 0); addView(f) })
            .setNegativeButton("لغو", null).setPositiveButton("افزودن") { _, _ -> importText(f.text.toString()) }.show()
    }

    private fun rename(p: Profile) {
        val f = field("نام", p.name, false)
        dialog().setTitle("ویرایش نام").setView(FrameLayout(this).apply { setPadding(dp(20), dp(8), dp(20), 0); addView(f) })
            .setNegativeButton("لغو", null).setPositiveButton("ذخیره") { _, _ ->
                val l = Profiles.load(prefs); l.find { it.id == p.id }?.name = f.text.toString().ifBlank { p.name }; Profiles.save(prefs, l); render()
            }.show()
    }

    private fun editGas(existing: Profile?) {
        val d = existing?.data ?: JSONObject()
        val fName = field("نام", existing?.name ?: "Google Apps Script", false)
        val fId = field("Deployment ID یا آدرس کامل …/exec", d.optString("id"))
        val fKey = field("AUTH_KEY (همان رمز داخل اسکریپت)", d.optString("key"))
        val fIp = field("Front IP", d.optString("ip", "216.239.38.120"))
        val fSni = field("Front SNI", d.optString("sni", "www.google.com"))
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(8), dp(20), 0) }
        listOf(fName, fId, fKey, fIp, fSni).forEach { box.addView(it, lp(bottom = 8)) }
        dialog().setTitle(if (existing == null) "افزودن Google Apps Script" else "ویرایش Google Apps Script")
            .setView(ScrollView(this).apply { addView(box) }).setNegativeButton("لغو", null)
            .setPositiveButton("ذخیره") { _, _ ->
                val id = Relay.normalizeId(fId.text.toString())
                if (id.isEmpty()) { toast("Deployment ID را وارد کن"); return@setPositiveButton }
                val key = fKey.text.toString().trim()
                if (Relay.isDefaultKey(key)) toast("AUTH_KEY خالی یا همان مقدار پیش‌فرض اسکریپت است؛ یک رمز قوی بگذار")
                val data = JSONObject().put("id", id).put("key", key)
                    .put("ip", fIp.text.toString().trim().ifEmpty { "216.239.38.120" })
                    .put("sni", fSni.text.toString().trim().ifEmpty { "www.google.com" })
                val name = fName.text.toString().ifBlank { "Google Apps Script" }
                if (existing == null) add(Profile(Profiles.newId(), "gas", name, data))
                else { val l = Profiles.load(prefs); l.find { it.id == existing.id }?.let { it.name = name; it.data = data }; Profiles.save(prefs, l) }
                render()
            }.show()
    }

    /** First start after the update: turn the old single relay / link settings into list entries. */
    private fun migrate() {
        if (Profiles.exists(prefs)) return
        val list = mutableListOf<Profile>()
        val id = prefs.getString("id", "").orEmpty()
        if (id.isNotEmpty()) list.add(Profile(Profiles.newId(), "gas", "Google Apps Script", JSONObject().put("id", id)
            .put("key", prefs.getString("key", "")).put("ip", prefs.getString("ip", "216.239.38.120")).put("sni", prefs.getString("sni", "www.google.com"))))
        Profiles.save(prefs, list)
        if (list.isNotEmpty()) prefs.edit().putString("selected", list[0].id).apply()
        val old = prefs.getString("profile_input", "").orEmpty()
        if (old.isNotBlank()) try { importText(old, quiet = true) } catch (_: Exception) {}
    }

    // ---------------------------------------------------------------- tests
    private fun cfgOf(p: Profile): Cfg {
        val d = p.data
        return Cfg(Relay.normalizeId(d.optString("id")), d.optString("key").trim(), d.optString("ip", "216.239.38.120"), d.optString("sni", "www.google.com"))
    }

    private fun measure(p: Profile): String {
        val startedAt = System.currentTimeMillis()
        return try {
            val tested = when (p.type) {
                "gas" -> {
                    Relay.test(cfgOf(p))
                    Relay.reset()
                    true
                }
                "proxy" -> {
                    val ob = p.data.getJSONObject("ob")
                    Socket().use { socket ->
                        socket.connect(
                            InetSocketAddress(ob.getString("server"), ob.getInt("server_port")),
                            5000
                        )
                    }
                    true
                }
                else -> false
            }

            if (tested) "${System.currentTimeMillis() - startedAt} ms" else "—"
        } catch (_: Exception) {
            "خطا"
        }
    }

    private fun testOne(p: Profile) {
        pings[p.id] = "…"; render()
        Thread { val r = measure(p); runOnUiThread { pings[p.id] = r; render() } }.start()
    }

    private fun testAll() {
        val l = Profiles.load(prefs)
        l.forEach { pings[it.id] = "…" }; render()
        Thread { l.forEach { p -> val r = measure(p); runOnUiThread { pings[p.id] = r; render() } } }.start()
    }

    // ---------------------------------------------------------------- connect
    private fun stopService(cls: Class<*>) { startService(Intent(this, cls).setAction("stop")) }
    private fun stopOthers(keep: Class<*>) =
        listOf(RelayVpnService::class.java, SingBoxVpnService::class.java, XrayVpnService::class.java).filter { it != keep }.forEach { stopService(it) }

    private fun toggle() {
        if (active().isNotEmpty()) {
            stopOthers(Void::class.java)
            VpnState.status(this, "قطع شد"); return
        }
        val p = Profiles.load(prefs).find { it.id == selectedId() } ?: run { toast("یک سرور انتخاب کن یا اضافه کن"); return }
        val start: () -> Unit = try { prepare(p) } catch (e: Exception) {
            VpnState.status(this, "خطا: ${e.message ?: e.javaClass.simpleName}"); return
        }
        pending = start
        val i = VpnService.prepare(this)
        if (i != null) startActivityForResult(i, 1) else { pending = null; start() }
    }

    private fun starter(cls: Class<*>): () -> Unit = {
        stopOthers(cls)
        startForegroundService(Intent(this, cls))
    }

    /** Writes the config for [p] and returns the action that starts the right VpnService. */
    private fun prepare(p: Profile): () -> Unit {
        val eng = engine()
        if (p.type == "gas") {
            val d = p.data
            require(d.optString("id").isNotEmpty()) { "Deployment ID خالی است" }
            prefs.edit().putString("id", Relay.normalizeId(d.optString("id"))).putString("key", d.optString("key").trim())
                .putString("ip", d.optString("ip", "216.239.38.120")).putString("sni", d.optString("sni", "www.google.com")).apply()
            return starter(RelayVpnService::class.java)
        }
        if (p.type == "sbjson") {
            require(eng == "singbox") { "پیکربندی کامل JSON فقط با موتور sing-box کار می‌کند" }
            File(filesDir, "sing-box-config.json").writeText(JSONObject(p.data.getString("cfg")).toString(2))
            return starter(SingBoxVpnService::class.java)
        }
        val ob = p.data.getJSONObject("ob")
        if (eng == "xray") {
            File(filesDir, "xray-config.json").writeText(XrayProfile.config(ob))
            return starter(XrayVpnService::class.java)
        }
        val parsed = SingBoxProfile.Parsed(p.name, JSONObject(ob.toString()))
        File(filesDir, "sing-box-config.json").writeText(SingBoxProfile.config(listOf(parsed)))
        return starter(SingBoxVpnService::class.java)
    }

    // ---------------------------------------------------------------- misc
    private val stateListener = SharedPreferences.OnSharedPreferenceChangeListener { _, k ->
        if (k == VpnState.ACTIVE || k == VpnState.STATUS) runOnUiThread { refreshState() }
    }
    override fun onResume() { super.onResume(); prefs.registerOnSharedPreferenceChangeListener(stateListener); refreshState() }
    override fun onPause() { prefs.unregisterOnSharedPreferenceChangeListener(stateListener); super.onPause() }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()

    private fun exportCa() {
        try {
            val der = CertManager(File(filesDir, "ca")).caDer
            val cv = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, "gasvpn-ca.crt")
                put(MediaStore.Downloads.MIME_TYPE, "application/x-x509-ca-cert")
                put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
            }
            val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv)!!
            contentResolver.openOutputStream(uri)!!.use { it.write(der) }
            toast("گواهی در Downloads ذخیره شد؛ آن را از تنظیمات ← امنیت نصب کن")
        } catch (e: Exception) { toast("خطا: ${e.message}") }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(r: Int, res: Int, d: Intent?) {
        super.onActivityResult(r, res, d)
        if (r == 1) { val p = pending; pending = null; if (res == RESULT_OK) p?.invoke() }
        if (r == 2 && res == RESULT_OK) {
            val uri = d?.data ?: return
            contentResolver.openInputStream(uri)?.bufferedReader()?.use { importText(it.readText()) }
        }
    }
}
