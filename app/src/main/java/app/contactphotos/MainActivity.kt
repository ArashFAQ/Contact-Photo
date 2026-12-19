package app.contactphotos

import android.Manifest
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import android.graphics.Typeface
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.*
import kotlinx.coroutines.*
import org.drinkless.tdlib.TdApi
import java.io.File
import java.security.MessageDigest

class Conflict(
    val contact: PhoneContact, val photo: TgPhoto, val hash: String,
    val photoConflict: Boolean, val cardConflict: Boolean
)
class SyncResult(
    val total: Int, val matched: Int, val added: Int, val failed: Int,
    val conflicts: List<Conflict>, val note: String? = null,
    val cardsAdded: Int = 0, val cardsFailed: Int = 0
)

class MainActivity : Activity() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var tg: TelegramClient
    private lateinit var wa: WaClient
    private lateinit var holder: LinearLayout
    private val prefs by lazy { getSharedPreferences("p", MODE_PRIVATE) }
    private var status: TextView? = null
    private var inTg = false
    private var tgStarted = false
    private var source = "tg"

    private val perms = arrayOf(Manifest.permission.READ_CONTACTS, Manifest.permission.WRITE_CONTACTS)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        galleryName = savedInstanceState?.getString("galleryName").orEmpty()
        window.decorView.layoutDirection = View.LAYOUT_DIRECTION_RTL
        holder = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(48), dp(16), dp(24))
        }
        setContentView(ScrollView(this).apply { setBackgroundColor(0xFFF4F7F9.toInt()); addView(holder) })
        tg = TelegramClient(applicationContext)
        wa = WaClient(applicationContext)
        if (!hasPerms()) requestPermissions(perms, 1)
        showMenu()
    }

    override fun onDestroy() { scope.cancel(); super.onDestroy() }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun hasPerms() = perms.all { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }
    private fun toast(t: String?) = Toast.makeText(this, t ?: "خطا", Toast.LENGTH_LONG).show()

    // ---------- UI helpers ----------
    private fun clear() { holder.removeAllViews(); status = null }

    private fun title(t: String) = TextView(this).apply {
        text = t; textSize = 22f; typeface = Typeface.DEFAULT_BOLD; setPadding(0, dp(4), 0, dp(12))
    }.also { holder.addView(it) }

    private fun label(t: String) = TextView(this).apply {
        text = t; textSize = 15f; setPadding(0, dp(4), 0, dp(4))
    }.also { holder.addView(it) }

    private fun headerIcon(res: Int, sizeDp: Int = 72) {
        holder.addView(ImageView(this).apply {
            setImageResource(res)
            layoutParams = LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp)).apply {
                gravity = Gravity.CENTER_HORIZONTAL; bottomMargin = dp(8)
            }
        })
    }

    private fun menuCard(icon: Int, titleText: String, sub: String, onClick: () -> Unit) {
        val iv = ImageView(this).apply {
            setImageResource(icon)
            layoutParams = LinearLayout.LayoutParams(dp(56), dp(56))
        }
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), 0, dp(14), 0)
            addView(TextView(this@MainActivity).apply { text = titleText; textSize = 18f; typeface = Typeface.DEFAULT_BOLD })
            addView(TextView(this@MainActivity).apply { text = sub; textSize = 13f; setTextColor(0xFF607D8B.toInt()) })
        }
        holder.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(14))
            background = GradientDrawable().apply {
                setColor(Color.WHITE); cornerRadius = dp(18).toFloat(); setStroke(dp(1), 0xFFDDE3E8.toInt())
            }
            addView(iv); addView(col)
            setOnClickListener {
                prefs.edit().putString("last_step", titleText).apply()
                onClick()
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { setMargins(0, dp(6), 0, dp(6)) }
        })
    }

    private fun edit(h: String, type: Int, value: String = "") = EditText(this).apply {
        hint = h; inputType = type; setText(value); setSingleLine()
    }.also { holder.addView(it) }

    private fun btn(t: String, onClick: () -> Unit) = Button(this).apply {
        text = t
        setAllCaps(false)
        textSize = 16f
        val neutral = t.startsWith("بازگشت") || t.startsWith("پاک")
        setTextColor(if (neutral) 0xFF37474F.toInt() else Color.WHITE)
        background = GradientDrawable().apply {
            setColor(if (neutral) 0xFFE3E8EC.toInt() else 0xFF0E7C86.toInt())
            cornerRadius = dp(14).toFloat()
        }
        minHeight = dp(52)
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { setMargins(0, dp(6), 0, dp(6)) }
        setOnClickListener {
            prefs.edit().putString("last_step", t).apply()
            onClick()
        }
    }.also { holder.addView(it) }

    private fun showMsg(t: String) { clear(); label(t) }

    // ---------- main menu ----------
    private fun showMenu() {
        clear(); inTg = false
        headerIcon(R.drawable.ic_logo, 96)
        title("عکس مخاطب‌ها")
        val crashFile = File(filesDir, "last_crash.txt")
        if (crashFile.exists()) {
            val txt = crashFile.readText()
            label("اپ دفعه قبل به‌خاطر یک خطا بسته شد. متن خطا:")
            holder.addView(TextView(this).apply {
                text = txt.take(3500); textSize = 10f; typeface = Typeface.MONOSPACE
                setTextIsSelectable(true); layoutDirection = View.LAYOUT_DIRECTION_LTR
            })
            btn("کپی متن خطا") {
                (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
                    .setPrimaryClip(ClipData.newPlainText("crash", txt))
                toast("کپی شد")
            }
            btn("پاک کردن این پیام") { crashFile.delete(); showMenu() }
        }
        label("عکس پروفایل مخاطبین را از کدام برنامه بگیرم؟")
        holder.addView(CheckBox(this).apply {
            text = "کارت تمام‌صفحه هم ساخته شود (فقط گوشی سامسونگ)"
            isChecked = prefs.getBoolean("make_card", true)
            setOnCheckedChangeListener { _, v -> prefs.edit().putBoolean("make_card", v).apply() }
        })
        holder.addView(CheckBox(this).apply {
            text = "Ultra HD • کارت سامسونگ ۱۰۸۰ × ۲۳۴۰"
            isChecked = ultra
            setOnCheckedChangeListener { _, v -> prefs.edit().putBoolean("ultra", v).apply() }
        })
        label("برای بازسازی، ساخت کارت و Ultra HD را روشن کن و همگام‌سازی کن. کارت‌های قبلی را در صفحه مقایسه انتخاب کن.")
        menuCard(R.drawable.ic_telegram, "تلگرام", "گرفتن عکس مخاطبین از تلگرام") { openTelegram() }
        menuCard(R.drawable.ic_whatsapp, "واتساپ", "گرفتن عکس مخاطبین از واتساپ") { openWhatsApp() }
        menuCard(R.drawable.ic_update, "آپدیت برنامه", "نسخه فعلی: ${Updater.currentCode(this)}") { showUpdate() }
        menuCard(R.drawable.ic_tool, "بررسی فنی", "عیب‌یابی یک مخاطب و کارت تمام‌صفحه") { showDiag() }
    }

    // ---------- in-app update ----------
    private fun showUpdate() {
        clear(); inTg = false
        title("آپدیت برنامه")
        label("نسخه فعلی: ${Updater.currentCode(this)}")
        val st = label("در حال بررسی...")
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        holder.addView(box)
        btn("بازگشت به منو") { showMenu() }
        scope.launch {
            try {
                val info = Updater.latest()
                val cur = Updater.currentCode(this@MainActivity)
                if (info == null) {
                    st.text = "نسخه‌ای پیدا نشد."
                } else if (info.code <= cur) {
                    st.text = "برنامه به‌روز است."
                } else {
                    st.text = "نسخه جدید: ${info.code}\nحجم: حدود ${info.size / 1_048_576} مگابایت"
                    box.addView(Button(this@MainActivity).apply {
                        text = "دانلود و نصب"
                        setOnClickListener {
                            if (Build.VERSION.SDK_INT >= 26 && !packageManager.canRequestPackageInstalls()) {
                                toast("اجازه نصب برنامه را به همین اپ بده و دوباره دکمه را بزن")
                                startActivity(
                                    Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName"))
                                )
                                return@setOnClickListener
                            }
                            isEnabled = false
                            scope.launch {
                                try {
                                    val f = Updater.download(this@MainActivity, info) { p -> runOnUiThread { st.text = "در حال دانلود: $p%" } }
                                    st.text = "دانلود تمام شد. صفحه نصب را تأیید کن."
                                    Updater.install(this@MainActivity, f)
                                } catch (e: Exception) {
                                    st.text = "خطا: ${e.message}"
                                    isEnabled = true
                                }
                            }
                        }
                    })
                }
            } catch (e: Exception) {
                st.text = "خطا: ${e.message}"
            }
        }
    }

    // ---------- diagnostics ----------
    private var galleryName = ""

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString("galleryName", galleryName)
        super.onSaveInstanceState(outState)
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != 704 || resultCode != RESULT_OK) return
        val uri = data?.data
        if (uri?.scheme != "content") {
            toast("عکس قابل خواندن نیست")
            return
        }
        showDiag(uri)
    }

    private fun showDiag(gallery: Uri? = null) {
        clear(); inTg = false
        title("بررسی فنی مخاطب")
        label("بخشی از اسم مخاطبی را بنویس که Calling Card دارد. برای آزمایش، مخاطبی با نام دقیق test یا تست و یک عکس بساز. ساخت آزمایشی کارت قبلی او را جایگزین می‌کند.")
        val nameE = edit("اسم مخاطب", InputType.TYPE_CLASS_TEXT)
        val out = TextView(this).apply {
            textSize = 11f; typeface = Typeface.MONOSPACE; setTextIsSelectable(true)
            layoutDirection = View.LAYOUT_DIRECTION_LTR
        }
        var last = ""
        btn("نمایش") {
            val q = nameE.text.toString().trim()
            if (q.isEmpty()) return@btn
            if (!hasPerms()) { toast("اول دسترسی مخاطبین را بده"); requestPermissions(perms, 1); return@btn }
            scope.launch {
                try {
                    last = withContext(Dispatchers.IO) { ContactsHelper.dump(contentResolver, q) }
                    out.text = last
                } catch (e: Throwable) {
                    last = "خطا: ${e.message}"
                    out.text = last
                }
            }
        }
        val img = ImageView(this).apply {
            adjustViewBounds = true
            layoutParams = LinearLayout.LayoutParams(dp(220), LinearLayout.LayoutParams.WRAP_CONTENT)
        }
        btn("گزارش کارت پروفایل (کامل)") {
            val q = nameE.text.toString().trim()
            if (q.isEmpty()) return@btn
            if (!hasPerms()) { toast("اول دسترسی مخاطبین را بده"); requestPermissions(perms, 1); return@btn }
            scope.launch {
                try {
                    val r = withContext(Dispatchers.IO) { ContactsHelper.profileCardReport(contentResolver, q) }
                    last = r.text
                    out.text = r.text
                    img.setImageBitmap(r.bitmap)
                } catch (e: Throwable) {
                    last = "خطا: ${e.message}"
                    out.text = last
                }
            }
        }
        fun go(requireName: Boolean = true, block: (String) -> String) {
            val q = nameE.text.toString().trim()
            if (requireName && q.isEmpty()) return
            if (!hasPerms()) { toast("اول دسترسی مخاطبین را بده"); requestPermissions(perms, 1); return }
            scope.launch {
                try {
                    last = withContext(Dispatchers.IO) { block(q) }
                    out.text = last
                    img.setImageDrawable(null)
                } catch (e: Throwable) {
                    last = "خطا: ${e.message}"
                    out.text = last
                }
            }
        }
        btn("بررسی فایل‌های عکس کارت") { go { ContactsHelper.cardFilesReport(contentResolver, it) } }
        btn("ساخت کارت آزمایشی (فقط مخاطب test)") { go { ContactsHelper.createTestCard(contentResolver, it, ultra) } }
        btn("انتخاب عکس اصلی از گالری") {
            galleryName = nameE.text.toString().trim()
            val picker = if (Build.VERSION.SDK_INT >= 33)
                Intent(android.provider.MediaStore.ACTION_PICK_IMAGES)
            else Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
            try {
                startActivityForResult(picker.setType("image/*"), 704)
            } catch (_: android.content.ActivityNotFoundException) {
                toast("انتخاب‌گر عکس در دسترس نیست")
            }
        }
        if (gallery != null) {
            nameE.setText(galleryName)
            label("مقایسه با عکس انتخابی روی مخاطب‌های موقت انجام می‌شود. کارت‌های فعلی تغییر نمی‌کنند.")
            btn("آزمایش مستقیم سامسونگ • مخاطب موقت") {
                out.text = "در حال آزمایش مسیر کارت سامسونگ…"
                go(false) { ContactsHelper.probeSamsungCard(contentResolver, gallery) }
            }
            label("گزینه بعدی عکس را به برنامه مخاطبین سامسونگ می‌فرستد. انتخاب مخاطب و ذخیره در آن برنامه انجام می‌شود.")
            btn("باز کردن عکس در ویرایشگر کارت سامسونگ") {
                try {
                    val editor = Intent("com.samsung.contacts.action.SET_AS_PROFILE_CARD").apply {
                        setClassName("com.samsung.android.app.contacts",
                            "com.samsung.android.contacts.editor.SetProfilePhotoActivity")
                        setDataAndType(gallery, contentResolver.getType(gallery) ?: "image/*")
                        putExtra(Intent.EXTRA_STREAM, gallery)
                        clipData = ClipData.newRawUri("photo", gallery)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    startActivity(editor)
                } catch (_: android.content.ActivityNotFoundException) {
                    toast("ویرایشگر سامسونگ پیدا نشد")
                } catch (_: SecurityException) {
                    toast("سامسونگ اجازه باز کردن ویرایشگر یا عکس را نداد")
                }
            }
            btn("مقایسه روش‌های ذخیره (بدون تغییر کارت)") {
                out.text = "در حال آزمایش…"
                go(false) { ContactsHelper.compareStorage(contentResolver, gallery) }
            }
            label("عکس انتخاب شد. برای جایگزینی کارت، نام دقیق تست یا test را وارد کن. عکس عادی مخاطب تغییر نمی‌کند.")
            btn("ساخت کارت از گالری • " + if (ultra) "Ultra HD" else "معمولی") {
                if (nameE.text.isNullOrBlank()) {
                    toast("نام مخاطب آزمایشی را وارد کن")
                    return@btn
                }
                out.text = "در حال پردازش عکس…"
                go { ContactsHelper.createTestCard(contentResolver, it, ultra, gallery) }
            }
        }
        btn("حذف کارت آزمایشی") { go { ContactsHelper.removeTestCard(contentResolver, it) } }
        btn("آزمایش: ساخت علامت کارت گوگل (فقط test)") { go { ContactsHelper.createGoogleCardMarker(contentResolver, it) } }
        btn("حذف علامت کارت گوگل (فقط test)") { go { ContactsHelper.removeGoogleCardMarker(contentResolver, it) } }
        btn("کپی نتیجه") {
            if (last.isNotEmpty()) {
                (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
                    .setPrimaryClip(ClipData.newPlainText("dump", last))
                toast("کپی شد")
            }
        }
        holder.addView(out)
        holder.addView(img)
        btn("بازگشت به منو") { showMenu() }
    }

    // ---------- Telegram: setup & login ----------
    private fun showApiForm() {
        clear()
        headerIcon(R.drawable.ic_telegram)
        title("اتصال به تلگرام")
        label("از آدرس زیر api_id و api_hash بگیر (با شماره خودت وارد شو و یک اپ بساز):")
        label("my.telegram.org")
        val idE = edit("api_id", InputType.TYPE_CLASS_NUMBER)
        val hashE = edit("api_hash", InputType.TYPE_CLASS_TEXT)
        btn("ذخیره و ادامه") {
            val id = idE.text.toString().trim().toIntOrNull()
            val h = hashE.text.toString().trim()
            if (id == null || h.isEmpty()) { toast("هر دو مقدار را وارد کن"); return@btn }
            prefs.edit().putInt("api_id", id).putString("api_hash", h).apply()
            openTelegram()
        }
        btn("بازگشت به منو") { showMenu() }
    }

    private fun openTelegram() {
        inTg = true
        val id = prefs.getInt("api_id", 0)
        val hash = prefs.getString("api_hash", "") ?: ""
        if (id == 0 || hash.isEmpty()) { showApiForm(); return }
        if (!tgStarted) {
            tgStarted = true
            showMsg("در حال اتصال...")
            tg.start(id, hash)
            scope.launch { tg.state.collect { if (inTg) render(it) } }
        } else render(tg.state.value)
    }

    private fun fire(req: Any) {
        scope.launch { try { tg.call(req) } catch (e: Exception) { toast(e.message) } }
    }

    private fun showInput(h: String, buttonText: String, type: Int, submit: (String) -> Unit) {
        clear()
        headerIcon(R.drawable.ic_telegram)
        title("ورود به تلگرام")
        val e = edit(h, type)
        btn(buttonText) { val v = e.text.toString().trim(); if (v.isNotEmpty()) submit(v) }
        btn("بازگشت به منو") { showMenu() }
    }

    private fun render(s: TdApi.AuthorizationState?) {
        when (s) {
            null, is TdApi.AuthorizationStateWaitTdlibParameters -> showMsg("در حال اتصال...")
            is TdApi.AuthorizationStateWaitPhoneNumber ->
                showInput("شماره تلگرام با کد کشور (+98...)", "ارسال کد", InputType.TYPE_CLASS_PHONE) {
                    fire(TdApi.SetAuthenticationPhoneNumber(it, null))
                }
            is TdApi.AuthorizationStateWaitCode ->
                showInput("کدی که تلگرام فرستاد", "تأیید", InputType.TYPE_CLASS_NUMBER) {
                    fire(TdApi.CheckAuthenticationCode(it))
                }
            is TdApi.AuthorizationStateWaitPassword ->
                showInput("رمز تأیید دو مرحله‌ای", "ورود",
                    InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD) {
                    fire(TdApi.CheckAuthenticationPassword(it))
                }
            is TdApi.AuthorizationStateReady -> showHome()
            else -> showMsg("وضعیت نامشخص: ${s.javaClass.simpleName}")
        }
    }

    // ---------- Telegram: home & sync ----------
    private fun showHome(message: String? = null) {
        clear()
        headerIcon(R.drawable.ic_telegram)
        title("عکس مخاطب‌ها از تلگرام")
        label("مخاطبینی که عکس ندارند خودکار عکس می‌گیرند. برای مخاطبینی که از قبل عکس دارند، اول عکس‌ها را نشانت می‌دهم و تو انتخاب می‌کنی.")
        if (message != null) label(message)
        btn("دریافت عکس یک مخاطب") { pickTelegramNumber() }
        btn("همگام‌سازی همه مخاطبین") { runSync() }
        status = label("")
        btn("خروج از حساب تلگرام") {
            fire(TdApi.LogOut())
            toast("بعد از خروج، اپ را کامل ببند و دوباره باز کن")
        }
        btn("بازگشت به منو") { showMenu() }
    }

    private fun pickTelegramNumber() {
        if (!hasPerms()) { requestPermissions(perms, 1); return }
        clear()
        title("دریافت عکس یک مخاطب")
        label("نام یا شماره را جست‌وجو کن. فقط شماره‌ای که تأیید می‌کنی به تلگرام فرستاده می‌شود.")
        val input = edit("نام یا شماره", InputType.TYPE_CLASS_TEXT)
        val country = edit("کد کشور شماره‌های محلی", InputType.TYPE_CLASS_NUMBER, "98")
        btn("بازگشت") { showHome() }
        val hint = label("")
        val results = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        holder.addView(results)
        var search: Job? = null
        fun refresh() {
            search?.cancel()
            results.removeAllViews()
            val query = input.text.toString().trim()
            hint.text = "جست‌وجو در گوشی…"
            search = scope.launch {
                try {
                    if (query.isNotEmpty()) delay(250)
                    val rows = withContext(Dispatchers.IO) {
                        ContactsHelper.searchNumbers(contentResolver, query)
                    }
                    if (results.parent == null) return@launch
                    hint.text = when {
                        rows.isEmpty() -> "شماره‌ای پیدا نشد. بخشی از نام یا شماره را امتحان کن."
                        query.isEmpty() -> "آخرین مخاطب‌های ویرایش‌شده"
                        rows.size >= 30 -> "۳۰ نتیجه اول • برای محدود کردن نتایج بیشتر بنویس"
                        else -> "شمارهٔ مورد نظر را انتخاب کن"
                    }
                    for (contact in rows) {
                        val raw = contact.raws.single()
                        results.addView(Button(this@MainActivity).apply {
                            setAllCaps(false)
                            text = contact.name + "\n\u200e" + raw
                            setOnClickListener {
                                val cc = SingleNumber.digits(country.text.toString()).trimStart('0')
                                if (cc.length !in 1..3) {
                                    country.error = "کد کشور را وارد کن"
                                    return@setOnClickListener
                                }
                                val number = SingleNumber.normalize(raw, cc)
                                if (number == null) {
                                    toast("شماره معتبر نیست. شماره را در مخاطبین بررسی کن.")
                                    return@setOnClickListener
                                }
                                android.app.AlertDialog.Builder(this@MainActivity)
                                    .setTitle(contact.name)
                                    .setMessage("فقط این شماره در تلگرام جست‌وجو شود؟\n\u200e+$number\nعکس خالی و در صورت فعال بودن، کارت خالی تکمیل می‌شود.")
                                    .setNegativeButton("لغو", null)
                                    .setPositiveButton("دریافت عکس") { _, _ -> runSync(contact to number) }
                                    .show()
                            }
                        })
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: SecurityException) {
                    hint.text = "اجازه دسترسی به مخاطبین را در تنظیمات گوشی فعال کن."
                } catch (_: Exception) {
                    hint.text = "خواندن فهرست ممکن نشد. نام یا شماره را جست‌وجو کن."
                }
            }
        }
        input.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: android.text.Editable?) { refresh() }
        })
        refresh()
    }

    private var telegramJob: Job? = null

    private fun runSync(single: Pair<PhoneContact, String>? = null) {
        if (telegramJob?.isActive == true) return
        if (!hasPerms()) { toast("اول دسترسی مخاطبین را بده"); requestPermissions(perms, 1); return }
        source = "tg"
        clear()
        title(if (single == null) "همگام‌سازی همه" else single.first.name)
        status = label("در حال دریافت از تلگرام…")
        val cancel = btn("توقف دریافت") { telegramJob?.cancel() }
        telegramJob = scope.launch {
            try {
                val contacts: List<PhoneContact>
                val found: Map<Long, TgPhoto>
                if (single != null) {
                    val (contact, number) = single
                    val photo = withTimeout(45000L) { tg.fetchOne(number) }
                    if (photo == null) {
                        showHome("برای شمارهٔ انتخابی عکس قابل دسترسی پیدا نشد. حریم خصوصی تلگرام می‌تواند علت باشد.")
                        return@launch
                    }
                    contacts = listOf(contact)
                    found = mapOf(contact.id to photo)
                } else {
                    contacts = withContext(Dispatchers.IO) { ContactsHelper.load(contentResolver) }
                    val keys = contacts.flatMap { it.keys }.toSet()
                    val progress = status
                    val photos = tg.fetchPhotos(keys) { d, t ->
                        runOnUiThread { progress?.text = "بررسی مخاطبین تلگرام: $d از $t" }
                    }
                    found = contacts.mapNotNull { c ->
                        c.keys.firstNotNullOfOrNull { photos[it] }?.let { c.id to it }
                    }.toMap()
                }
                ensureActive()
                cancel.visibility = View.GONE
                status?.text = "در حال پردازش عکس‌ها…"
                val r = withContext(Dispatchers.IO) { process(contacts, found) }
                finish(r)
            } catch (_: TimeoutCancellationException) {
                showHome("تلگرام به‌موقع پاسخ نداد. دوباره تلاش کن.")
            } catch (_: CancellationException) {
                if (!isDestroyed) showHome("دریافت متوقف شد.")
            } catch (e: Exception) {
                showHome("خطا: ${e.message}")
            }
        }
    }

    // ---------- shared: apply / review ----------
    private val ultra get() = prefs.getBoolean("ultra", false)

    private fun process(contacts: List<PhoneContact>, found: Map<Long, TgPhoto>, note: String? = null): SyncResult {
        val cr = contentResolver
        val makeCard = prefs.getBoolean("make_card", true)
        val cardIds: Set<Long> = when {
            !makeCard -> emptySet()
            contacts.size == 1 -> setOf(contacts.single().id).filterTo(mutableSetOf()) { ContactsHelper.cardCount(cr, it) > 0 }
            else -> ContactsHelper.contactsWithCard(cr)
        }
        var added = 0; var failed = 0; var matched = 0; var cardsAdded = 0; var cardsFailed = 0
        val conflicts = mutableListOf<Conflict>()
        for (c in contacts) {
            val p = found[c.id] ?: continue
            matched++
            val area = ContactsHelper.pixelArea(p.path)
            if (area <= 0) continue
            val prevArea = prefs.getLong("area_${c.id}", 0L)
            val cardArea = prefs.getLong("cardArea_${c.id}", prevArea)
            // a photo we already applied (maybe from another app) that is as big or bigger wins
            val better = prevArea == 0L || area > prevArea
            val needCard = makeCard && c.id !in cardIds
            val upgrade = ultra && makeCard && !needCard && area > 0 &&
                area >= cardArea && !prefs.getBoolean("uhd27_${c.id}", false)
            if (!better && !needCard && !upgrade && !(makeCard && area > cardArea)) continue
            val hash = md5(File(p.path).readBytes())
            var photoConf = false
            var cardConf = false
            if (better) {
                if (c.photoUri == null) {
                    val jpeg = ContactsHelper.prepareJpeg(p.path)
                    if (jpeg != null && ContactsHelper.writePhoto(cr, c.id, jpeg)) {
                        added++; prefs.edit().putString("h_${c.id}", hash).putLong("area_${c.id}", area).apply()
                    } else failed++
                } else if (prefs.getString("h_${c.id}", null) != hash) {
                    photoConf = true
                }
            }
            if (makeCard) {
                if (needCard) {
                    if (ContactsHelper.writeCard(cr, c.id, p.path, false, ultra)) {
                        cardsAdded++
                        prefs.edit().putString("c_${c.id}", hash).putBoolean("uhd27_${c.id}", ultra).putLong("cardArea_${c.id}", area).apply()
                    } else cardsFailed++
                } else if (upgrade || area > cardArea && prefs.getString("c_${c.id}", null) != hash) {
                    cardConf = true
                }
            }
            if (photoConf || cardConf) conflicts.add(Conflict(c, p, hash, photoConf, cardConf))
        }
        return SyncResult(contacts.size, matched, added, failed, conflicts, note, cardsAdded, cardsFailed)
    }

    private fun finish(r: SyncResult) {
        val summary = "مخاطبین گوشی: ${r.total}\nعکس پیدا شده: ${r.matched}\n" +
                "عکس خودکار اضافه شد: ${r.added}" +
                (if (r.failed > 0) "\nناموفق: ${r.failed}" else "") +
                (if (prefs.getBoolean("make_card", true)) "\nکارت تمام‌صفحه ساخته شد: ${r.cardsAdded}" else "") +
                (if (r.cardsFailed > 0) "\nکارت ناموفق: ${r.cardsFailed}" else "") +
                (if (r.note != null) "\n${r.note}" else "")
        if (r.conflicts.isEmpty()) goHome(summary) else showReview(r.conflicts, summary)
    }

    private fun goHome(message: String) { if (source == "wa") showWaHome(message) else showHome(message) }

    private fun md5(b: ByteArray) =
        MessageDigest.getInstance("MD5").digest(b).joinToString("") { "%02x".format(it) }

    private fun compareRow(
        labelText: String, cb: CheckBox,
        loadCur: () -> android.graphics.Bitmap?, loadNew: () -> android.graphics.Bitmap?,
        loadInfo: () -> String = { "" }
    ) {
        val cur = ImageView(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(72), dp(72)); scaleType = ImageView.ScaleType.CENTER_CROP
        }
        val nw = ImageView(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(72), dp(72)); scaleType = ImageView.ScaleType.CENTER_CROP
        }
        val arrow = TextView(this).apply { text = "←"; textSize = 20f; setPadding(dp(8), 0, dp(8), 0) }
        val lbl = TextView(this).apply { text = labelText; setPadding(dp(8), 0, 0, 0) }
        holder.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(4), 0, dp(4))
            addView(cb); addView(cur); addView(arrow); addView(nw); addView(lbl)
        })
        scope.launch {
            val (ab, info) = withContext(Dispatchers.IO) { (loadCur() to loadNew()) to loadInfo() }
            val (a, b) = ab
            if (a != null) cur.setImageBitmap(a)
            if (b != null) nw.setImageBitmap(b)
            if (info.isNotEmpty()) lbl.text = labelText + "\n" + info
        }
    }

    private var applying = false

    private fun applySelected(photos: List<Conflict>, cards: List<Conflict>, summary: String) {
        if (applying) return
        applying = true
        val progress = ApplyProgress(photos.size, cards.size)
        val useUltra = ultra
        clear()
        title("در حال اعمال انتخاب‌ها")
        val bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal)
        bar.max = progress.total
        holder.addView(bar, LinearLayout.LayoutParams.MATCH_PARENT, dp(18))
        val counts = label(progress.counts())
        val current = label("")
        val eta = label("زمان تقریبی باقی‌مانده: در حال محاسبه…")
        label("عکس و کارت هر مخاطب جداگانه شمرده می‌شوند. تغییرات انجام‌شده پس از توقف باقی می‌مانند.")
        lateinit var stop: Button
        stop = btn("توقف پس از مورد جاری") {
            progress.stop()
            stop.isEnabled = false
            stop.text = "در حال توقف…"
            eta.text = "پس از پایان مورد جاری متوقف می‌شود."
        }
        (holder.parent as? ScrollView)?.scrollTo(0, 0)
        holder.keepScreenOn = true
        scope.launch {
            try {
                for ((card, items) in listOf(false to photos, true to cards)) {
                    for (c in items) {
                        if (progress.stopping) break
                        current.text = (if (card) "کارت تمام‌صفحه" else "عکس مخاطب") + " • " + c.contact.name
                        val started = android.os.SystemClock.elapsedRealtime()
                        val success = withContext(Dispatchers.IO) {
                            try {
                                replaceSelected(c, card, useUltra)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (_: Exception) {
                                false
                            }
                        }
                        progress.record(card, success, android.os.SystemClock.elapsedRealtime() - started)
                        bar.progress = progress.done
                        counts.text = progress.counts()
                        if (!progress.stopping) eta.text = "زمان تقریبی باقی‌مانده: " + progress.estimate()
                    }
                }
                goHome(progress.result() + "\n\n" + summary)
            } finally {
                holder.keepScreenOn = false
                applying = false
            }
        }
    }

    private fun replaceSelected(c: Conflict, card: Boolean, useUltra: Boolean): Boolean {
        val id = c.contact.id
        val path = c.photo.path
        val area = ContactsHelper.pixelArea(path)
        if (area <= 0) return false
        val edit = prefs.edit()
        if (card) {
            if (!ContactsHelper.writeCard(contentResolver, id, path, true, useUltra)) return false
            edit.putLong("cardArea_$id", area).putString("c_$id", c.hash).putBoolean("uhd27_$id", useUltra)
        } else {
            val jpeg = ContactsHelper.prepareJpeg(path) ?: return false
            if (!ContactsHelper.writePhoto(contentResolver, id, jpeg)) return false
            edit.putLong("area_$id", area).putString("h_$id", c.hash)
        }
        edit.apply()
        return true
    }

    private fun previewCard(c: Conflict) {
        val dialog = android.app.Dialog(this, android.R.style.Theme_Material_NoActionBar_Fullscreen)
        val frame = FrameLayout(this)
        val image = ImageView(this).apply { scaleType = ImageView.ScaleType.FIT_CENTER }
        frame.addView(image, -1, -1)
        val controls = LinearLayout(this).apply { gravity = Gravity.CENTER }
        val toggle = Button(this).apply { text = "در حال پردازش…"; isEnabled = false }
        controls.addView(toggle)
        controls.addView(Button(this).apply { text = "بستن"; setOnClickListener { dialog.dismiss() } })
        frame.addView(controls, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
        dialog.setContentView(frame)
        dialog.show()
        val job = scope.launch {
            val (fresh, old) = withContext(Dispatchers.IO) {
                val fresh = runCatching { ContactsHelper.preview(c.photo.path) }.getOrNull()
                val old = runCatching { ContactsHelper.currentCard(contentResolver, c.contact.id) }.getOrNull()
                fresh to old
            }
            if (fresh == null) {
                toast("پیش‌نمایش آماده نشد")
                dialog.dismiss()
                return@launch
            }
            image.setImageBitmap(fresh)
            toggle.text = if (old == null) "کارت فعلی در دسترس نیست" else "نمایش کارت فعلی"
            toggle.isEnabled = old != null
            var showingNew = true
            toggle.setOnClickListener {
                showingNew = !showingNew
                image.setImageBitmap(if (showingNew) fresh else old)
                toggle.text = if (showingNew) "نمایش کارت فعلی" else "نمایش کارت جدید"
            }
        }
        dialog.setOnDismissListener { job.cancel(); image.setImageDrawable(null) }
    }

    private fun showReview(conflicts: List<Conflict>, summary: String) {
        clear()
        title("جایگزین شود؟")
        label(summary)
        label("هر مورد را که می‌خواهی عوض شود تیک بزن. (راست: فعلی، چپ: جدید)")
        val photoChecks = mutableListOf<Pair<CheckBox, Conflict>>()
        val cardChecks = mutableListOf<Pair<CheckBox, Conflict>>()
        btn("انتخاب همه") {
            val all = (photoChecks + cardChecks).any { !it.first.isChecked }
            (photoChecks + cardChecks).forEach { it.first.isChecked = all }
        }
        btn("اعمال انتخاب‌شده‌ها") {
            val selPhoto = photoChecks.filter { it.first.isChecked }.map { it.second }
            val selCard = cardChecks.filter { it.first.isChecked }.map { it.second }
            if (selPhoto.isEmpty() && selCard.isEmpty()) { goHome(summary + "\nچیزی جایگزین نشد."); return@btn }
            applySelected(selPhoto, selCard, summary)
        }
        for (c in conflicts) {
            holder.addView(TextView(this).apply {
                text = c.contact.name; textSize = 16f; setPadding(0, dp(12), 0, dp(2))
            })
            if (c.photoConflict) {
                val cb = CheckBox(this)
                photoChecks.add(cb to c)
                compareRow(
                    "عکس دایره‌ای", cb,
                    { ContactsHelper.thumbFromUri(contentResolver, c.contact.photoUri!!) },
                    { ContactsHelper.thumbFromFile(c.photo.path) },
                    {
                        "فعلی " + ContactsHelper.dimsOfUri(contentResolver, c.contact.photoUri!!) +
                                " ← جدید " + ContactsHelper.dimsOfFile(c.photo.path)
                    }
                )
            }
            if (c.cardConflict) {
                val cb = CheckBox(this)
                cardChecks.add(cb to c)
                compareRow(
                    if (ultra) "بازسازی کارت Ultra HD" else "کارت تمام‌صفحه", cb,
                    { ContactsHelper.cardThumb(contentResolver, c.contact.id) },
                    { ContactsHelper.thumbFromFile(c.photo.path) },
                    { "عکس جدید " + ContactsHelper.dimsOfFile(c.photo.path) }
                )
                if (ultra) btn("مقایسه تمام‌صفحه کارت") { previewCard(c) }
            }
        }
    }

    // ---------- WhatsApp ----------
    private fun openWhatsApp() {
        inTg = false
        try {
            wa.init()
        } catch (e: Throwable) {
            showMsg("خطا در راه‌اندازی واتساپ: ${e.message}")
            holder.addView(Button(this).apply { text = "بازگشت به منو"; setOnClickListener { showMenu() } })
            return
        }
        if (wa.isLoggedIn()) showWaHome() else showWaPair()
    }

    private fun showWaPair() {
        clear()
        headerIcon(R.drawable.ic_whatsapp)
        title("اتصال به واتساپ")
        label("اپ مثل «واتساپ وب» به‌عنوان یک دستگاه لینک‌شده وصل می‌شود. شماره‌ات را با کد کشور بنویس تا یک کد ۸ حرفی بدهم.")
        label("ریسک: واتساپ این کار را رسماً قبول ندارد و ممکن است شماره را محدود کند.")
        val phoneE = edit("شماره واتساپ با کد کشور (+98...)", InputType.TYPE_CLASS_PHONE)
        btn("دریافت کد اتصال") {
            val ph = phoneE.text.toString().trim()
            if (ph.isEmpty()) return@btn
            status?.text = "در حال اتصال به واتساپ (تا ۹۰ ثانیه صبر کن)..."
            scope.launch {
                try {
                    val code = wa.pair(ph)
                    showWaCode(code)
                } catch (e: Exception) {
                    status?.text = "خطا: ${e.message}"
                }
            }
        }
        status = label("")
        btn("بازگشت به منو") { showMenu() }
    }

    private fun showWaCode(code: String) {
        clear()
        title("کد اتصال")
        holder.addView(TextView(this).apply {
            text = code; textSize = 34f; typeface = Typeface.MONOSPACE
            gravity = Gravity.CENTER; setPadding(0, dp(16), 0, dp(16)); setTextIsSelectable(true)
        })
        label("در واتساپ برو به: تنظیمات ← دستگاه‌های لینک‌شده ← لینک کردن دستگاه ← «لینک با شماره تلفن» و این کد را وارد کن.")
        val st = label("منتظر تأیید...")
        scope.launch {
            var waited = 0
            while (!wa.isLoggedIn() && waited < 300) { delay(1000); waited++ }
            if (wa.isLoggedIn()) {
                st.text = "وصل شد."
                delay(1500)
                showWaHome()
            } else {
                st.text = "زمان تمام شد. دوباره امتحان کن."
            }
        }
        btn("بازگشت به منو") { showMenu() }
    }

    private fun showWaHome(message: String? = null) {
        clear()
        headerIcon(R.drawable.ic_whatsapp)
        title("عکس مخاطب‌ها از واتساپ")
        label("برای کم شدن ریسک، عکس‌ها آهسته گرفته می‌شوند (حدود ۲ تا ۴ ثانیه برای هر مخاطب) و هر مخاطب تا ۷ روز دوباره چک نمی‌شود. حین کار، اپ را باز و صفحه را روشن نگه دار.")
        label("کد کشور برای شماره‌هایی که با 0 شروع می‌شوند (ایران: 98):")
        val ccE = edit("کد کشور", InputType.TYPE_CLASS_NUMBER, prefs.getString("cc", "98") ?: "98")
        if (message != null) label(message)
        btn("شروع همگام‌سازی") {
            val cc = ccE.text.toString().trim().ifEmpty { "98" }
            prefs.edit().putString("cc", cc).apply()
            runWaSync(cc)
        }
        status = label("")
        btn("خروج از حساب واتساپ") {
            scope.launch {
                try { wa.logout(); showWaPair() } catch (e: Exception) { toast(e.message) }
            }
        }
        btn("بازگشت به منو") { showMenu() }
    }

    private fun runWaSync(cc: String) {
        if (!hasPerms()) { toast("اول دسترسی مخاطبین را بده"); requestPermissions(perms, 1); return }
        source = "wa"
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        status?.text = "در حال اتصال به واتساپ..."
        scope.launch {
            try {
                val r = withContext(Dispatchers.IO) { doWaSync(cc) }
                finish(r)
            } catch (e: Exception) {
                status?.text = "خطا: ${e.message}"
            } finally {
                window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
        }
    }

    private fun setStatus(t: String) = runOnUiThread { status?.text = t }

    private suspend fun doWaSync(cc: String): SyncResult {
        wa.connect()
        val now = System.currentTimeMillis()
        val week = 7L * 24 * 3600 * 1000
        val contacts = ContactsHelper.load(contentResolver)
        val todo = contacts.filter { now - prefs.getLong("wa_t_${it.id}", 0L) > week }

        // 1) which numbers are on WhatsApp
        val numbers = LinkedHashSet<String>()
        for (c in todo) for (r in c.raws) Intl.normalize(r, cc)?.let { numbers.add(it) }
        val onWa = HashMap<String, String>()
        val chunks = numbers.toList().chunked(30)
        for ((i, chunk) in chunks.withIndex()) {
            setStatus("بررسی شماره‌ها در واتساپ: ${i + 1} از ${chunks.size}")
            onWa.putAll(wa.check(chunk))
            delay(1500)
        }

        // 2) photos, slowly
        val found = HashMap<Long, TgPhoto>()
        // Reuse recent WhatsApp downloads only when they match the last applied card.
        if (ultra && prefs.getBoolean("make_card", true)) {
            for (c in contacts) {
                if (now - prefs.getLong("wa_t_${c.id}", 0L) > week) continue
                val cached = File(cacheDir, "wa_${c.id}.jpg")
                val hash = prefs.getString("c_${c.id}", null) ?: continue
                if (cached.isFile && runCatching { md5(cached.readBytes()) }.getOrNull() == hash) found[c.id] = TgPhoto(c.name, cached.path)
            }
        }
        val targets = ArrayList<Pair<PhoneContact, String>>()
        for (c in todo) {
            val jid = c.raws.firstNotNullOfOrNull { r -> Intl.normalize(r, cc)?.let { onWa[it] } }
            if (jid == null) prefs.edit().putLong("wa_t_${c.id}", now).apply() else targets.add(c to jid)
        }
        var note: String? = null
        var errors = 0
        for ((i, t) in targets.withIndex()) {
            val (c, jid) = t
            setStatus("دریافت عکس از واتساپ: ${i + 1} از ${targets.size}")
            try {
                val bytes = wa.photo(jid)
                if (bytes != null && bytes.isNotEmpty()) {
                    val f = File(cacheDir, "wa_${c.id}.jpg")
                    f.writeBytes(bytes)
                    found[c.id] = TgPhoto(c.name, f.path)
                }
                prefs.edit().putLong("wa_t_${c.id}", System.currentTimeMillis()).apply()
                errors = 0
            } catch (e: Exception) {
                errors++
                if (errors >= 3) { note = "واتساپ جواب نداد (${e.message}). بعداً دوباره ادامه بده."; break }
            }
            delay((2000..4000).random().toLong())
        }
        return process(contacts, found, note)
    }
}
