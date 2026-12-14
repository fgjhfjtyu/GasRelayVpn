package com.hosein.gasvpn

import com.google.zxing.common.HybridBinarizer
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.MultiFormatReader
import com.google.zxing.BinaryBitmap
import android.graphics.BitmapFactory
import java.util.Locale
import java.util.Date
import java.text.DateFormat
import java.net.URL
import java.net.HttpURLConnection
import android.util.Base64
import android.net.Uri
import android.app.Dialog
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
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.TimeUnit

/** GasRelay server list with an Xray-only engine and a branded navigation drawer. */
class MainActivity : Activity() {
    private data class DrawerEntry(val icon: String, val title: String, val description: String, val action: () -> Unit)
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
        runCatching { SubscriptionScheduler.refresh(this) }
        runCatching { ObservatoryScheduler.refresh(this) }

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
        bar.addView(iconButton("☰", 24f) { showV2rayMenu(it) })
        col.addView(bar)

        listBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(14), dp(2), dp(14), dp(120)) }
        col.addView(ScrollView(this).apply { addView(listBox) }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        root.addView(col, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        // bottom bar: status + engine chip + connect button
        status = label("قطع است", 14f, cText, true).apply { setSingleLine(false) }
        engineChip = label("", 12f, cTeal, true).apply {
            background = shape(Color.parseColor("#12203A"), 12, Color.parseColor("#1E5A5A"), 1)
            setPadding(dp(12), dp(6), dp(12), dp(6))
            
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
    private fun selectedId() = prefs.getString("selected", "").orEmpty()

    private fun groupOf(profile: Profile): String = profile.data.optString("group").ifBlank { "عمومی" }
    private fun savedGroups(): MutableSet<String> = prefs.getStringSet("xray_groups", emptySet())?.toMutableSet() ?: mutableSetOf()
    private fun saveGroups(groups: Set<String>) = prefs.edit().putStringSet("xray_groups", groups).apply()

    private fun render() {
        listBox.removeAllViews()
        val allProfiles = Profiles.load(prefs)
        val showGroups = prefs.getBoolean("ui_group_all_display", true)
        val groupNames = (listOf("همه") + (allProfiles.map { groupOf(it) } + savedGroups()).distinct().filter { it != "همه" }.sorted()).distinct()
        var selectedGroup = if (showGroups) prefs.getString("selected_group", "همه").orEmpty() else "همه"
        if (selectedGroup !in groupNames || !showGroups) {
            selectedGroup = "همه"
            prefs.edit().putString("selected_group", selectedGroup).apply()
        }
        if (allProfiles.isNotEmpty() && prefs.getBoolean("ui_group_all_display", true)) {
            val groupBar = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = shape(cCard, 14, cStroke, 1)
                setPadding(dp(12), dp(8), dp(8), dp(8))
            }
            groupBar.addView(label("گروه: $selectedGroup", 13f, cText, true),
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            val filter = TextView(this).apply {
                text = "فیلتر ▾"; textSize = 12f; setTextColor(cTeal); gravity = Gravity.CENTER
                background = ripple(shape(cSel, 10)); setPadding(dp(12), dp(8), dp(12), dp(8))
                setOnClickListener { showGroupPicker(groupNames) }
            }
            groupBar.addView(filter)
            val manage = TextView(this).apply {
                text = "گروه‌ها"; textSize = 12f; setTextColor(cMuted); gravity = Gravity.CENTER
                setPadding(dp(10), dp(8), dp(10), dp(8)); setOnClickListener { manageGroupsPage() }
            }
            groupBar.addView(manage)
            listBox.addView(groupBar, lp(bottom = 2))
        }
        val list = if (selectedGroup == "همه") allProfiles else allProfiles.filter { groupOf(it) == selectedGroup }
        if (allProfiles.isEmpty()) {
            val e = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; setPadding(dp(24), dp(60), dp(24), dp(24)) }
            e.addView(label("هنوز سروری اضافه نکرده‌ای", 16f, cText, true).apply { gravity = Gravity.CENTER })
            e.addView(label("با دکمه ＋ لینک سرور، فایل JSON یا QR تصویر را وارد کن.", 13f, cMuted).apply { gravity = Gravity.CENTER }, lp(top = 8))
            listBox.addView(e)
        } else if (list.isEmpty()) {
            listBox.addView(label("در این گروه هنوز سروری نیست.", 13f, cMuted).apply { gravity = Gravity.CENTER }, lp(top = 24))
        }
        val sel = selectedId()
        if (prefs.getBoolean("ui_double_column", false) && list.size > 1) {
            list.chunked(2).forEach { pair ->
                val line = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.TOP }
                pair.forEachIndexed { index, profile ->
                    line.addView(row(profile, profile.id == sel), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                        if (index == 0) marginEnd = dp(5) else marginStart = dp(5)
                    })
                }
                if (pair.size == 1) line.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
                listBox.addView(line, lp(top = 10))
            }
        } else {
            for (profile in list) listBox.addView(row(profile, profile.id == sel), lp(top = 10))
        }
        refreshState()
    }

    private fun showGroupPicker(groups: List<String>) {
        dialog().setTitle("فیلتر گروه سرورها").setItems(groups.toTypedArray()) { _, which ->
            prefs.edit().putString("selected_group", groups[which]).apply()
            render()
        }.setNegativeButton("بستن", null).show()
    }

    private fun manageGroupsPage() {
        val groups = (Profiles.load(prefs).map { groupOf(it) } + savedGroups()).distinct().sorted().toMutableList()
        val options = arrayOf("ساخت گروه جدید", "تغییر نام گروه", "ادغام/انتقال گروه به عمومی")
        dialog().setTitle("مدیریت گروه‌های سرور").setItems(options) { _, action ->
            when (action) {
                0 -> {
                    val name = field("نام گروه جدید", "", false)
                    dialog().setTitle("ساخت گروه").setView(LinearLayout(this).apply { setPadding(dp(20), dp(8), dp(20), 0); addView(name) })
                        .setNegativeButton("لغو", null).setPositiveButton("ساخت") { _, _ ->
                            val value = name.text.toString().trim()
                            if (value.isBlank() || value == "همه") toast("نام گروه معتبر نیست") else {
                                val groups = savedGroups().apply { add(value) }
                                saveGroups(groups)
                                prefs.edit().putString("selected_group", value).apply(); render()
                            }
                        }.show()
                }
                1 -> chooseGroupForEdit(groups, rename = true)
                2 -> chooseGroupForEdit(groups, rename = false)
            }
        }.setNegativeButton("بستن", null).show()
    }

    private fun chooseGroupForEdit(groups: List<String>, rename: Boolean) {
        if (groups.isEmpty()) return toast("گروهی برای مدیریت وجود ندارد")
        dialog().setTitle(if (rename) "انتخاب گروه برای تغییر نام" else "انتخاب گروه برای انتقال به عمومی")
            .setItems(groups.toTypedArray()) { _, which ->
                val old = groups[which]
                if (rename) {
                    val input = field("نام جدید گروه", old, false)
                    dialog().setTitle("تغییر نام گروه").setView(LinearLayout(this).apply { setPadding(dp(20), dp(8), dp(20), 0); addView(input) })
                        .setNegativeButton("لغو", null).setPositiveButton("ذخیره") { _, _ ->
                            val newName = input.text.toString().trim()
                            if (newName.isBlank() || newName == "همه") toast("نام گروه معتبر نیست") else {
                                val profiles = Profiles.load(prefs)
                                profiles.filter { groupOf(it) == old }.forEach { it.data.put("group", newName) }
                                val groupsSaved = savedGroups().apply { remove(old); add(newName) }
                                saveGroups(groupsSaved)
                                Profiles.save(prefs, profiles); prefs.edit().putString("selected_group", newName).apply(); render()
                            }
                        }.show()
                } else {
                    val profiles = Profiles.load(prefs)
                    profiles.filter { groupOf(it) == old }.forEach { it.data.put("group", "عمومی") }
                    val groupsSaved = savedGroups().apply { remove(old) }
                    saveGroups(groupsSaved)
                    Profiles.save(prefs, profiles); prefs.edit().putString("selected_group", "همه").apply(); render()
                    toast("سرورها به گروه عمومی منتقل شدند")
                }
            }.setNegativeButton("بستن", null).show()
    }

    private fun moveProfileToGroup(profile: Profile) {
        val groups = (listOf("عمومی") + Profiles.load(prefs).map { groupOf(it) } + savedGroups()).distinct().toMutableList()
        groups += "＋ ساخت گروه جدید"
        dialog().setTitle("انتقال ${profile.name} به گروه").setItems(groups.toTypedArray()) { _, which ->
            if (groups[which] == "＋ ساخت گروه جدید") {
                val input = field("نام گروه جدید", "", false)
                dialog().setTitle("ساخت گروه").setView(LinearLayout(this).apply { setPadding(dp(20), dp(8), dp(20), 0); addView(input) })
                    .setNegativeButton("لغو", null).setPositiveButton("ذخیره") { _, _ ->
                        val name = input.text.toString().trim()
                        if (name.isBlank() || name == "همه") toast("نام گروه معتبر نیست") else {
                            saveGroups(savedGroups().apply { add(name) })
                            Profiles.save(prefs, Profiles.load(prefs).onEach { if (it.id == profile.id) it.data.put("group", name) })
                            prefs.edit().putString("selected_group", name).apply()
                            render()
                        }
                    }.show()
            } else {
                val name = groups[which]
                saveGroups(savedGroups().apply { if (name != "عمومی") add(name) })
                Profiles.save(prefs, Profiles.load(prefs).onEach { if (it.id == profile.id) it.data.put("group", name) })
                prefs.edit().putString("selected_group", name).apply(); render()
            }
        }.setNegativeButton("لغو", null).show()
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
        if (prefs.getBoolean("ui_show_ping", true)) pings[p.id]?.let { t ->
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
        engineChip.text = "موتور: Xray-core"
        status.text = prefs.getString(VpnState.STATUS, "").orEmpty().ifEmpty { if (on) "متصل" else "قطع است" }
    }

    // ---------------------------------------------------------------- menus
    private fun showAddMenu(anchor: View) {
        val m = PopupMenu(this, anchor)
        m.menu.add(0, 1, 0, "وارد کردن از کلیپ‌بورد")
        m.menu.add(0, 2, 1, "افزودن دستی لینک یا JSON")
        m.menu.add(0, 3, 2, "وارد کردن از فایل کانفیگ")
        m.menu.add(0, 4, 3, "وارد کردن QR از تصویر")
        m.menu.add(0, 5, 4, "تست تأخیر همهٔ سرورها")
        m.setOnMenuItemClickListener {
            when (it.itemId) {
                1 -> {
                    val cm = getSystemService(ClipboardManager::class.java)
                    val t = cm.primaryClip?.takeIf { c -> c.itemCount > 0 }?.getItemAt(0)?.coerceToText(this)?.toString().orEmpty()
                    if (t.isBlank()) toast("کلیپ‌بورد خالی است") else importText(t)
                }
                2 -> addManual()
                3 -> startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply { addCategory(Intent.CATEGORY_OPENABLE); type = "*/*" }, 2)
                4 -> startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply { addCategory(Intent.CATEGORY_OPENABLE); type = "image/*" }, 4)
                5 -> testAll()
            }
            true
        }
        m.show()
    }

    private fun showV2rayMenu(anchor: View) {
        val drawer = Dialog(this, android.R.style.Theme_DeviceDefault_NoActionBar)
        val outer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(cBg)
            layoutDirection = View.LAYOUT_DIRECTION_RTL
        }
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            background = GradientDrawable(GradientDrawable.Orientation.RIGHT_LEFT, intArrayOf(cIndigo, cTeal)).apply {
                cornerRadii = floatArrayOf(dp(18).toFloat(), dp(18).toFloat(), dp(18).toFloat(), dp(18).toFloat(), 0f, 0f, 0f, 0f)
            }
            setPadding(dp(18), dp(26), dp(18), dp(22))
        }
        header.addView(label("GasRelay VPN", 21f, Color.WHITE, true))
        header.addView(label("Xray-core  •  امکانات و تنظیمات", 12f, Color.WHITE).apply { alpha = .88f }, lp(top = 5))
        outer.addView(header)
        val scroll = ScrollView(this)
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(12), dp(10), dp(12), dp(18)) }
        val entries = listOf(
            DrawerEntry("▣", "اشتراک‌ها", "افزودن، ویرایش و به‌روزرسانی اشتراک‌ها") { subscriptionsPage() },
            DrawerEntry("▤", "پروکسی برنامه‌ها", "انتخاب برنامه‌های عبوری از VPN") { appRoutingDialog() },
            DrawerEntry("⇄", "مسیریابی", "قوانین دامنه، IP، GeoIP و GeoSite") { routingPage() },
            DrawerEntry("▧", "فایل‌های Geo", "مدیریت geoip.dat و geosite.dat") { assetsPage() },
            DrawerEntry("⚙", "تنظیمات", "تنظیمات رابط، VPN، Xray، DNS و شبکه") { settingsPage() },
            DrawerEntry("◈", "معرفی و اشتراک‌گذاری", "اشتراک‌گذاری GasRelay") { promotionPage() },
            DrawerEntry("≡", "گزارش‌ها", "گزارش‌های ذخیره‌شدهٔ موتور Xray") { showLogs() },
            DrawerEntry("↻", "بررسی به‌روزرسانی", "بررسی Release در GitHub") { updatePage() },
            DrawerEntry("▣", "پشتیبان‌گیری و بازیابی", "ذخیره و بازیابی سرورها و تنظیمات") { backupPage() },
            DrawerEntry("ⓘ", "درباره GasRelay", "نسخه، موتور و مجوزها") { aboutPage() }
        )
        entries.forEachIndexed { index, entry ->
            if (index == 5) {
                list.addView(View(this).apply { setBackgroundColor(cStroke) },
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1)).apply { topMargin = dp(8); bottomMargin = dp(8) })
            }
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = ripple(shape(cCard, 14, cStroke, 1))
                setPadding(dp(12), dp(12), dp(12), dp(12))
                setOnClickListener { drawer.dismiss(); entry.action() }
            }
            row.addView(label(entry.icon, 21f, cTeal, true).apply { gravity = Gravity.CENTER },
                LinearLayout.LayoutParams(dp(42), dp(42)))
            val texts = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            texts.addView(label(entry.title, 14f, cText, true))
            texts.addView(label(entry.description, 11f, cMuted), lp(top = 3))
            row.addView(texts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            row.addView(label("‹", 20f, cMuted))
            list.addView(row, lp(top = 6))
        }
        scroll.addView(list)
        outer.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        drawer.setContentView(outer)
        drawer.window?.setBackgroundDrawableResource(android.R.color.transparent)
        drawer.window?.setWindowAnimations(R.style.GasRelayDrawerAnimation)
        drawer.show()
        drawer.window?.setLayout(dp(340), ViewGroup.LayoutParams.MATCH_PARENT)
        drawer.window?.setGravity(Gravity.START)
    }

    private fun showFeaturePage(title: String, build: (LinearLayout) -> Unit) {
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(10), dp(16), dp(16))
            setBackgroundColor(cBg)
            layoutDirection = View.LAYOUT_DIRECTION_RTL
        }
        build(body)
        val scroll = ScrollView(this).apply { addView(body) }
        val dlg = dialog().setTitle("GasRelay  /  $title").setView(scroll).setPositiveButton("بستن", null).create()
        dlg.show()
        dlg.window?.setLayout((resources.displayMetrics.widthPixels * .94f).toInt(), (resources.displayMetrics.heightPixels * .82f).toInt())
    }

    private fun pageSection(box: LinearLayout, title: String, note: String? = null) {
        box.addView(label(title, 14f, cTeal, true), lp(top = 14, bottom = 4))
        if (!note.isNullOrBlank()) box.addView(label(note, 11f, cMuted), lp(bottom = 6))
    }

    private fun pageAction(box: LinearLayout, title: String, detail: String = "", action: () -> Unit) {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = ripple(shape(cCard, 13, cStroke, 1))
            setPadding(dp(13), dp(12), dp(13), dp(12))
            setOnClickListener { action() }
        }
        row.addView(label(title, 14f, cText, true))
        if (detail.isNotBlank()) row.addView(label(detail, 11f, cMuted), lp(top = 3))
        box.addView(row, lp(top = 7))
    }

    private fun pageSwitch(box: LinearLayout, title: String, key: String, default: Boolean, summary: String = "", enabled: Boolean = true) {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            background = shape(cCard, 12, cStroke, 1); setPadding(dp(12), dp(8), dp(12), dp(8))
        }
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(label(title, 13f, cText, true))
        if (summary.isNotBlank()) col.addView(label(summary, 10f, cMuted), lp(top = 2))
        row.addView(col, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val sw = Switch(this).apply {
            isChecked = prefs.getBoolean(key, default)
            isEnabled = enabled
            setOnCheckedChangeListener { _, checked ->
                prefs.edit().putBoolean(key, checked).apply()
                if (key == "xray_observatory_enabled") runCatching { ObservatoryScheduler.refresh(this@MainActivity) }
            }
        }
        row.addView(sw)
        box.addView(row, lp(top = 6))
    }

    private fun pageChoice(box: LinearLayout, title: String, key: String, default: String, choices: List<Pair<String, String>>, summary: String = "", enabled: Boolean = true) {
        val current = prefs.getString(key, default).orEmpty().ifBlank { default }
        pageAction(box, title, (choices.firstOrNull { it.first == current }?.second ?: current) + if (summary.isBlank()) "" else "\n$summary") {
            if (!enabled) return@pageAction
            val labels = choices.map { it.second }.toTypedArray()
            val selected = choices.indexOfFirst { it.first == current }.coerceAtLeast(0)
            dialog().setTitle(title).setSingleChoiceItems(labels, selected) { dlg, which ->
                prefs.edit().putString(key, choices[which].first).apply()
                dlg.dismiss()
                toast("ذخیره شد؛ در صورت نیاز اتصال را دوباره برقرار کن")
            }.setNegativeButton("بستن", null).show()
        }
    }

    private fun pageInfo(box: LinearLayout, title: String, detail: String) {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = shape(cInput, 12, cStroke, 1)
            setPadding(dp(12), dp(10), dp(12), dp(10))
        }
        card.addView(label(title, 12f, cMuted, true))
        card.addView(label(detail, 11f, cMuted), lp(top = 3))
        box.addView(card, lp(top = 6))
    }

    private fun pageEdit(box: LinearLayout, title: String, key: String, default: String, keyboardNumber: Boolean = false, multiline: Boolean = false) {
        pageAction(box, title, prefs.getString(key, default).orEmpty().ifBlank { "تنظیم نشده" }) {
            val input = field(title, prefs.getString(key, default).orEmpty())
            if (multiline) { input.setSingleLine(false); input.minLines = 3; input.gravity = Gravity.TOP or Gravity.START }
            if (keyboardNumber) input.inputType = android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_FLAG_SIGNED
            dialog().setTitle(title).setView(LinearLayout(this).apply { setPadding(dp(20), dp(8), dp(20), 0); addView(input) })
                .setNegativeButton("لغو", null).setPositiveButton("ذخیره") { _, _ ->
                    prefs.edit().putString(key, input.text.toString().trim()).apply()
                    if (key == "xray_observatory_interval") runCatching { ObservatoryScheduler.refresh(this@MainActivity) }
                    toast("ذخیره شد؛ در اتصال بعدی اعمال می‌شود")
                }.show()
        }
    }

    private fun subscriptionsArray(): JSONArray = try { JSONArray(prefs.getString("xray_subscriptions", "[]")) } catch (_: Exception) { JSONArray() }

    private fun subscriptionsPage() {
        showFeaturePage("اشتراک‌ها") { box ->
            pageSection(box, "مدیریت اشتراک", "آدرس اشتراک را وارد کن؛ سرورها بعد از دریافت، به فهرست GasRelay اضافه می‌شوند.")
            pageAction(box, "＋ افزودن اشتراک", "نام و URL اشتراک") { promptSubscription() }
            pageEdit(box, "User-Agent درخواست اشتراک", "xray_subscription_user_agent", "GasRelayVPN/1.3")
            val arr = subscriptionsArray()
            if (arr.length() == 0) pageAction(box, "اشتراکی ثبت نشده", "برای شروع، افزودن اشتراک را انتخاب کن.") {}
            for (i in 0 until arr.length()) {
                val sub = arr.optJSONObject(i) ?: continue
                val id = sub.optString("id")
                val name = sub.optString("name", "Subscription")
                val url = sub.optString("url")
                val updated = sub.optString("updated", "به‌روزرسانی نشده")
                val autoLabel = if (sub.optBoolean("auto_update", false)) "خودکار هر ${sub.optInt("interval_minutes", 60)} دقیقه" else "به‌روزرسانی دستی"
                pageAction(box, name, "$updated · $autoLabel\n$url") {
                    dialog().setTitle(name).setItems(arrayOf("به‌روزرسانی", "ویرایش اشتراک", "حذف اشتراک")) { _, which ->
                        when (which) {
                            0 -> updateSubscription(id)
                            1 -> editSubscription(id)
                            2 -> removeSubscription(id)
                        }
                    }.setNegativeButton("بستن", null).show()
                }
            }
            pageAction(box, "به‌روزرسانی همه", "همهٔ اشتراک‌های ذخیره‌شده را دریافت می‌کند.") { updateAllSubscriptions() }
        }
    }

    private fun promptSubscription() {
        val name = field("نام اشتراک", "اشتراک جدید", false)
        val url = field("https://example.com/subscription", "")
        val content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(8), dp(20), 0); addView(name, lp(bottom = 8)); addView(url) }
        dialog().setTitle("افزودن اشتراک").setView(content).setNegativeButton("لغو", null).setPositiveButton("ذخیره و دریافت") { _, _ ->
            val u = url.text.toString().trim()
            if (!u.startsWith("https://") && !u.startsWith("http://")) toast("آدرس اشتراک معتبر نیست")
            else {
                val id = Profiles.newId()
                val arr = subscriptionsArray().put(JSONObject().put("id", id)
                    .put("name", name.text.toString().ifBlank { "اشتراک" })
                    .put("url", u).put("auto_update", false).put("interval_minutes", 60))
                prefs.edit().putString("xray_subscriptions", arr.toString()).apply()
                SubscriptionScheduler.refresh(this)
                updateSubscription(id)
            }
        }.show()
    }

    private fun fetchSubscription(id: String): String = SubscriptionManager.update(this, prefs, id)

    private fun updateSubscription(id: String) {
        toast("در حال دریافت اشتراک…")
        Thread {
            val message = try { fetchSubscription(id) } catch (e: Exception) { "دریافت اشتراک ناموفق بود: ${e.message}" }
            runOnUiThread { toast(message); render() }
        }.start()
    }

    private fun updateAllSubscriptions() {
        val arr = subscriptionsArray()
        val ids = (0 until arr.length()).mapNotNull { arr.optJSONObject(it)?.optString("id")?.takeIf { id -> id.isNotBlank() } }
        if (ids.isEmpty()) { toast("اشتراکی برای به‌روزرسانی وجود ندارد"); return }
        toast("به‌روزرسانی اشتراک‌ها آغاز شد…")
        Thread {
            val results = ids.map { id ->
                try { "✓ ${fetchSubscription(id)}" }
                catch (e: Exception) { "✕ اشتراک $id: ${e.message ?: "خطا"}" }
            }
            val success = results.count { it.startsWith("✓") }
            val summary = "$success از ${ids.size} اشتراک با موفقیت به‌روزرسانی شد\n\n" + results.joinToString("\n")
            runOnUiThread { dialog().setTitle("نتیجهٔ به‌روزرسانی").setMessage(summary).setPositiveButton("باشه", null).show(); render() }
        }.start()
    }

    private fun editSubscription(id: String) {
        val arr = subscriptionsArray()
        val sub = (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }.firstOrNull { it.optString("id") == id }
            ?: return toast("اشتراک پیدا نشد")
        val name = field("نام اشتراک", sub.optString("name"), false)
        val url = field("URL اشتراک", sub.optString("url"))
        val auto = Switch(this).apply {
            text = "به‌روزرسانی خودکار"
            setTextColor(cText)
            isChecked = sub.optBoolean("auto_update", false)
        }
        val interval = field("فاصله به‌روزرسانی (دقیقه؛ حداقل ۱۵)", sub.optInt("interval_minutes", 60).toString())
        interval.inputType = android.text.InputType.TYPE_CLASS_NUMBER
        val form = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), 0)
            addView(name, lp(bottom = 8)); addView(url, lp(bottom = 8))
            addView(auto, lp(bottom = 8)); addView(interval)
        }
        dialog().setTitle("ویرایش اشتراک").setView(form).setNegativeButton("لغو", null)
            .setPositiveButton("ذخیره") { _, _ ->
                val nextUrl = url.text.toString().trim()
                val minutes = interval.text.toString().toIntOrNull()
                if (!nextUrl.startsWith("https://") && !nextUrl.startsWith("http://")) toast("URL معتبر نیست")
                else if (minutes == null || minutes !in 15..43200) toast("فاصله باید بین ۱۵ تا ۴۳۲۰۰ دقیقه باشد")
                else {
                    sub.put("name", name.text.toString().ifBlank { "اشتراک" })
                        .put("url", nextUrl).put("auto_update", auto.isChecked)
                        .put("interval_minutes", minutes)
                    val next = JSONArray()
                    for (i in 0 until arr.length()) next.put(if (arr.optJSONObject(i)?.optString("id") == id) sub else arr.get(i))
                    prefs.edit().putString("xray_subscriptions", next.toString()).apply()
                    SubscriptionScheduler.refresh(this)
                    subscriptionsPage()
                }
            }.show()
    }

    private fun removeSubscription(id: String) {
        val old = subscriptionsArray(); val next = JSONArray()
        for (i in 0 until old.length()) old.optJSONObject(i)?.let { if (it.optString("id") != id) next.put(it) }
        prefs.edit().putString("xray_subscriptions", next.toString()).apply()
        SubscriptionScheduler.refresh(this)
        val keep = Profiles.load(prefs).filter { it.data.optString("subscription_id") != id }
        Profiles.save(prefs, keep); render(); toast("اشتراک حذف شد")
    }

    private fun assetsPage() {
        showFeaturePage("فایل‌های Geo") { box ->
            val dir = File(filesDir, "xray-assets").apply { mkdirs() }
            pageSection(box, "دارایی‌های موتور", "فایل‌های Geo در حافظهٔ خصوصی برنامه ذخیره می‌شوند و Xray از همین مسیر می‌خواند.")
            listOf("geoip.dat", "geosite.dat").forEach { name ->
                val f = File(dir, name)
                val info = if (f.exists()) "آماده · ${f.length() / 1024} KB · ${DateFormat.getDateTimeInstance().format(Date(f.lastModified()))}" else "هنوز دریافت نشده"
                pageAction(box, name, info) {
                    val urlKey = if (name == "geoip.dat") "xray_geoip_url" else "xray_geosite_url"
                    val current = prefs.getString(urlKey, "").orEmpty()
                    val input = field("URL مستقیم فایل $name", current)
                    dialog().setTitle("دریافت $name").setView(LinearLayout(this).apply { setPadding(dp(20), dp(8), dp(20), 0); addView(input) })
                        .setNegativeButton("لغو", null).setPositiveButton("دریافت") { _, _ ->
                            val url = input.text.toString().trim()
                            if (!url.startsWith("https://") && !url.startsWith("http://")) toast("URL معتبر نیست")
                            else downloadAsset(name, url, urlKey)
                        }.show()
                }
                pageAction(box, "وارد کردن $name از دستگاه", "انتخاب فایل موجود در حافظهٔ گوشی") {
                    val request = if (name == "geoip.dat") 5 else 6
                    startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                        addCategory(Intent.CATEGORY_OPENABLE); type = "*/*"
                    }, request)
                }
                if (f.exists()) pageAction(box, "حذف $name", "فایل از حافظهٔ برنامه پاک می‌شود.") { f.delete(); assetsPage() }
            }
            pageAction(box, "باز کردن پوشهٔ دارایی‌ها", dir.absolutePath) { toast("مسیر داخلی برنامه: ${dir.absolutePath}") }
        }
    }

    private fun downloadAsset(name: String, url: String, prefKey: String) {
        toast("در حال دریافت $name…")
        Thread {
            var result = ""
            try {
                val conn = URL(url).openConnection() as HttpURLConnection
                conn.connectTimeout = 15000; conn.readTimeout = 30000; conn.instanceFollowRedirects = true
                val target = File(File(filesDir, "xray-assets").apply { mkdirs() }, "$name.part")
                conn.inputStream.use { input -> target.outputStream().use { output -> input.copyTo(output) } }
                conn.disconnect()
                require(target.length() > 1024) { "فایل دریافت‌شده معتبر یا کامل نیست" }
                val final = File(target.parentFile, name)
                if (final.exists()) final.delete()
                check(target.renameTo(final)) { "ذخیره فایل ناموفق بود" }
                prefs.edit().putString(prefKey, url).apply()
                result = "$name با موفقیت دریافت شد"
            } catch (e: Exception) { result = "خطا در دریافت $name: ${e.message}" }
            runOnUiThread { toast(result) }
        }.start()
    }

    private fun routingPage() {
        showFeaturePage("مسیریابی") { box ->
            pageSection(box, "حالت پیش‌فرض", "قانون‌ها روی اتصال بعدی Xray اعمال می‌شوند.")
            pageAction(box, "همهٔ ترافیک از پروکسی", "مناسب حالت عبور کامل") { prefs.edit().putBoolean("xray_private_direct", false).apply(); toast("انتخاب شد؛ اتصال بعدی اعمال می‌شود") }
            pageAction(box, "شبکه‌های خصوصی مستقیم", "IPهای خصوصی و LAN مستقیم می‌شوند.") { prefs.edit().putBoolean("xray_private_direct", true).apply(); toast("انتخاب شد؛ اتصال بعدی اعمال می‌شود") }
            pageSection(box, "قوانین سفارشی")
            pageEdit(box, "دامنه‌های مستقیم (هر خط یک دامنه یا geosite:code)", "xray_direct_domains", "", multiline = true)
            pageEdit(box, "IPهای مستقیم (هر خط یک IP، CIDR یا geoip:code)", "xray_direct_ips", "", multiline = true)
            pageEdit(box, "دامنه‌های مسدود (هر خط یک دامنه یا geosite:code)", "xray_block_domains", "", multiline = true)
            pageEdit(box, "IPهای مسدود (هر خط یک IP، CIDR یا geoip:code)", "xray_block_ips", "", multiline = true)
            pageAction(box, "ذخیره و اعمال در اتصال بعدی", "پیکربندی Xray هنگام اتصال بازسازی می‌شود.") { toast("قوانین ذخیره‌شده‌اند؛ اتصال را دوباره برقرار کن") }
        }
    }

    private fun settingsPage() {
        showFeaturePage("تنظیمات") { box ->
            pageSection(box, "رابط کاربری", "تنظیمات ظاهری با رنگ‌ها و کارت‌های GasRelay هماهنگ شده‌اند.")
            pageSwitch(box, "نمایش تأخیر سرورها", "ui_show_ping", true, "نمایش یا مخفی‌کردن زمان تست روی کارت سرور")
            pageSwitch(box, "تأیید پیش از حذف سرور", "ui_confirm_delete", true)
            pageSwitch(box, "چیدمان دو ستونه", "ui_double_column", false, "چیدمان کارت‌های سرور")
            pageSwitch(box, "نمایش گروه همه سرورها", "ui_group_all_display", true, "نمایش فیلتر گروه سرورها در صفحه اصلی")
            pageSwitch(box, "رنگ پویا", "ui_dynamic_color", false, "پوسته فعلی GasRelay ثابت و اختصاصی است", false)
            pageChoice(box, "زبان برنامه", "ui_language", "fa", listOf("fa" to "فارسی"), "ترجمه فعلی رابط فقط فارسی است.", false)
            pageChoice(box, "حالت نمایش", "ui_theme_mode", "dark", listOf("dark" to "تیره"), "رنگ‌بندی اصلی GasRelay در این نسخه تیره است.", false)
            pageSection(box, "اعلان‌ها")
            pageSwitch(box, "اعلان نتیجهٔ به‌روزرسانی خودکار اشتراک‌ها", "xray_notify_sub_updates", true,
                "پس از دریافت اشتراک در پس‌زمینه، نتیجه در اعلان نمایش داده می‌شود")

            pageSection(box, "تنظیمات VPN")
            pageSwitch(box, "فعال‌سازی IPv6", "xray_ipv6", false, "افزودن مسیر IPv6 به رابط VPN")
            pageSwitch(box, "اولویت IPv6", "xray_prefer_ipv6", false, "در تنظیمات DNS و انتخاب IP موتور Xray")
            pageSwitch(box, "DNS محلی", "xray_local_dns", false, "در این ساختار DNS مستقیماً توسط Xray پاسخ داده می‌شود", false)
            pageSwitch(box, "FakeDNS", "xray_fake_dns", false, "مبدل TUN فعلی FakeDNS را پیاده‌سازی نکرده است", false)
            pageSwitch(box, "افزودن HTTP Proxy به VPN", "xray_append_http_proxy", false, "در معماری فعلی یک SOCKS inbound داخلی به‌کار می‌رود", false)
            pageSwitch(box, "عبور مستقیم شبکه‌های خصوصی / LAN", "xray_private_direct", true, "معادل گزینه Bypass LAN")
            pageEdit(box, "آدرس IPv4 رابط VPN", "xray_tun_address", "198.18.0.1")
            pageEdit(box, "MTU رابط VPN", "xray_mtu_text", "1500", true)
            pageInfo(box, "HEV TUN", "این تونل برای اتصال رابط Android VPN به SOCKS داخلی Xray لازم است و در این نسخه قابل خاموش‌کردن نیست.")
            pageChoice(box, "سطح گزارش HEV", "hev_log_level", "warn", listOf("debug" to "Debug", "info" to "Info", "warn" to "Warning", "error" to "Error"))
            pageEdit(box, "مهلت خواندن/نوشتن HEV (ثانیه)", "hev_rw_timeout", "")

            pageSection(box, "تنظیمات هسته Xray")
            pageSwitch(box, "فعال‌سازی Sniffing", "xray_sniffing", true, "تشخیص HTTP/TLS برای مسیریابی")
            pageSwitch(box, "Route Only در Sniffing", "xray_route_only", false, "استفاده از مقصد تشخیص‌داده‌شده فقط برای انتخاب مسیر")
            pageInfo(box, "Local Proxy", "ورودی SOCKS داخلی برای عملکرد VPN ضروری است و همیشه فعال می‌ماند.")
            pageSwitch(box, "اشتراک‌گذاری پروکسی در شبکه محلی", "xray_proxy_sharing", false, "برای امنیت، فعال‌سازی آن نیازمند نام کاربری و رمز عبور است.")
            pageSwitch(box, "پورت پویای SOCKS", "xray_dynamic_socks_port", false, "در هر اتصال یک پورت آزاد انتخاب می‌شود")
            pageEdit(box, "پورت محلی SOCKS", "xray_socks_port", "10808", true)
            pageEdit(box, "نام کاربری SOCKS (اختیاری)", "xray_socks_username", "")
            pageEdit(box, "رمز عبور SOCKS (اختیاری)", "xray_socks_password", "")
            pageSwitch(box, "فعال‌سازی UDP در SOCKS5", "xray_socks_udp", true)
            pageEdit(box, "DNS سرور موتور Xray (پشتیبانی از IP و DoH)", "xray_remote_dns", "1.1.1.1")
            pageEdit(box, "DNS مستقیم / داخلی", "xray_domestic_dns", "")
            pageEdit(box, "نگاشت میزبان‌های DNS (هر خط domain:IP)", "xray_dns_hosts", "", multiline = true)
            pageSwitch(box, "پرس‌وجوی موازی DNS", "xray_dns_parallel", false, "این گزینه در تنظیمات این نسخه از Xray معادل مستقیم ندارد", false)
            pageSwitch(box, "نگهداری پاسخ منقضی DNS", "xray_dns_serve_stale", false, "در این نسخه از Xray پیاده‌سازی نشده است", false)
            pageSwitch(box, "اعتبارسنجی منطقه DNS", "xray_dns_validate_region", true, "در این نسخه از Xray پیاده‌سازی نشده است", false)
            pageChoice(box, "سطح گزارش Xray", "xray_loglevel", "warning", listOf("none" to "None", "error" to "Error", "warning" to "Warning", "info" to "Info", "debug" to "Debug"))
            pageChoice(box, "روش resolve دامنه خروجی", "xray_domain_strategy", "AsIs", listOf("AsIs" to "AsIs", "IPIfNonMatch" to "IP If Non-Match", "IPOnDemand" to "IP On-Demand"))
            pageInfo(box, "Hysteria Port Hopping", "این گزینه در موتور Xray این نسخه معادل ندارد؛ در منو غیرفعال باقی می‌ماند.")

            pageSection(box, "تنظیمات Mux")
            pageSwitch(box, "فعال‌سازی Mux", "xray_mux", false, "Mux روی outbound انتخاب‌شده اعمال می‌شود")
            pageEdit(box, "تعداد TCP Connection (Mux concurrency)", "xray_mux_concurrency", "8", true)
            pageEdit(box, "تعداد XUDP Connection", "xray_mux_xudp_concurrency", "-1", true)
            pageChoice(box, "نحوه مدیریت QUIC در Mux", "xray_mux_xudp_quic", "reject", listOf("reject" to "Reject", "allow" to "Allow", "skip" to "Skip"))

            pageSection(box, "تنظیمات Fragment")
            pageInfo(box, "Fragment", "تنظیمات Fragment در رابط اصلی v2rayNG وجود دارد؛ اما پیاده‌سازی فعلی Xray Relay این گزینه‌ها را به پیکربندی هسته متصل نکرده است.")
            pageSwitch(box, "فعال‌سازی Fragment", "xray_fragment_enabled", false, "غیرفعال: پشتیبانی اجرایی در این نسخه موجود نیست", false)
            pageChoice(box, "Fragment Packets", "xray_fragment_packets", "tlshello", listOf("tlshello" to "TLS Hello", "1-1" to "1-1"), enabled = false)
            pageInfo(box, "Fragment Length", "50-100 · غیرفعال در موتور فعلی")
            pageInfo(box, "Fragment Interval", "10-20 · غیرفعال در موتور فعلی")
            pageInfo(box, "Fragment Max Split", "10 · غیرفعال در موتور فعلی")

            pageSection(box, "تنظیمات Observatory")
            pageSwitch(box, "انتخاب خودکار سرور کم‌تأخیر", "xray_observatory_enabled", false,
                "هنگام اتصال، از میان سرورهای گروه انتخاب‌شده کمترین زمان TCP ثبت‌شده انتخاب می‌شود")
            pageEdit(box, "فاصله پیشنهادی بررسی تأخیر (دقیقه)", "xray_observatory_interval", "15", true)
            pageInfo(box, "روش اندازه‌گیری", "GasRelay زمان برقراری اتصال TCP به endpoint را می‌سنجد؛ این سنجه، سرعت دانلود یا کیفیت تونل سرتاسری نیست.")
            pageInfo(box, "Least Load / HTTP Probe", "انتخاب بر پایهٔ HTTP health probe و الگوریتم least-load مستقل در این نسخه پیاده‌سازی نشده است.")

            pageSection(box, "تنظیمات پیشرفته")
            pageSwitch(box, "اتصال خودکار پس از روشن‌شدن دستگاه", "xray_connect_on_boot", false, "در صورت ذخیره بودن پیکربندی و مجوز VPN، Xray پس از بوت اجرا می‌شود.")
            pageAction(box, "تنظیمات VPN اندروید", "بازکردن صفحه تنظیمات VPN سیستم") {
                try { startActivity(Intent(Settings.ACTION_VPN_SETTINGS)) } catch (_: Exception) { toast("صفحه تنظیمات VPN در این دستگاه در دسترس نیست") }
            }
            pageInfo(box, "URL تست تأخیر", "تست فعلی اتصال TCP به سرور را اندازه می‌گیرد؛ تنظیم URL اختصاصی هنوز در آن استفاده نمی‌شود.")
            pageInfo(box, "همزمانی تست تأخیر", "در تست فعلی، بررسی سرورها به‌ترتیب انجام می‌شود.")
            pageInfo(box, "URL بررسی IP", "نمایش IP خروجی هنوز به این صفحه متصل نشده است.")
            pageSwitch(box, "حذف خودکار سرورهای ناموفق پس از تست همه", "xray_auto_remove_invalid", false)
            pageSwitch(box, "مرتب‌سازی خودکار بر اساس تأخیر", "xray_auto_sort_after_test", false)

            pageSection(box, "حالت اجرا")
            pageInfo(box, "VPN Mode", "GasRelay در این نسخه فقط از Android VpnService استفاده می‌کند.")
            pageInfo(box, "Root Mode / LAN Root Sharing", "این موارد در ساختار فعلی برنامه پیاده‌سازی نشده‌اند و به‌صورت گزینه‌های فعال نمایش داده نمی‌شوند.")

            pageSection(box, "مدیریت تنظیمات")
            pageAction(box, "بازنشانی تنظیمات شبکه", "فقط تنظیمات اتصال و هسته به مقدار پیش‌فرض برمی‌گردد.") {
                dialog().setTitle("بازنشانی تنظیمات؟").setMessage("تنظیمات Xray، DNS، VPN، Mux و تونل بازنشانی می‌شوند.")
                    .setNegativeButton("لغو", null).setPositiveButton("بازنشانی") { _, _ ->
                        val keys = listOf("xray_dns", "xray_remote_dns", "xray_domestic_dns", "xray_dns_hosts", "xray_mtu_text", "xray_ipv6", "xray_prefer_ipv6", "xray_private_direct", "xray_tun_address", "xray_sniffing", "xray_route_only", "xray_mux", "xray_mux_concurrency", "xray_mux_xudp_concurrency", "xray_mux_xudp_quic", "xray_loglevel", "xray_domain_strategy", "xray_socks_port", "xray_socks_username", "xray_socks_password", "xray_socks_udp", "xray_proxy_sharing", "xray_app_mode", "xray_bypass_apps", "xray_direct_domains", "xray_direct_ips", "xray_block_domains", "xray_block_ips", "xray_dynamic_socks_port", "xray_observatory_enabled", "xray_observatory_interval", "xray_connect_on_boot", "hev_log_level", "hev_rw_timeout")
                        val edit = prefs.edit(); keys.forEach { edit.remove(it) }; edit.apply()
                        runCatching { ObservatoryScheduler.refresh(this@MainActivity) }
                        toast("تنظیمات بازنشانی شد")
                    }.show()
            }
        }
    }

    private fun promotionPage() {
        showFeaturePage("معرفی GasRelay") { box ->
            pageSection(box, "GasRelay VPN", "رابط اختصاصی GasRelay با موتور Xray-core")
            pageAction(box, "اشتراک‌گذاری برنامه", "معرفی برنامه را با برنامه‌های نصب‌شده به اشتراک بگذار.") {
                val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, "GasRelay VPN — کلاینت VPN با موتور Xray-core")
                startActivity(Intent.createChooser(send, "اشتراک‌گذاری GasRelay"))
            }
        }
    }

    private fun updatePage() {
        showFeaturePage("بررسی به‌روزرسانی") { box ->
            pageSection(box, "مخزن GitHub", "نام مخزن را به شکل owner/repository وارد کن تا آخرین Release بررسی شود.")
            pageEdit(box, "owner/repository", "github_update_repo", "")
            pageAction(box, "بررسی آخرین نسخه", "از GitHub Releases استفاده می‌کند.") {
                val repo = prefs.getString("github_update_repo", "").orEmpty().trim()
                if (!repo.matches(Regex("[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+"))) { toast("ابتدا مخزن owner/repository را ذخیره کن"); return@pageAction }
                toast("در حال بررسی GitHub…")
                Thread {
                    var msg = ""
                    try {
                        val c = URL("https://api.github.com/repos/$repo/releases/latest").openConnection() as HttpURLConnection
                        c.connectTimeout = 12000; c.readTimeout = 12000; c.setRequestProperty("Accept", "application/vnd.github+json")
                        val j = JSONObject(c.inputStream.bufferedReader().use { it.readText() }); c.disconnect()
                        val tag = j.optString("tag_name", "نامشخص"); val url = j.optString("html_url")
                        msg = "آخرین نسخه: $tag\n$url"
                    } catch (e: Exception) { msg = "بررسی ناموفق بود: ${e.message}" }
                    runOnUiThread { dialog().setTitle("نتیجهٔ بررسی").setMessage(msg).setPositiveButton("باشه", null).show() }
                }.start()
            }
        }
    }

    private fun backupPage() {
        showFeaturePage("پشتیبان‌گیری و بازیابی") { box ->
            pageSection(box, "نسخهٔ پشتیبان GasRelay", "پروفایل‌ها، اشتراک‌ها و تنظیمات در یک فایل JSON ذخیره می‌شوند.")
            pageAction(box, "ذخیرهٔ پشتیبان در Downloads", "فایل gasrelay-backup.json") { exportProfiles() }
            pageAction(box, "بازیابی از فایل پشتیبان", "فایل JSON ذخیره‌شده را انتخاب کن.") {
                startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply { addCategory(Intent.CATEGORY_OPENABLE); type = "application/json" }, 3)
            }
        }
    }

    private fun restoreBackup(raw: String) {
        try {
            val root = JSONObject(raw)
            require(root.optString("format") == "gasrelay-backup") { "این فایل پشتیبان GasRelay نیست" }
            val profiles = root.getJSONArray("profiles")
            val restored = mutableListOf<Profile>()
            for (i in 0 until profiles.length()) {
                val profile = Profile.fromJson(profiles.getJSONObject(i))
                val outboundType = profile.data.optJSONObject("ob")?.optString("type").orEmpty()
                if (profile.type == "proxy" && XrayProfile.supports(outboundType)) restored.add(profile)
            }
            require(profiles.length() == 0 || restored.isNotEmpty()) { "هیچ پروفایل سازگار با Xray در پشتیبان وجود ندارد" }
            Profiles.save(prefs, restored)
            root.optJSONArray("groups")?.let { groupsJson ->
                saveGroups((0 until groupsJson.length()).mapNotNull { groupsJson.optString(it).takeIf { value -> value.isNotBlank() } }.toSet())
            }
            root.optJSONArray("subscriptions")?.let { prefs.edit().putString("xray_subscriptions", it.toString()).apply() }
            root.optJSONObject("settings")?.let { j ->
                val edit = prefs.edit()
                j.keys().forEach { k -> when (val v = j.get(k)) {
                    is Boolean -> edit.putBoolean(k, v)
                    is Int -> edit.putInt(k, v)
                    is Long -> edit.putLong(k, v)
                    is Float -> edit.putFloat(k, v)
                    is String -> edit.putString(k, v)
                    is JSONArray -> edit.putStringSet(k, (0 until v.length()).mapNotNull { v.optString(it).takeIf { value -> value.isNotBlank() } }.toSet())
                    else -> Unit
                } }
                edit.apply()
            }
            val selected = prefs.getString("selected", "").orEmpty()
            if (selected.isBlank() || restored.none { it.id == selected }) {
                prefs.edit().putString("selected", restored.firstOrNull()?.id ?: "").apply()
            }
            SubscriptionScheduler.refresh(this)
            ObservatoryScheduler.refresh(this)
            render(); toast("پشتیبان بازیابی شد: ${restored.size} پروفایل")
        } catch (e: Exception) { toast("فایل پشتیبان نامعتبر است: ${e.message}") }
    }

    private fun aboutPage() {
        showFeaturePage("درباره GasRelay") { box ->
            pageSection(box, "GasRelay VPN", "نسخهٔ 1.3 · موتور شبکه: Xray-core")
            pageAction(box, "موتور اصلی", "هستهٔ فعال برنامه Xray-core است.") {}
            pageAction(box, "زیرسامانهٔ TUN", "HEV SOCKS5 Tunnel برای اتصال رابط VPN به SOCKS محلی.") {}
            pageAction(box, "مجوزها", "Xray-core تحت مجوز upstream خود و HEV تحت مجوز upstream خود توزیع می‌شوند. هر کد منبعی که از v2rayNG منتقل شود باید اعلان GPL-3.0 و متن مجوز آن را نگه دارد.") {}
        }
    }

    private fun appRoutingDialog() {
        val apps = packageManager.getInstalledApplications(0).filter { it.packageName != packageName }
            .sortedBy { packageManager.getApplicationLabel(it).toString().lowercase(Locale.getDefault()) }
        val names = apps.map { packageManager.getApplicationLabel(it).toString() + "  ·  " + it.packageName }.toTypedArray()
        val selected = prefs.getStringSet("xray_bypass_apps", emptySet())?.toMutableSet() ?: mutableSetOf()
        val checked = BooleanArray(apps.size) { selected.contains(apps[it].packageName) }
        val modes = arrayOf("عبور همه به‌جز برنامه‌های انتخابی", "عبور فقط برنامه‌های انتخابی")
        val current = if (prefs.getString("xray_app_mode", "bypass") == "only") 1 else 0
        dialog().setTitle("حالت پروکسی برنامه‌ها").setSingleChoiceItems(modes, current) { _, which ->
            prefs.edit().putString("xray_app_mode", if (which == 1) "only" else "bypass").apply()
        }.setPositiveButton("انتخاب برنامه‌ها") { _, _ ->
            dialog().setTitle("انتخاب برنامه‌ها").setMultiChoiceItems(names, checked) { _, which, isChecked ->
                if (isChecked) selected.add(apps[which].packageName) else selected.remove(apps[which].packageName)
            }.setNegativeButton("لغو", null).setPositiveButton("ذخیره") { _, _ ->
                prefs.edit().putStringSet("xray_bypass_apps", selected).apply()
                toast("تنظیم برنامه‌ها ذخیره شد؛ اتصال بعدی اعمال می‌شود")
            }.show()
        }.setNegativeButton("بستن", null).show()
    }

    private fun routingDialog() = routingPage()

    private fun showLogs() {
        showFeaturePage("گزارش‌های Xray") { box ->
            val content = label(XrayLogStore.read(this, 500).ifBlank { "هنوز گزارشی ثبت نشده است." }, 10f, cMuted).apply {
                typeface = Typeface.MONOSPACE; textDirection = View.TEXT_DIRECTION_LTR; setTextIsSelectable(true)
                background = shape(cInput, 12, cStroke, 1); setPadding(dp(12), dp(12), dp(12), dp(12))
            }
            pageAction(box, "به‌روزرسانی گزارش", "نمایش آخرین خطوط ثبت‌شده") {
                content.text = XrayLogStore.read(this, 500).ifBlank { "هنوز گزارشی ثبت نشده است." }
            }
            pageAction(box, "پاک‌کردن گزارش‌ها", "گزارش‌های ذخیره‌شده پاک می‌شوند.") {
                XrayLogStore.clear(this); content.text = "گزارشی باقی نمانده است."; toast("گزارش‌ها پاک شدند")
            }
            box.addView(content, lp(top = 10))
        }
    }

    private fun exportProfiles() {
        try {
            val root = JSONObject().put("format", "gasrelay-backup").put("version", 1)
            val arr = JSONArray(); Profiles.load(prefs).forEach { arr.put(it.toJson()) }
            root.put("profiles", arr).put("subscriptions", subscriptionsArray())
                .put("groups", JSONArray().apply { savedGroups().sorted().forEach { put(it) } })
            val settings = JSONObject()
            val allPrefs = prefs.all
            allPrefs.forEach { (k, v) -> if (k.startsWith("xray_") || k.startsWith("ui_") || k.startsWith("hev_") || k == "github_update_repo" || k == "selected" || k == "selected_group") {
                when (v) {
                    is Boolean, is Int, is Long, is Float, is String -> settings.put(k, v)
                    is Set<*> -> settings.put(k, JSONArray().apply { v.filterIsInstance<String>().forEach { put(it) } })
                    else -> Unit
                }
            } }
            root.put("settings", settings)
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, "gasrelay-backup.json")
                put(MediaStore.Downloads.MIME_TYPE, "application/json")
                put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
            }
            val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)!!
            contentResolver.openOutputStream(uri)!!.use { it.write(root.toString(2).toByteArray()) }
            toast("پشتیبان در پوشه Downloads ذخیره شد")
        } catch (e: Exception) { toast("خطا در پشتیبان‌گیری: ${e.message}") }
    }

    private fun showRowMenu(anchor: View, p: Profile) {
        val m = PopupMenu(this, anchor)
        m.menu.add(0, 1, 0, "تست تأخیر")
        m.menu.add(0, 2, 1, "تغییر نام")
        m.menu.add(0, 6, 2, "ویرایش پیکربندی Xray")
        if (p.data.has("uri")) m.menu.add(0, 3, 3, "کپی لینک اصلی")
        m.menu.add(0, 4, 4, "انتقال به گروه")
        m.menu.add(0, 5, 5, "حذف")
        m.setOnMenuItemClickListener {
            when (it.itemId) {
                1 -> testOne(p)
                2 -> rename(p)
                3 -> { getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("link", p.data.optString("uri"))); toast("لینک اصلی کپی شد") }
                4 -> moveProfileToGroup(p)
                6 -> editProfileConfig(p)
                5 -> {
                    val remove = {
                        val l = Profiles.load(prefs).filter { x -> x.id != p.id }
                        Profiles.save(prefs, l)
                        if (selectedId() == p.id) prefs.edit().putString("selected", l.firstOrNull()?.id ?: "").apply()
                        render()
                    }
                    if (prefs.getBoolean("ui_confirm_delete", true)) {
                        dialog().setTitle("حذف سرور").setMessage("سرور ${p.name} حذف شود؟")
                            .setNegativeButton("انصراف", null).setPositiveButton("حذف") { _, _ -> remove() }.show()
                    } else remove()
                }
            }
            true
        }
        m.show()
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
            if (t.startsWith("{") || t.startsWith("[")) {
                val parsed = XrayLinkParser.parse(t)
                parsed.forEach { pr ->
                    if (XrayProfile.supports(pr.outbound.optString("type"))) {
                        add(Profile(Profiles.newId(), "proxy", pr.name, JSONObject().put("ob", pr.outbound)))
                        ok++
                    } else bad++
                }
            } else {
                t.lineSequence().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }.forEach { line ->
                    try {
                        val pr = XrayLinkParser.parse(line).first()
                        require(XrayProfile.supports(pr.outbound.optString("type")))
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
            hint = "vless://… vmess://… trojan://… ss://…"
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

    /** Edit this one profile as a native Xray outbound/config, then normalize it back into GasRelay storage. */
    private fun editProfileConfig(profile: Profile) {
        try {
            val currentOutbound = profile.data.getJSONObject("ob")
            val initial = if (currentOutbound.optBoolean("xray_raw")) {
                currentOutbound.getJSONObject("raw").toString(2)
            } else {
                // Expose the converted Xray config, not GasRelay's intermediate link model.
                XrayProfile.config(currentOutbound)
            }
            val name = field("نام سرور", profile.name, false)
            val editor = EditText(this).apply {
                setText(initial)
                textSize = 11f
                setTextColor(cText)
                setHintTextColor(cMuted)
                typeface = Typeface.MONOSPACE
                gravity = Gravity.TOP or Gravity.START
                textDirection = View.TEXT_DIRECTION_LTR
                setSingleLine(false)
                minLines = 12
                maxLines = 24
                background = shape(cInput, 12, cStroke, 1)
                setPadding(dp(12), dp(10), dp(12), dp(10))
            }
            val body = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(16), dp(8), dp(16), 0)
                addView(name, lp(bottom = 8))
                addView(editor, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(360)))
            }
            dialog().setTitle("ویرایش پیکربندی Xray").setView(body)
                .setNegativeButton("لغو", null)
                .setPositiveButton("اعتبارسنجی و ذخیره") { _, _ ->
                    try {
                        val parsed = XrayLinkParser.parse(editor.text.toString())
                        require(parsed.size == 1) { "برای هر کارت فقط یک outbound قابل ذخیره است؛ یک پروفایل را نگه دار" }
                        val outbound = parsed.single().outbound
                        require(XrayProfile.supports(outbound.optString("type"))) { "این پروتکل در نسخه Xray برنامه پشتیبانی نشده است" }
                        val profiles = Profiles.load(prefs)
                        val target = profiles.firstOrNull { it.id == profile.id } ?: error("پروفایل پیدا نشد")
                        target.name = name.text.toString().trim().ifBlank { profile.name }
                        target.data.put("ob", outbound).remove("uri")
                        Profiles.save(prefs, profiles)
                        toast("پیکربندی Xray ذخیره شد؛ برای اعمال، اتصال را دوباره برقرار کن")
                        render()
                    } catch (e: Exception) {
                        dialog().setTitle("پیکربندی نامعتبر").setMessage(e.message ?: "JSON یا outbound قابل‌خواندن نیست")
                            .setPositiveButton("باشه", null).show()
                    }
                }.show()
        } catch (e: Exception) {
            toast("بازکردن ویرایشگر ناموفق بود: ${e.message}")
        }
    }

    /** Migration: keep only standard proxy profiles; legacy relay entries are discarded. */
    private fun migrate() {
        val list = Profiles.load(prefs).filter { it.type == "proxy" }.toMutableList()
        if (!Profiles.exists(prefs)) {
            val old = prefs.getString("profile_input", "").orEmpty()
            if (old.isNotBlank()) runCatching { importText(old, quiet = true) }
        } else if (list.size != Profiles.load(prefs).size) {
            Profiles.save(prefs, list)
        }
        // Remove the old engine selector entirely; Xray is the only supported engine.
        prefs.edit().remove("engine").apply()
        if (selectedId().isEmpty() && list.isNotEmpty()) prefs.edit().putString("selected", list.first().id).apply()
    }

    // ---------------------------------------------------------------- tests
    private fun measure(p: Profile): String {
        val startedAt = System.currentTimeMillis()
        return try {
            val tested = when (p.type) {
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
        Thread {
            val result = measure(p)
            val updated = Profiles.load(prefs)
            updated.find { it.id == p.id }?.data?.put("last_ping_ms", result.removeSuffix(" ms").toLongOrNull() ?: -1L)
                ?.put("last_ping_at", System.currentTimeMillis())
            Profiles.save(prefs, updated)
            runOnUiThread { pings[p.id] = result; render() }
        }.start()
    }

    private fun testAll() {
        val l = Profiles.load(prefs)
        l.forEach { pings[it.id] = "…" }; render()
        Thread {
            l.forEach { p -> val r = measure(p); synchronized(pings) { pings[p.id] = r }; runOnUiThread { render() } }
            runOnUiThread {
                var updated = Profiles.load(prefs)
                updated.forEach { profile ->
                    val measured = pings[profile.id]?.removeSuffix(" ms")?.toLongOrNull()
                    profile.data.put("last_ping_ms", measured ?: -1L).put("last_ping_at", System.currentTimeMillis())
                }
                if (prefs.getBoolean("xray_auto_remove_invalid", false)) {
                    updated = updated.filterNot { pings[it.id] == "خطا" }.toMutableList()
                }
                if (prefs.getBoolean("xray_auto_sort_after_test", false)) {
                    updated.sortBy { pings[it.id]?.removeSuffix(" ms")?.toLongOrNull() ?: Long.MAX_VALUE }
                }
                Profiles.save(prefs, updated)
                render()
            }
        }.start()
    }

    // ---------------------------------------------------------------- connect
    private fun stopService(cls: Class<*>) { startService(Intent(this, cls).setAction("stop")) }
    private fun stopOthers(keep: Class<*>) =
        listOf(XrayVpnService::class.java).filter { it != keep }.forEach { stopService(it) }

    private fun toggle() {
        if (active().isNotEmpty()) {
            stopOthers(Void::class.java)
            VpnState.status(this, "قطع شد"); return
        }
        val profiles = Profiles.load(prefs)
        var p = profiles.find { it.id == selectedId() } ?: run { toast("یک سرور انتخاب کن یا اضافه کن"); return }
        if (prefs.getBoolean("xray_observatory_enabled", false)) {
            val group = prefs.getString("selected_group", "همه").orEmpty()
            val candidates = profiles.filter { group == "همه" || groupOf(it) == group }
            val intervalMinutes = prefs.getString("xray_observatory_interval", "15")?.toLongOrNull()?.coerceIn(15L, 1440L) ?: 15L
            val now = System.currentTimeMillis()
            val fastest = candidates.filter {
                it.data.optLong("last_ping_ms", -1L) >= 0L &&
                    now - it.data.optLong("last_ping_at", 0L) <= TimeUnit.MINUTES.toMillis(intervalMinutes * 2)
            }.minByOrNull { it.data.optLong("last_ping_ms", Long.MAX_VALUE) }
            if (fastest != null) {
                p = fastest
                prefs.edit().putString("selected", fastest.id).apply()
            }
        }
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
        require(p.type == "proxy") { "این نوع پروفایل پشتیبانی نمی‌شود" }
        val ob = p.data.getJSONObject("ob")
        val mtu = prefs.getString("xray_mtu_text", "1500")?.toIntOrNull()?.coerceIn(576, 9000) ?: 1500
        val lines: (String) -> List<String> = { key -> prefs.getString(key, "").orEmpty().lines().map { it.trim() }.filter { it.isNotEmpty() } }
        val muxConcurrency = prefs.getString("xray_mux_concurrency", "8")?.toIntOrNull()?.coerceIn(-1, 1024) ?: 8
        val xudpConcurrency = prefs.getString("xray_mux_xudp_concurrency", "-1")?.toIntOrNull()?.coerceIn(-1, 1024) ?: -1
        val savedPort = prefs.getString("xray_socks_port", "10808")?.toIntOrNull()?.takeIf { it in 1024..65535 } ?: 10808
        val socksPort = if (prefs.getBoolean("xray_dynamic_socks_port", false)) (20000..60000).random() else savedPort
        val socksUser = prefs.getString("xray_socks_username", "").orEmpty()
        val socksPass = prefs.getString("xray_socks_password", "").orEmpty()
        val proxySharing = prefs.getBoolean("xray_proxy_sharing", false)
        require(!proxySharing || (socksUser.isNotBlank() && socksPass.isNotBlank())) {
            "برای اشتراک‌گذاری پروکسی در شبکه محلی، نام کاربری و رمز عبور تنظیم کن"
        }
        val hosts = JSONObject()
        lines("xray_dns_hosts").forEach { line ->
            val key = line.substringBefore(':').trim()
            val value = line.substringAfter(':', "").trim()
            if (key.isNotBlank() && value.isNotBlank()) hosts.put(key, value)
        }
        val remoteDns = prefs.getString("xray_remote_dns", "1.1.1.1").orEmpty().ifBlank { "1.1.1.1" }
        val config = XrayProfile.config(
            ob = ob,
            dnsServer = remoteDns,
            privateDirect = prefs.getBoolean("xray_private_direct", true),
            directDomains = lines("xray_direct_domains"), directIps = lines("xray_direct_ips"),
            blockedDomains = lines("xray_block_domains"), blockedIps = lines("xray_block_ips"),
            sniffing = prefs.getBoolean("xray_sniffing", true),
            logLevel = prefs.getString("xray_loglevel", "warning") ?: "warning",
            muxEnabled = prefs.getBoolean("xray_mux", false), muxConcurrency = muxConcurrency,
            ipv6Enabled = prefs.getBoolean("xray_ipv6", false),
            preferIpv6 = prefs.getBoolean("xray_ipv6", false) && prefs.getBoolean("xray_prefer_ipv6", false),
            routeOnly = prefs.getBoolean("xray_route_only", false),
            socksPort = socksPort,
            socksUdp = prefs.getBoolean("xray_socks_udp", true),
            socksUsername = socksUser, socksPassword = socksPass,
            socksListen = if (proxySharing) "0.0.0.0" else "127.0.0.1",
            domesticDns = prefs.getString("xray_domestic_dns", "").orEmpty(),
            dnsHosts = hosts,
            domainStrategy = prefs.getString("xray_domain_strategy", "AsIs") ?: "AsIs",
            muxXudpConcurrency = xudpConcurrency,
            muxXudpQuic = prefs.getString("xray_mux_xudp_quic", "reject") ?: "reject"
        )
        File(filesDir, "xray-config.json").writeText(config)
        prefs.edit().putInt("xray_mtu", mtu).putInt("xray_active_socks_port", socksPort).apply()
        return starter(XrayVpnService::class.java)
    }

    // ---------------------------------------------------------------- misc
    private val stateListener = SharedPreferences.OnSharedPreferenceChangeListener { _, k ->
        if (k == VpnState.ACTIVE || k == VpnState.STATUS) runOnUiThread { refreshState() }
    }
    override fun onResume() { super.onResume(); prefs.registerOnSharedPreferenceChangeListener(stateListener); refreshState() }
    override fun onPause() { prefs.unregisterOnSharedPreferenceChangeListener(stateListener); super.onPause() }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()

    private fun importQrImage(uri: Uri) {
        try {
            val bitmap = contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it) }
                ?: error("تصویر قابل خواندن نیست")
            require(bitmap.width * bitmap.height <= 30_000_000) { "اندازه تصویر بیش از حد بزرگ است" }
            val pixels = IntArray(bitmap.width * bitmap.height)
            bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
            val source = RGBLuminanceSource(bitmap.width, bitmap.height, pixels)
            val result = MultiFormatReader().decode(BinaryBitmap(HybridBinarizer(source)))
            importText(result.text)
        } catch (e: Exception) {
            toast("خواندن QR ناموفق بود: ${e.message ?: "کد QR پیدا نشد"}")
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(r: Int, res: Int, d: Intent?) {
        super.onActivityResult(r, res, d)
        if (r == 1) { val p = pending; pending = null; if (res == RESULT_OK) p?.invoke() }
        if ((r == 2 || r == 3) && res == RESULT_OK) {
            val uri = d?.data ?: return
            contentResolver.openInputStream(uri)?.bufferedReader()?.use {
                val content = it.readText()
                if (r == 3) restoreBackup(content) else importText(content)
            }
        }
        if (r == 4 && res == RESULT_OK) d?.data?.let { importQrImage(it) }
        if ((r == 5 || r == 6) && res == RESULT_OK) {
            val uri = d?.data ?: return
            val name = if (r == 5) "geoip.dat" else "geosite.dat"
            Thread {
                val result = try {
                    val dir = File(filesDir, "xray-assets").apply { mkdirs() }
                    val tmp = File(dir, "$name.part")
                    contentResolver.openInputStream(uri)?.use { input -> tmp.outputStream().use { output ->
                        val buffer = ByteArray(16 * 1024); var total = 0L
                        while (true) {
                            val n = input.read(buffer); if (n < 0) break
                            total += n; require(total <= 100L * 1024 * 1024) { "فایل Geo بیش از ۱۰۰ مگابایت است" }
                            output.write(buffer, 0, n)
                        }
                    } } ?: error("فایل قابل خواندن نیست")
                    require(tmp.length() > 1024) { "فایل انتخاب‌شده معتبر نیست" }
                    val dest = File(dir, name); if (dest.exists()) dest.delete()
                    check(tmp.renameTo(dest)) { "ذخیره فایل ناموفق بود" }
                    "$name وارد شد"
                } catch (e: Exception) { "ورود $name ناموفق بود: ${e.message}" }
                runOnUiThread { toast(result) }
            }.start()
        }
    }
}
