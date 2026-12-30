package com.parsiptv.app

import android.content.Intent
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.os.Bundle
import android.view.View
import android.widget.LinearLayout
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.core.widget.addTextChangedListener
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import com.google.android.material.button.MaterialButton
import com.parsiptv.app.data.M3uParser
import com.parsiptv.app.databinding.ActivityMainBinding
import com.parsiptv.app.epg.EpgRepository
import com.parsiptv.app.model.Channel
import com.parsiptv.app.ui.ChannelAdapter
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var adapter: ChannelAdapter

    private var allChannels: List<Channel> = emptyList()
    private var selectedGroup: String = GROUP_ALL
    private var searchQuery: String = ""
    private val categoryButtons = mutableListOf<Pair<String, MaterialButton>>()

    companion object {
        private const val GROUP_ALL = "همه شبکه‌ها"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.decorView.layoutDirection = View.LAYOUT_DIRECTION_RTL

        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        applySystemInsets()

        allChannels = M3uParser.loadChannels(this)
        setupRecyclerView()
        setupCategoryButtons()
        setupSearch()
        applyFilter()
        loadInitialEpg()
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
        val spanCount = if (resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE) {
            3
        } else {
            2
        }

        adapter = ChannelAdapter { channel ->
            val intent = Intent(this, PlayerActivity::class.java).apply {
                putExtra(PlayerActivity.EXTRA_CHANNEL_INDEX, channel.number - 1)
            }
            startActivity(intent)
        }

        binding.rvChannels.layoutManager = GridLayoutManager(this, spanCount)
        binding.rvChannels.adapter = adapter
    }

    private fun setupCategoryButtons() {
        val groups = linkedSetOf(GROUP_ALL)
        allChannels.forEach { groups.add(it.group) }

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
        val activeText = ContextCompat.getColor(this, R.color.bg_dark)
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
        val filtered = allChannels.filter { channel ->
            val matchesGroup = selectedGroup == GROUP_ALL || channel.group == selectedGroup
            val matchesSearch = searchQuery.isEmpty() ||
                channel.name.contains(searchQuery, ignoreCase = true) ||
                channel.group.contains(searchQuery, ignoreCase = true) ||
                channel.tvgId.contains(searchQuery, ignoreCase = true)
            matchesGroup && matchesSearch
        }

        adapter.submitList(filtered)
        binding.tvChannelCount.text = "${toPersianDigits(filtered.size.toString())} شبکه"
        binding.tvEmptyState.visibility = if (filtered.isEmpty()) View.VISIBLE else View.GONE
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
}
