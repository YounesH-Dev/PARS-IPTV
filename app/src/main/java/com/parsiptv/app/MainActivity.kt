package com.parsiptv.app

import android.content.Intent
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.LinearLayout
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.core.widget.addTextChangedListener
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import com.google.android.material.button.MaterialButton
import com.parsiptv.app.auth.AuthManager
import com.parsiptv.app.data.M3uParser
import com.parsiptv.app.databinding.ActivityMainBinding
import com.parsiptv.app.epg.EpgRepository
import com.parsiptv.app.model.Channel
import com.parsiptv.app.ui.ChannelAdapter
import com.parsiptv.app.update.UpdateChecker
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var adapter: ChannelAdapter

    private var allChannels: List<Channel> = emptyList()
    private var tvChannels: List<Channel> = emptyList()
    private var radioChannels: List<Channel> = emptyList()
    private var iribChannels: List<Channel> = emptyList()
    private var iribRadioChannels: List<Channel> = emptyList()

    private var activeSection: String = "tv"
    private var selectedGroup: String = "همه شبکه‌ها"
    private var searchQuery: String = ""
    private val categoryButtons = mutableListOf<Pair<String, MaterialButton>>()

    override fun onCreate(savedInstanceState: Bundle?) {
        AuthManager.applySavedTheme(this)
        super.onCreate(savedInstanceState)

        val session = AuthManager.currentSession ?: AuthManager.tryRestoreSession(this)
        if (session == null) {
            startActivity(Intent(this, LoginActivity::class.java))
            finish()
            return
        }

        window.decorView.layoutDirection = View.LAYOUT_DIRECTION_RTL
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        applySystemInsets()

        allChannels = M3uParser.loadChannels(this)
        tvChannels = allChannels.filter { !it.isRadio && !it.isIrib }
        radioChannels = allChannels.filter { it.isRadio && !it.isIrib }
        iribChannels = allChannels.filter { it.isIrib && !it.isRadio }
        iribRadioChannels = allChannels.filter { it.isIrib && it.isRadio }

        setupHeader(session.displayName, session.isAdmin)
        setupHomeChooser()
        setupRecyclerView()
        setupSearch()
        loadInitialEpg()
        handleIncomingDeepLink(intent?.getStringExtra(EXTRA_DEEP_LINK))
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingDeepLink(intent.getStringExtra(EXTRA_DEEP_LINK))
    }

    private fun normalizeSection(raw: String?): String = when (raw?.trim()?.lowercase()) {
        "radio" -> "radio"
        "irib" -> "irib"
        "irib_radio", "irib-radio" -> "irib_radio"
        else -> "tv"
    }

    private fun handleIncomingDeepLink(rawUri: String?) {
        if (rawUri.isNullOrBlank()) return
        val uri = Uri.parse(rawUri.trim())
        val scheme = uri.scheme?.lowercase() ?: return

        var rawSection: String? = null
        var num: Int? = null

        when (scheme) {
            "parsiptv" -> {
                val segs = uri.pathSegments
                if (segs.size >= 2) {
                    rawSection = segs[0]
                    num = segs[1].toIntOrNull()
                }
            }
            "https", "http" -> {
                rawSection = uri.getQueryParameter("s") ?: uri.getQueryParameter("section")
                num = (uri.getQueryParameter("n") ?: uri.getQueryParameter("num") ?: uri.getQueryParameter("number"))?.toIntOrNull()
            }
            else -> return
        }

        if (rawSection.isNullOrBlank() || num == null || num <= 0) return
        val section = normalizeSection(rawSection)
        val pool = getSectionPool(section)
        val target = pool.firstOrNull { it.number == num } ?: return

        enterMediaMode(section)
        val playerIntent = Intent(this, PlayerActivity::class.java).apply {
            putExtra(PlayerActivity.EXTRA_SECTION, target.mediaSection)
            putExtra(PlayerActivity.EXTRA_IS_RADIO, target.isRadio)
            putExtra(PlayerActivity.EXTRA_CHANNEL_NUMBER, target.number)
        }
        startActivity(playerIntent)
    }

    private fun setupHeader(displayName: String, isAdmin: Boolean) {
        binding.tvUserGreeting.text = if (isAdmin) "👑 مدیر سیستم • نسخه ۶.۰.۲" else "👤 $displayName • نسخه ۶.۰.۲"

        // Update button is visible to ALL users (source URL hidden from non-admins);
        // User Management button is strictly visible ONLY to Admin
        binding.btnAdminUpdate.visibility = View.VISIBLE
        binding.btnAdminUsers.visibility = if (isAdmin) View.VISIBLE else View.GONE

        val isLight = AuthManager.isLightTheme(this)
        binding.btnThemeToggle.text = if (isLight) "🌙" else "☀️"

        binding.btnThemeToggle.setOnClickListener {
            val nextLight = !AuthManager.isLightTheme(this)
            AuthManager.setLightTheme(this, nextLight)
            recreate()
        }

        binding.btnLockApp.setOnClickListener {
            AuthManager.lockAndClearSession(this)
            val intent = Intent(this, LoginActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
            }
            startActivity(intent)
            finish()
        }

        binding.btnAdminUpdate.setOnClickListener {
            showUpdateDialog()
        }

        binding.btnAdminUsers.setOnClickListener {
            if (!AuthManager.isCurrentUserAdmin()) return@setOnClickListener
            showAdminUsersDialog()
        }
    }

    private fun getSectionPool(section: String): List<Channel> = when (section) {
        "radio" -> radioChannels
        "irib" -> iribChannels
        "irib_radio" -> iribRadioChannels
        else -> tvChannels
    }

    private fun getAllLabel(section: String): String = when (section) {
        "radio" -> "همه رادیوها"
        "irib" -> "همه شبکه‌های IRIB"
        "irib_radio" -> "همه رادیوهای IRIB"
        else -> "همه شبکه‌ها"
    }

    private fun setupHomeChooser() {
        val tvCountFa = toPersianDigits(tvChannels.size.toString())
        val radioCountFa = toPersianDigits(radioChannels.size.toString())
        val iribCountFa = toPersianDigits(iribChannels.size.toString())
        val iribRadioCountFa = toPersianDigits(iribRadioChannels.size.toString())
        val tvCatsFa = toPersianDigits(tvChannels.map { it.group }.distinct().size.toString())
        val radioCatsFa = toPersianDigits(radioChannels.map { it.group }.distinct().size.toString())
        val iribCatsFa = toPersianDigits(iribChannels.map { it.group }.distinct().size.toString())
        val iribRadioCatsFa = toPersianDigits(iribRadioChannels.map { it.group }.distinct().size.toString())

        binding.tvHomeTvSub.text = "$tvCountFa شبکه در $tvCatsFa دسته موضوعی"
        binding.tvHomeRadioSub.text = "$radioCountFa ایستگاه در $radioCatsFa دسته موضوعی"
        binding.tvHomeIribSub.text = "$iribCountFa شبکه در $iribCatsFa دسته موضوعی"
        binding.tvHomeIribRadioSub.text = "$iribRadioCountFa ایستگاه در $iribRadioCatsFa دسته موضوعی"
        binding.btnModeTv.text = "📺 تلویزیون ($tvCountFa)"
        binding.btnModeRadio.text = "📻 رادیو ($radioCountFa)"
        binding.btnModeIrib.text = "تلویزیون IRIB ($iribCountFa)"
        binding.btnModeIribRadio.text = "رادیو IRIB ($iribRadioCountFa)"

        binding.cardHomeTv.setOnClickListener { enterMediaMode("tv") }
        binding.cardHomeRadio.setOnClickListener { enterMediaMode("radio") }
        binding.cardHomeIrib.setOnClickListener { enterMediaMode("irib") }
        binding.cardHomeIribRadio.setOnClickListener { enterMediaMode("irib_radio") }
        binding.btnModeTv.setOnClickListener { enterMediaMode("tv") }
        binding.btnModeRadio.setOnClickListener { enterMediaMode("radio") }
        binding.btnModeIrib.setOnClickListener { enterMediaMode("irib") }
        binding.btnModeIribRadio.setOnClickListener { enterMediaMode("irib_radio") }
    }

    private fun enterMediaMode(section: String) {
        activeSection = section
        binding.homeSectionChooser.visibility = View.GONE
        binding.sectionBrowserContainer.visibility = View.VISIBLE

        selectedGroup = getAllLabel(section)
        binding.etSearch.hint = when (section) {
            "radio" -> getString(R.string.search_hint_radio)
            "irib" -> "جستجوی شبکه IRIB..."
            "irib_radio" -> "جستجوی رادیو IRIB..."
            else -> getString(R.string.search_hint_tv)
        }

        updateModeSwitcherStyles()
        setupCategoryButtons()
        applyFilter()
    }

    private fun updateModeSwitcherStyles() {
        val activeBg = ContextCompat.getColor(this, R.color.accent_primary)
        val activeText = ContextCompat.getColor(this, R.color.on_accent)
        val idleBg = ContextCompat.getColor(this, R.color.surface_elevated)
        val idleText = ContextCompat.getColor(this, R.color.text_primary)
        val idleStroke = ContextCompat.getColor(this, R.color.divider_subtle)

        fun style(btn: MaterialButton, active: Boolean) {
            btn.backgroundTintList = ColorStateList.valueOf(if (active) activeBg else idleBg)
            btn.setTextColor(if (active) activeText else idleText)
            btn.strokeColor = ColorStateList.valueOf(if (active) activeBg else idleStroke)
        }

        style(binding.btnModeTv, activeSection == "tv")
        style(binding.btnModeRadio, activeSection == "radio")
        style(binding.btnModeIrib, activeSection == "irib")
        style(binding.btnModeIribRadio, activeSection == "irib_radio")
    }

    private fun loadInitialEpg() {
        lifecycleScope.launch {
            val epgMap = EpgRepository.prefetchSupportedChannels(this@MainActivity)
            if (epgMap.isNotEmpty()) {
                adapter.updateEpgMap(epgMap)
            }
        }
    }

    private fun applySystemInsets() {
        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { view, insets ->
            val systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            view.updatePadding(
                left = systemBars.left,
                top = systemBars.top,
                right = systemBars.right,
                bottom = systemBars.bottom
            )
            insets
        }
    }

    private fun setupRecyclerView() {
        val spanCount = if (resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE) 3 else 2

        adapter = ChannelAdapter { channel ->
            val intent = Intent(this, PlayerActivity::class.java).apply {
                putExtra(PlayerActivity.EXTRA_SECTION, channel.mediaSection)
                putExtra(PlayerActivity.EXTRA_IS_RADIO, channel.isRadio)
                putExtra(PlayerActivity.EXTRA_CHANNEL_NUMBER, channel.number)
            }
            startActivity(intent)
        }

        binding.rvChannels.layoutManager = GridLayoutManager(this, spanCount)
        binding.rvChannels.adapter = adapter
    }

    private fun setupCategoryButtons() {
        val activePool = getSectionPool(activeSection)
        val allLabel = getAllLabel(activeSection)
        val groups = linkedSetOf(allLabel)
        activePool.forEach { groups.add(it.group) }

        binding.categoryButtonsContainer.removeAllViews()
        categoryButtons.clear()

        groups.forEach { groupName ->
            val btn = layoutInflater.inflate(
                R.layout.item_category_button,
                binding.categoryButtonsContainer,
                false
            ) as MaterialButton
            btn.text = groupName
            btn.setOnClickListener {
                selectedGroup = groupName
                updateCategoryButtonStates()
                applyFilter()
            }
            val lp = btn.layoutParams as LinearLayout.LayoutParams
            lp.marginEnd = dpToPx(8)
            btn.layoutParams = lp
            binding.categoryButtonsContainer.addView(btn)
            categoryButtons.add(groupName to btn)
        }
        updateCategoryButtonStates()
    }

    private fun updateCategoryButtonStates() {
        val activeBg = ContextCompat.getColor(this, R.color.accent_primary)
        val activeText = ContextCompat.getColor(this, R.color.on_accent)
        val idleBg = ContextCompat.getColor(this, R.color.surface_elevated)
        val idleText = ContextCompat.getColor(this, R.color.text_primary)
        val idleStroke = ContextCompat.getColor(this, R.color.divider_subtle)

        categoryButtons.forEach { (groupName, btn) ->
            val selected = groupName == selectedGroup
            btn.backgroundTintList = ColorStateList.valueOf(if (selected) activeBg else idleBg)
            btn.setTextColor(if (selected) activeText else idleText)
            btn.strokeColor = ColorStateList.valueOf(if (selected) activeBg else idleStroke)
        }
    }

    private fun setupSearch() {
        binding.etSearch.addTextChangedListener { editable ->
            searchQuery = editable?.toString()?.trim().orEmpty()
            binding.btnClearSearch.visibility = if (searchQuery.isEmpty()) View.GONE else View.VISIBLE
            applyFilter()
        }

        binding.btnClearSearch.setOnClickListener {
            binding.etSearch.text?.clear()
        }
    }

    private fun applyFilter() {
        val activePool = getSectionPool(activeSection)
        val allLabel = getAllLabel(activeSection)

        val filtered = activePool.filter { channel ->
            val matchesGroup = selectedGroup == allLabel || channel.group == selectedGroup
            val matchesSearch = searchQuery.isEmpty() ||
                channel.name.contains(searchQuery, ignoreCase = true) ||
                channel.group.contains(searchQuery, ignoreCase = true) ||
                channel.tvgId.contains(searchQuery, ignoreCase = true)
            matchesGroup && matchesSearch
        }

        adapter.submitList(filtered)
        val unit = if (activeSection == "radio" || activeSection == "irib_radio") "رادیو" else "شبکه"
        binding.tvChannelCount.text = "${toPersianDigits(filtered.size.toString())} $unit"
        binding.tvEmptyState.visibility = if (filtered.isEmpty()) View.VISIBLE else View.GONE
    }

    private fun showUpdateDialog() {
        val isAdmin = AuthManager.isCurrentUserAdmin()
        val builder = AlertDialog.Builder(this)
            .setTitle("🔄 به‌روزرسانی PARS IPTV")
            .setMessage("در حال اتصال به سرور و بررسی آخرین نسخه...")
            .setPositiveButton("⬇ دانلود و نصب نسخه جدید", null)
            .setNegativeButton("بستن", null)

        // Update source URL is strictly visible ONLY to Admin
        if (isAdmin) {
            builder.setNeutralButton("منبع به‌روزرسانی (مدیر)") { _, _ ->
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(UpdateChecker.RELEASES_PAGE_URL)))
            }
        }

        val dialog = builder.create()
        dialog.show()

        val btnDownload = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
        btnDownload.visibility = View.GONE

        lifecycleScope.launch {
            val res = UpdateChecker.checkForUpdates(this@MainActivity)
            if (!dialog.isShowing) return@launch
            dialog.setMessage("نسخه فعلی: ${res.currentVersion}\n\n${res.message}")
            val apkUrl = res.apkDownloadUrl
            if (res.hasUpdate && !apkUrl.isNullOrBlank()) {
                btnDownload.visibility = View.VISIBLE
                btnDownload.setOnClickListener {
                    btnDownload.isEnabled = false
                    dialog.setMessage("در حال دانلود نسخه جدید: ۰٪")
                    lifecycleScope.launch {
                        val apkFile = UpdateChecker.downloadApk(this@MainActivity, apkUrl) { pct ->
                            if (dialog.isShowing) {
                                dialog.setMessage("در حال دانلود نسخه جدید: ${toPersianDigits(pct.toString())}٪")
                            }
                        }
                        if (apkFile != null && apkFile.exists()) {
                            dialog.dismiss()
                            val uri = FileProvider.getUriForFile(
                                this@MainActivity,
                                "${packageName}.fileprovider",
                                apkFile
                            )
                            val installIntent = Intent(Intent.ACTION_VIEW).apply {
                                setDataAndType(uri, "application/vnd.android.package-archive")
                                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                            }
                            startActivity(installIntent)
                        } else if (dialog.isShowing) {
                            dialog.setMessage("خطا در دانلود نسخه جدید. لطفاً اتصال اینترنت را بررسی کنید.")
                            btnDownload.isEnabled = true
                        }
                    }
                }
            }
        }
    }

    private fun showAdminUsersDialog() {
        val users = AuthManager.getRegisteredUsers(this)
        if (users.isEmpty()) {
            AlertDialog.Builder(this)
                .setTitle("👥 کاربران ثبت‌نام‌شده (جیمیل)")
                .setMessage("هنوز کاربری با جیمیل ثبت‌نام نکرده است.")
                .setPositiveButton("بستن", null)
                .show()
            return
        }
        val labels = users.map { "${it.displayName} (${it.email})" }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("👥 کاربران جیمیل (برای حذف لمس کنید)")
            .setItems(labels) { _, which ->
                val target = users[which]
                AlertDialog.Builder(this)
                    .setTitle("حذف کاربر")
                    .setMessage("آیا حساب ${target.email} حذف شود؟")
                    .setPositiveButton("حذف") { _, _ ->
                        AuthManager.deleteUser(this, target.email)
                        Toast.makeText(this, "حساب ${target.email} حذف شد", Toast.LENGTH_SHORT).show()
                    }
                    .setNegativeButton("لغو", null)
                    .show()
            }
            .setPositiveButton("بستن", null)
            .show()
    }

    private fun toPersianDigits(input: String): String {
        val persianDigits = charArrayOf('۰', '۱', '۲', '۳', '۴', '۵', '۶', '۷', '۸', '۹')
        return buildString(input.length) {
            for (ch in input) {
                if (ch in '0'..'9') append(persianDigits[ch - '0']) else append(ch)
            }
        }
    }

    private fun dpToPx(dp: Int): Int = (dp * resources.displayMetrics.density).toInt()

    companion object {
        const val EXTRA_DEEP_LINK = "extra_deep_link"
    }
}
