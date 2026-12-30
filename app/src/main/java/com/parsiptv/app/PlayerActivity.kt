package com.parsiptv.app

import android.app.PictureInPictureParams
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.net.Uri
import android.os.Bundle
import android.util.Rational
import android.view.LayoutInflater
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.annotation.OptIn
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.updatePadding
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.AspectRatioFrameLayout
import coil.load
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.textfield.TextInputEditText
import com.parsiptv.app.audio.AudioBoostManager
import com.parsiptv.app.data.M3uParser
import com.parsiptv.app.databinding.ActivityPlayerBinding
import com.parsiptv.app.epg.ChannelEpg
import com.parsiptv.app.epg.EpgRepository
import com.parsiptv.app.model.Channel
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

@OptIn(UnstableApi::class)
class PlayerActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_CHANNEL_INDEX = "extra_channel_index"
    }

    private lateinit var binding: ActivityPlayerBinding
    private lateinit var audioBoostManager: AudioBoostManager
    private var player: ExoPlayer? = null
    private var channels: List<Channel> = emptyList()
    private var currentIndex: Int = 0
    private var resizeModeIndex: Int = 0
    private var currentChannelEpg: ChannelEpg? = null
    private var epgJob: Job? = null

    private val resizeModes = intArrayOf(
        AspectRatioFrameLayout.RESIZE_MODE_FIT,
        AspectRatioFrameLayout.RESIZE_MODE_ZOOM,
        AspectRatioFrameLayout.RESIZE_MODE_FILL
    )

    private val resizeModeLabels = arrayOf("متناسب", "بزرگ‌نمایی", "تمام‌صفحه")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.decorView.layoutDirection = View.LAYOUT_DIRECTION_RTL

        binding = ActivityPlayerBinding.inflate(layoutInflater)
        setContentView(binding.root)

        audioBoostManager = AudioBoostManager(this)

        channels = M3uParser.loadChannels(this)
        if (channels.isEmpty()) {
            finish()
            return
        }

        currentIndex = intent.getIntExtra(EXTRA_CHANNEL_INDEX, 0).coerceIn(0, channels.lastIndex)

        setupInsets()
        setupControls()
        initPlayer()
        updateBoostButtonUi()
        playChannelAt(currentIndex)
    }

    private fun setupInsets() {
        ViewCompat.setOnApplyWindowInsetsListener(binding.topOverlayBar) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            view.updatePadding(
                left = bars.left + dpToPx(12),
                top = bars.top + dpToPx(8),
                right = bars.right + dpToPx(12),
                bottom = dpToPx(8)
            )
            insets
        }
    }

    private fun setupControls() {
        binding.btnBack.setOnClickListener { finish() }

        binding.btnPrevChannel.setOnClickListener {
            val prev = if (currentIndex > 0) currentIndex - 1 else channels.lastIndex
            playChannelAt(prev)
        }

        binding.btnNextChannel.setOnClickListener {
            val next = if (currentIndex < channels.lastIndex) currentIndex + 1 else 0
            playChannelAt(next)
        }

        binding.btnRetry.setOnClickListener {
            playChannelAt(currentIndex)
        }

        binding.btnAudioBoost.setOnClickListener {
            showAudioBoostSheet()
        }

        binding.btnEpg.setOnClickListener {
            showEpgSheet()
        }

        binding.btnAspectRatio.setOnClickListener {
            resizeModeIndex = (resizeModeIndex + 1) % resizeModes.size
            binding.playerView.resizeMode = resizeModes[resizeModeIndex]
            binding.btnAspectRatio.text = resizeModeLabels[resizeModeIndex]
        }

        binding.btnFullscreen.setOnClickListener {
            val isLandscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
            requestedOrientation = if (isLandscape) {
                ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            } else {
                ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            }
        }

        binding.btnPip.setOnClickListener {
            enterPipMode()
        }

        binding.playerView.setControllerVisibilityListener(
            androidx.media3.ui.PlayerView.ControllerVisibilityListener { visibility ->
                if (!isInPictureInPictureMode) {
                    binding.topOverlayBar.visibility = visibility
                    binding.channelNavBar.visibility = visibility
                    updateEpgBannerVisibility(visibility)
                }
            }
        )
    }

    private fun initPlayer() {
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(15_000, 45_000, 2_000, 4_000)
            .build()

        val audioAttributes = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
            .build()

        player = ExoPlayer.Builder(this)
            .setLoadControl(loadControl)
            .setAudioAttributes(audioAttributes, true)
            .setHandleAudioBecomingNoisy(true)
            .build()
            .also { exo ->
                binding.playerView.player = exo
                if (exo.audioSessionId != C.AUDIO_SESSION_ID_UNSET) {
                    audioBoostManager.attachToAudioSession(exo.audioSessionId)
                }
                exo.addListener(object : Player.Listener {
                    override fun onAudioSessionIdChanged(audioSessionId: Int) {
                        if (audioSessionId != C.AUDIO_SESSION_ID_UNSET) {
                            audioBoostManager.attachToAudioSession(audioSessionId)
                        }
                    }

                    override fun onPlaybackStateChanged(playbackState: Int) {
                        when (playbackState) {
                            Player.STATE_BUFFERING -> {
                                binding.progressBuffering.visibility = View.VISIBLE
                                binding.errorContainer.visibility = View.GONE
                            }
                            Player.STATE_READY -> {
                                binding.progressBuffering.visibility = View.GONE
                                binding.errorContainer.visibility = View.GONE
                                if (exo.audioSessionId != C.AUDIO_SESSION_ID_UNSET) {
                                    audioBoostManager.attachToAudioSession(exo.audioSessionId)
                                }
                            }
                            Player.STATE_ENDED -> {
                                binding.progressBuffering.visibility = View.GONE
                            }
                            Player.STATE_IDLE -> Unit
                        }
                    }

                    override fun onPlayerError(error: PlaybackException) {
                        binding.progressBuffering.visibility = View.GONE
                        binding.errorContainer.visibility = View.VISIBLE
                        binding.tvErrorMessage.text =
                            "خطا در پخش شبکه (${error.errorCodeName}). اتصال اینترنت یا فیلترشکن را بررسی کنید و دوباره تلاش کنید."
                    }
                })
            }
    }

    private fun playChannelAt(index: Int) {
        currentIndex = index.coerceIn(0, channels.lastIndex)
        val channel = channels[currentIndex]

        binding.tvPlayerChannelName.text = channel.name
        binding.tvPlayerChannelGroup.text = channel.group
        binding.ivPlayerLogo.load(channel.logoUrl.ifBlank { null }) {
            placeholder(R.drawable.ic_tv_placeholder)
            error(R.drawable.ic_tv_placeholder)
        }
        binding.errorContainer.visibility = View.GONE
        binding.progressBuffering.visibility = View.VISIBLE

        loadEpgForCurrentChannel(channel, forceRefresh = false)

        val dataSourceFactory = OkHttpDataSource.Factory(ParsIptvApp.sharedOkHttpClient)
        val mediaItem = MediaItem.fromUri(Uri.parse(channel.streamUrl))
        val mediaSource = if (channel.streamUrl.contains(".m3u8", ignoreCase = true)) {
            HlsMediaSource.Factory(dataSourceFactory)
                .setAllowChunklessPreparation(true)
                .createMediaSource(mediaItem)
        } else {
            DefaultMediaSourceFactory(dataSourceFactory).createMediaSource(mediaItem)
        }

        player?.apply {
            stop()
            setMediaSource(mediaSource)
            prepare()
            playWhenReady = true
        }
    }

    private fun loadEpgForCurrentChannel(channel: Channel, forceRefresh: Boolean) {
        epgJob?.cancel()
        currentChannelEpg = null

        val supported = EpgRepository.isSupported(channel.tvgId)
        binding.btnEpg.visibility = if (supported) View.VISIBLE else View.GONE
        binding.epgBanner.visibility = View.GONE

        if (!supported) return

        epgJob = lifecycleScope.launch {
            val epg = EpgRepository.getEpgForChannel(
                this@PlayerActivity,
                channel.tvgId,
                forceRefresh = forceRefresh
            )
            if (channels[currentIndex].tvgId != channel.tvgId) return@launch
            currentChannelEpg = epg
            bindEpgBanner(epg)
        }
    }

    private fun bindEpgBanner(epg: ChannelEpg?) {
        val nowProg = epg?.currentProgram()
        val nextProg = epg?.nextProgram()
        if (nowProg == null && nextProg == null) {
            binding.epgBanner.visibility = View.GONE
            return
        }

        binding.tvEpgNow.text = if (nowProg != null) {
            "اکنون (${nowProg.formattedTimeRange()}): ${nowProg.title}"
        } else {
            "برنامه فعلی ثبت نشده است"
        }

        if (nextProg != null) {
            binding.tvEpgNext.visibility = View.VISIBLE
            binding.tvEpgNext.text = "بعدی (${nextProg.formattedTimeRange()}): ${nextProg.title}"
        } else {
            binding.tvEpgNext.visibility = View.GONE
        }

        updateEpgBannerVisibility(binding.topOverlayBar.visibility)
    }

    private fun updateEpgBannerVisibility(controllerVisibility: Int) {
        val hasContent = currentChannelEpg?.let { it.currentProgram() != null || it.nextProgram() != null } == true
        binding.epgBanner.visibility =
            if (!isInPictureInPictureMode && hasContent && controllerVisibility == View.VISIBLE) {
                View.VISIBLE
            } else {
                View.GONE
            }
    }

    private fun updateBoostButtonUi() {
        val preset = audioBoostManager.currentPreset
        binding.btnAudioBoost.text = preset.shortBadge
        val colorRes = if (preset == AudioBoostManager.BoostPreset.OFF) {
            R.color.text_primary
        } else {
            R.color.boost_active
        }
        binding.btnAudioBoost.setTextColor(ContextCompat.getColor(this, colorRes))
    }

    private fun showAudioBoostSheet() {
        val dialog = BottomSheetDialog(this)
        val view = LayoutInflater.from(this).inflate(R.layout.dialog_audio_boost, null)
        view.layoutDirection = View.LAYOUT_DIRECTION_RTL
        dialog.setContentView(view)

        val tvEngine = view.findViewById<TextView>(R.id.tvBoostEngine)
        val chipGroup = view.findViewById<ChipGroup>(R.id.chipGroupBoost)

        tvEngine.text = "موتور پردازش صدا: ${audioBoostManager.activeEngineName}"

        AudioBoostManager.BoostPreset.entries.forEach { preset ->
            val chip = layoutInflater.inflate(R.layout.item_category_chip, chipGroup, false) as Chip
            chip.id = View.generateViewId()
            chip.text = preset.label
            chip.isChecked = (audioBoostManager.currentPreset == preset)
            chip.setOnClickListener {
                audioBoostManager.currentPreset = preset
                updateBoostButtonUi()
            }
            chipGroup.addView(chip)
        }

        dialog.show()
    }

    private fun showEpgSheet() {
        val channel = channels[currentIndex]
        val dialog = BottomSheetDialog(this)
        val view = LayoutInflater.from(this).inflate(R.layout.dialog_epg, null)
        view.layoutDirection = View.LAYOUT_DIRECTION_RTL
        dialog.setContentView(view)

        val tvTitle = view.findViewById<TextView>(R.id.tvEpgSheetTitle)
        val tvSource = view.findViewById<TextView>(R.id.tvEpgSource)
        val listContainer = view.findViewById<LinearLayout>(R.id.epgListContainer)
        val tvEmpty = view.findViewById<TextView>(R.id.tvEpgEmpty)
        val etCustomUrl = view.findViewById<TextInputEditText>(R.id.etCustomXmltvUrl)
        val btnSaveXmltv = view.findViewById<MaterialButton>(R.id.btnSaveXmltv)
        val btnRefresh = view.findViewById<MaterialButton>(R.id.btnRefreshEpg)

        tvTitle.text = "جدول پخش ${channel.name}"
        etCustomUrl.setText(EpgRepository.getCustomXmltvUrl(this))

        fun renderEpg(epg: ChannelEpg?) {
            tvSource.text = "منبع EPG: ${epg?.sourceLabel ?: "در حال دریافت..."}"
            listContainer.removeAllViews()
            val programs = epg?.programs.orEmpty()
            if (programs.isEmpty()) {
                tvEmpty.visibility = View.VISIBLE
            } else {
                tvEmpty.visibility = View.GONE
                val nowMs = System.currentTimeMillis()
                programs.forEach { prog ->
                    val row = LayoutInflater.from(this)
                        .inflate(R.layout.item_epg_program, listContainer, false)
                    val tvTime = row.findViewById<TextView>(R.id.tvEpgItemTime)
                    val tvName = row.findViewById<TextView>(R.id.tvEpgItemTitle)
                    val tvNowTag = row.findViewById<TextView>(R.id.tvEpgItemNowTag)

                    tvTime.text = prog.formattedTimeRange()
                    tvName.text = prog.title
                    val isCurrent = prog.isNow(nowMs)
                    tvNowTag.visibility = if (isCurrent) View.VISIBLE else View.GONE
                    row.setBackgroundColor(
                        ContextCompat.getColor(
                            this,
                            if (isCurrent) R.color.surface_elevated else android.R.color.transparent
                        )
                    )
                    listContainer.addView(row)
                }
            }
        }

        renderEpg(currentChannelEpg)

        btnRefresh.setOnClickListener {
            tvSource.text = "در حال به‌روزرسانی..."
            lifecycleScope.launch {
                val updated = EpgRepository.getEpgForChannel(
                    this@PlayerActivity,
                    channel.tvgId,
                    forceRefresh = true
                )
                currentChannelEpg = updated
                bindEpgBanner(updated)
                renderEpg(updated)
            }
        }

        btnSaveXmltv.setOnClickListener {
            val url = etCustomUrl.text?.toString()?.trim().orEmpty()
            EpgRepository.setCustomXmltvUrl(this, url)
            tvSource.text = "در حال دریافت از منبع جدید..."
            lifecycleScope.launch {
                val updated = EpgRepository.getEpgForChannel(
                    this@PlayerActivity,
                    channel.tvgId,
                    forceRefresh = true
                )
                currentChannelEpg = updated
                bindEpgBanner(updated)
                renderEpg(updated)
            }
        }

        dialog.show()
    }

    private fun enterPipMode() {
        val params = PictureInPictureParams.Builder()
            .setAspectRatio(Rational(16, 9))
            .build()
        enterPictureInPictureMode(params)
    }

    override fun onPictureInPictureModeChanged(
        isInPictureInPictureMode: Boolean,
        newConfig: Configuration
    ) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        if (isInPictureInPictureMode) {
            binding.topOverlayBar.visibility = View.GONE
            binding.channelNavBar.visibility = View.GONE
            binding.epgBanner.visibility = View.GONE
            binding.playerView.useController = false
        } else {
            binding.playerView.useController = true
            binding.topOverlayBar.visibility = View.VISIBLE
            binding.channelNavBar.visibility = View.VISIBLE
            updateEpgBannerVisibility(View.VISIBLE)
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        updateImmersiveMode(newConfig.orientation == Configuration.ORIENTATION_LANDSCAPE)
    }

    private fun updateImmersiveMode(immersive: Boolean) {
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        if (immersive) {
            controller.systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.hide(WindowInsetsCompat.Type.systemBars())
        } else {
            controller.show(WindowInsetsCompat.Type.systemBars())
        }
    }

    override fun onStop() {
        super.onStop()
        if (!isInPictureInPictureMode) {
            player?.pause()
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        epgJob?.cancel()
        audioBoostManager.release()
        binding.playerView.player = null
        player?.release()
        player = null
    }

    private fun dpToPx(dp: Int): Int {
        return (dp * resources.displayMetrics.density).toInt()
    }
}
