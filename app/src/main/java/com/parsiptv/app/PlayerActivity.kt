package com.parsiptv.app

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.BroadcastReceiver
import android.content.Intent
import android.content.IntentFilter
import android.database.ContentObserver
import android.media.AudioManager
import android.os.Build
import android.provider.Settings
import android.view.KeyEvent

import android.app.PictureInPictureParams
import android.content.ContentValues
import android.content.pm.ActivityInfo
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.util.Rational
import android.view.LayoutInflater
import android.view.TextureView
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.SeekBar
import android.widget.Toast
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
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.AspectRatioFrameLayout
import coil.dispose
import coil.load
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import com.google.android.material.textfield.TextInputEditText
import com.parsiptv.app.audio.AudioBoostManager
import com.parsiptv.app.data.IransedaResolver
import com.parsiptv.app.data.M3uParser
import com.parsiptv.app.databinding.ActivityPlayerBinding
import com.parsiptv.app.epg.ChannelEpg
import com.parsiptv.app.epg.EpgRepository
import com.parsiptv.app.media.HlsStreamRecorder
import com.parsiptv.app.model.Channel
import com.parsiptv.app.ui.LogoBadgeGenerator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(UnstableApi::class)
class PlayerActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_CHANNEL_INDEX = "extra_channel_index"
        const val EXTRA_SECTION = "extra_section"
        const val EXTRA_IS_RADIO = "extra_is_radio"
        const val EXTRA_CHANNEL_NUMBER = "extra_channel_number"
        private const val SEEK_STEP_MS = 10_000L
        private const val HUD_AUTO_HIDE_MS = 6_000L
    }

    private lateinit var binding: ActivityPlayerBinding
    private lateinit var audioBoostManager: AudioBoostManager
    private lateinit var streamRecorder: HlsStreamRecorder

    private var player: ExoPlayer? = null
    private var channels: List<Channel> = emptyList()
    private var currentIndex: Int = 0
    private var resizeModeIndex: Int = 0
    private var currentChannelEpg: ChannelEpg? = null
    private var epgJob: Job? = null
    private var resolveJob: Job? = null
    private var activeFallbackUrls: List<String> = emptyList()
    private var activeFallbackIndex: Int = 0
    private var isHudVisible: Boolean = true
    private var isManuallyStopped: Boolean = false
    private lateinit var audioManager: AudioManager
    private var isUserDraggingVolume = false
    private var isVolumeReceiverRegistered = false

    private val volumeBroadcastReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (!isUserDraggingVolume) {
                updateVolumePercentLabel()
            }
        }
    }

    private val volumeContentObserver = object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean) {
            super.onChange(selfChange)
            if (!isUserDraggingVolume) {
                updateVolumePercentLabel()
            }
        }
    }
    private var manualQualityLabel: String? = null

    private val uiHandler = Handler(Looper.getMainLooper())
    private val autoHideRunnable = Runnable {
        val curIsRadio = channels.getOrNull(currentIndex)?.isRadio == true
        if (!isInPictureInPictureMode && !curIsRadio && player?.isPlaying == true) {
            setHudVisible(false)
        }
    }

    private val resizeModes = intArrayOf(
        AspectRatioFrameLayout.RESIZE_MODE_FIT,
        AspectRatioFrameLayout.RESIZE_MODE_ZOOM,
        AspectRatioFrameLayout.RESIZE_MODE_FILL
    )

    private val resizeModeLabels = arrayOf("متناسب", "زوم", "تمام‌صفحه")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.decorView.layoutDirection = View.LAYOUT_DIRECTION_RTL

        binding = ActivityPlayerBinding.inflate(layoutInflater)
        setContentView(binding.root)

        audioBoostManager = AudioBoostManager(this)
        streamRecorder = HlsStreamRecorder(this)
        audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        volumeControlStream = AudioManager.STREAM_MUSIC

        val all = M3uParser.loadChannels(this)
        val section = intent.getStringExtra(EXTRA_SECTION)
            ?: if (intent.getBooleanExtra(EXTRA_IS_RADIO, false)) "radio" else "tv"
        channels = all.filter { it.mediaSection == section }.ifEmpty { all }
        if (channels.isEmpty()) {
            finish()
            return
        }

        val targetNumber = intent.getIntExtra(EXTRA_CHANNEL_NUMBER, -1)
        currentIndex = if (targetNumber > 0) {
            channels.indexOfFirst { it.number == targetNumber }.takeIf { it >= 0 } ?: 0
        } else {
            intent.getIntExtra(EXTRA_CHANNEL_INDEX, 0).coerceIn(0, channels.lastIndex)
        }

        setupInsets()
        setupControls()
        initPlayer()
        updateBoostButtonUi()
        playChannelAt(currentIndex)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val all = M3uParser.loadChannels(this)
        val section = intent.getStringExtra(EXTRA_SECTION)
            ?: if (intent.getBooleanExtra(EXTRA_IS_RADIO, false)) "radio" else "tv"
        val nextPool = all.filter { it.mediaSection == section }.ifEmpty { all }
        if (nextPool.isEmpty()) return
        channels = nextPool
        val targetNumber = intent.getIntExtra(EXTRA_CHANNEL_NUMBER, -1)
        val nextIdx = if (targetNumber > 0) {
            channels.indexOfFirst { it.number == targetNumber }.takeIf { it >= 0 } ?: 0
        } else {
            intent.getIntExtra(EXTRA_CHANNEL_INDEX, 0).coerceIn(0, channels.lastIndex)
        }
        playChannelAt(nextIdx)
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
        ViewCompat.setOnApplyWindowInsetsListener(binding.bottomControlDeck) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            view.updatePadding(
                left = dpToPx(10),
                top = dpToPx(10),
                right = dpToPx(10),
                bottom = bars.bottom + dpToPx(10)
            )
            insets
        }
    }

    private fun setupControls() {
        binding.playerTouchLayer.setOnClickListener {
            setHudVisible(!isHudVisible)
        }

        binding.btnBack.setOnClickListener { finish() }

        // Transport controls: Prev, -10s, Play/Pause, +10s, Next
        binding.btnPrevChannel.setOnClickListener {
            resetHudAutoHide()
            val prev = if (currentIndex > 0) currentIndex - 1 else channels.lastIndex
            playChannelAt(prev)
        }

        binding.btnNextChannel.setOnClickListener {
            resetHudAutoHide()
            val next = if (currentIndex < channels.lastIndex) currentIndex + 1 else 0
            playChannelAt(next)
        }

        binding.btnPlayPause.setOnClickListener {
            resetHudAutoHide()
            if (isManuallyStopped) {
                isManuallyStopped = false
                playChannelAt(currentIndex)
                return@setOnClickListener
            }
            val exo = player ?: return@setOnClickListener
            if (exo.isPlaying) {
                exo.pause()
            } else {
                if (exo.playbackState == Player.STATE_ENDED || exo.playbackState == Player.STATE_IDLE) {
                    exo.prepare()
                }
                exo.play()
            }
            updatePlayPauseIcon()
        }

        // Middle-side quick controls: Volume slider + +/- synced live with device STREAM_MUSIC
        binding.seekVolume.max = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        updateVolumePercentLabel()
        binding.seekVolume.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (fromUser) {
                    resetHudAutoHide()
                    val minVol = getMinMusicVolume()
                    val target = progress.coerceAtLeast(minVol)
                    audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, target, 0)
                    updateVolumePercentLabel(updateSlider = false)
                }
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {
                isUserDraggingVolume = true
                resetHudAutoHide()
            }
            override fun onStopTrackingTouch(seekBar: SeekBar?) {
                isUserDraggingVolume = false
                resetHudAutoHide()
                updateVolumePercentLabel(updateSlider = true)
            }
        })

        binding.btnVolUp.setOnClickListener {
            resetHudAutoHide()
            audioManager.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_RAISE, AudioManager.FLAG_SHOW_UI)
            updateVolumePercentLabel()
        }

        binding.btnVolDown.setOnClickListener {
            resetHudAutoHide()
            audioManager.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI)
            updateVolumePercentLabel()
        }

        binding.btnStop.setOnClickListener {
            resetHudAutoHide()
            val exo = player ?: return@setOnClickListener
            isManuallyStopped = true
            if (streamRecorder.isRecording) {
                streamRecorder.stop()
                updateRecordButtonUi(false)
            }
            exo.stop()
            exo.clearMediaItems()
            binding.progressBuffering.visibility = View.GONE
            if (channels.getOrNull(currentIndex)?.isRadio == true) {
                binding.radioBeatVisualizer.setPlayingState(false)
                binding.tvRadioLivePill.text = "⏹ پخش متوقف شد"
            }
            updatePlayPauseIcon()
            showQuickToast("⏹ پخش متوقف شد")
        }

        binding.btnShareChannel.setOnClickListener {
            resetHudAutoHide()
            val ch = channels.getOrNull(currentIndex) ?: return@setOnClickListener
            val kind = ch.mediaSection
            val deepLink = "https://younesh-dev.github.io/PARS-IPTV/open/?s=$kind&n=${ch.number}"
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("PARS IPTV", deepLink))
            val shareText = "پخش زنده «${ch.name}» در اپلیکیشن PARS IPTV:\n$deepLink"
            val shareIntent = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_SUBJECT, "PARS IPTV — ${ch.name}")
                putExtra(Intent.EXTRA_TEXT, shareText)
            }
            showQuickToast("لینک اختصاصی شبکه کپی شد")
            startActivity(Intent.createChooser(shareIntent, "اشتراک‌گذاری لینک اختصاصی شبکه"))
        }

        binding.btnSeekBack.setOnClickListener {
            resetHudAutoHide()
            val exo = player ?: return@setOnClickListener
            val target = (exo.currentPosition - SEEK_STEP_MS).coerceAtLeast(0L)
            exo.seekTo(target)
            showQuickToast("۱۰ ثانیه به عقب")
        }

        binding.btnSeekForward.setOnClickListener {
            resetHudAutoHide()
            val exo = player ?: return@setOnClickListener
            val duration = exo.duration
            val target = if (duration != C.TIME_UNSET && duration > 0) {
                (exo.currentPosition + SEEK_STEP_MS).coerceAtMost(duration)
            } else {
                exo.currentPosition + SEEK_STEP_MS
            }
            exo.seekTo(target)
            showQuickToast("۱۰ ثانیه به جلو")
        }

        binding.tvLiveBadge.setOnClickListener {
            resetHudAutoHide()
            player?.seekToDefaultPosition()
            showQuickToast("بازگشت به پخش زنده")
        }

        // Action menu buttons
        binding.btnQuality.setOnClickListener {
            resetHudAutoHide()
            showQualitySheet()
        }

        binding.btnAudioBoost.setOnClickListener {
            resetHudAutoHide()
            showAudioBoostSheet()
        }

        binding.btnScreenshot.setOnClickListener {
            resetHudAutoHide()
            captureScreenshot()
        }

        binding.btnRecord.setOnClickListener {
            resetHudAutoHide()
            toggleRecording()
        }

        binding.btnCodecInfo.setOnClickListener {
            resetHudAutoHide()
            showCodecInfoSheet()
        }

        binding.btnEpg.setOnClickListener {
            resetHudAutoHide()
            showEpgSheet()
        }

        binding.btnAspectRatio.setOnClickListener {
            resetHudAutoHide()
            resizeModeIndex = (resizeModeIndex + 1) % resizeModes.size
            binding.playerView.resizeMode = resizeModes[resizeModeIndex]
            binding.btnAspectRatio.text = resizeModeLabels[resizeModeIndex]
        }

        val toggleScreenOrientation = {
            resetHudAutoHide()
            val isLandscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
            requestedOrientation = if (isLandscape) {
                ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            } else {
                ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            }
        }
        binding.btnCenterRotate.setOnClickListener { toggleScreenOrientation() }

        binding.btnPip.setOnClickListener {
            enterPipMode()
        }

        binding.btnRetry.setOnClickListener {
            playChannelAt(currentIndex)
        }
    }

    private fun getMinMusicVolume(): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            audioManager.getStreamMinVolume(AudioManager.STREAM_MUSIC)
        } else {
            0
        }

    private fun updateVolumePercentLabel(updateSlider: Boolean = true) {
        val cur = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
        val min = getMinMusicVolume()
        val max = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(min + 1)
        val pct = (((cur - min).coerceAtLeast(0) * 100) / (max - min)).coerceIn(0, 100)
        binding.tvVolPercent.text = "${toPersianDigits(pct.toString())}٪"
        if (updateSlider) {
            if (binding.seekVolume.max != max) binding.seekVolume.max = max
            binding.seekVolume.progress = cur.coerceIn(0, max)
        }
    }

    private fun updateCenterRotateVisibility() {
        val isRadio = channels.getOrNull(currentIndex)?.isRadio == true
        binding.btnCenterRotate.visibility =
            if (isHudVisible && !isRadio && !isInPictureInPictureMode) View.VISIBLE else View.GONE
    }

    private fun setHudVisible(visible: Boolean) {
        if (isInPictureInPictureMode) return
        isHudVisible = visible
        val state = if (visible) View.VISIBLE else View.GONE
        binding.topOverlayBar.visibility = state
        binding.bottomControlDeck.visibility = state
        binding.sidePlayerDock.visibility = state
        updateCenterRotateVisibility()
        if (visible) {
            resetHudAutoHide()
        } else {
            uiHandler.removeCallbacks(autoHideRunnable)
        }
    }

    private fun resetHudAutoHide() {
        uiHandler.removeCallbacks(autoHideRunnable)
        if (isHudVisible) {
            uiHandler.postDelayed(autoHideRunnable, HUD_AUTO_HIDE_MS)
        }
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

                    override fun onIsPlayingChanged(isPlaying: Boolean) {
                        updatePlayPauseIcon()
                        if (channels.getOrNull(currentIndex)?.isRadio == true) {
                            binding.radioBeatVisualizer.setPlayingState(isPlaying)
                            binding.tvRadioLivePill.text = if (isPlaying) "📻 پخش زنده رادیو" else "⏸ پخش متوقف شد"
                        }
                        if (isPlaying) resetHudAutoHide()
                    }

                    override fun onTracksChanged(tracks: Tracks) {
                        updateQualityButtonLabel()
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
                                updateQualityButtonLabel()
                                if (exo.audioSessionId != C.AUDIO_SESSION_ID_UNSET) {
                                    audioBoostManager.attachToAudioSession(exo.audioSessionId)
                                }
                            }
                            Player.STATE_ENDED -> {
                                binding.progressBuffering.visibility = View.GONE
                            }
                            Player.STATE_IDLE -> Unit
                        }
                        updatePlayPauseIcon()
                    }

                    override fun onPlayerError(error: PlaybackException) {
                        val cur = channels.getOrNull(currentIndex)
                        if (cur != null && activeFallbackIndex + 1 < activeFallbackUrls.size) {
                            activeFallbackIndex++
                            val nextUrl = activeFallbackUrls[activeFallbackIndex]
                            binding.errorContainer.visibility = View.GONE
                            binding.progressBuffering.visibility = View.VISIBLE
                            startStreamPlayback(cur, nextUrl)
                            return
                        }
                        binding.progressBuffering.visibility = View.GONE
                        binding.errorContainer.visibility = View.VISIBLE
                        binding.tvErrorMessage.text =
                            "خطا در پخش شبکه (${error.errorCodeName}). اتصال اینترنت یا فیلترشکن را بررسی کنید و دوباره تلاش کنید."
                    }
                })
            }
    }

    private fun updatePlayPauseIcon() {
        val isPlaying = player?.isPlaying == true
        binding.btnPlayPause.setIconResource(
            if (isPlaying) R.drawable.ic_pause else R.drawable.ic_play
        )
    }

    private fun updateQualityButtonLabel() {
        val manual = manualQualityLabel
        if (manual != null) {
            binding.btnQuality.text = manual
            return
        }
        val height = player?.videoFormat?.height ?: 0
        binding.btnQuality.text = if (height > 0) "خودکار (${height}p)" else "کیفیت"
    }

    private fun playChannelAt(index: Int) {
        isManuallyStopped = false
        if (streamRecorder.isRecording) {
            streamRecorder.stop()
        }

        currentIndex = index.coerceIn(0, channels.lastIndex)
        val channel = channels[currentIndex]
        manualQualityLabel = null

        binding.tvPlayerChannelName.text = channel.name
        binding.tvPlayerChannelGroup.text = channel.group
        val badge = LogoBadgeGenerator.getDrawable(this, channel)
        binding.ivPlayerLogo.dispose()
        binding.ivPlayerLogo.setImageDrawable(badge)
        if (channel.logoUrl.isNotBlank()) {
            binding.ivPlayerLogo.load(channel.logoUrl.trim()) {
                crossfade(false)
                placeholder(badge)
                error(badge)
                fallback(badge)
            }
        }

        if (channel.isRadio) {
            binding.radioStageContainer.visibility = View.VISIBLE
            binding.tvRadioStageName.text = channel.name
            binding.tvRadioStageGroup.text = channel.group
            binding.tvRadioLivePill.text = "📻 پخش زنده رادیو"
            binding.ivRadioStageLogo.dispose()
            binding.ivRadioStageLogo.setImageDrawable(badge)
            if (channel.logoUrl.isNotBlank()) {
                binding.ivRadioStageLogo.load(channel.logoUrl.trim()) {
                    crossfade(false)
                    placeholder(badge)
                    error(badge)
                    fallback(badge)
                }
            }
            binding.radioBeatVisualizer.onBeatPulse = { alpha ->
                binding.radioLogoRingCard.alpha = alpha
            }
            binding.radioBeatVisualizer.setPlayingState(true)
            binding.radioBeatVisualizer.start()
        } else {
            binding.radioBeatVisualizer.stop()
            binding.radioStageContainer.visibility = View.GONE
        }
        binding.errorContainer.visibility = View.GONE
        binding.progressBuffering.visibility = View.VISIBLE
        binding.btnQuality.text = "کیفیت"

        loadEpgForCurrentChannel(channel, forceRefresh = false)

        resolveJob?.cancel()
        activeFallbackUrls = emptyList()
        activeFallbackIndex = 0
        setHudVisible(true)

        if (channel.isRadio && channel.isIrib && channel.iransedaCh.isNotBlank()) {
            val targetIdx = currentIndex
            resolveJob = lifecycleScope.launch {
                val candidates = try {
                    withContext(Dispatchers.IO) {
                        IransedaResolver.resolveStreamCandidates(channel)
                    }
                } catch (_: Throwable) {
                    emptyList()
                }
                if (currentIndex != targetIdx || isFinishing || isDestroyed) return@launch
                activeFallbackUrls = candidates.ifEmpty { listOf(channel.streamUrl) }
                activeFallbackIndex = 0
                startStreamPlayback(channel, activeFallbackUrls[0])
            }
        } else {
            startStreamPlayback(channel, channel.streamUrl)
        }
    }

    private fun startStreamPlayback(channel: Channel, streamUrl: String) {
        val headers = if (streamUrl.contains("iranseda.ir", ignoreCase = true)) {
            mapOf("Referer" to "https://radio.iranseda.ir/")
        } else {
            emptyMap()
        }
        val dataSourceFactory = OkHttpDataSource.Factory(ParsIptvApp.sharedOkHttpClient).apply {
            if (headers.isNotEmpty()) setDefaultRequestProperties(headers)
        }
        val mediaItem = MediaItem.fromUri(Uri.parse(streamUrl))
        val mediaSource = if (streamUrl.contains(".m3u8", ignoreCase = true)) {
            HlsMediaSource.Factory(dataSourceFactory)
                .setAllowChunklessPreparation(false)
                .createMediaSource(mediaItem)
        } else {
            DefaultMediaSourceFactory(dataSourceFactory).createMediaSource(mediaItem)
        }

        player?.apply {
            trackSelectionParameters = trackSelectionParameters
                .buildUpon()
                .clearOverridesOfType(C.TRACK_TYPE_VIDEO)
                .setPreferredAudioLanguages("fa", "per", "ar", "en")
                .build()
            stop()
            setMediaSource(mediaSource)
            prepare()
            playWhenReady = true
        }
    }

    // --- Screenshot from live video surface (TextureView) ---
    private fun captureScreenshot() {
        val textureView = binding.playerView.videoSurfaceView as? TextureView
        val bitmap = textureView?.bitmap
        if (bitmap == null) {
            showQuickToast("فریم ویدیو هنوز آماده نیست")
            return
        }

        val channelName = channels[currentIndex].name
        lifecycleScope.launch(Dispatchers.IO) {
            val savedName = saveBitmapToGallery(bitmap, channelName)
            bitmap.recycle()
            withContext(Dispatchers.Main) {
                if (savedName != null) {
                    showQuickToast("اسکرین‌شات در گالری (Pictures/PARS-IPTV) ذخیره شد")
                } else {
                    showQuickToast("خطا در ذخیره اسکرین‌شات")
                }
            }
        }
    }

    private fun saveBitmapToGallery(bitmap: Bitmap, channelName: String): String? {
        return try {
            val safeName = channelName
                .replace(Regex("[^\\p{L}\\p{N}_-]+"), "_")
                .trim('_')
                .take(24)
                .ifEmpty { "Channel" }
            val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
            val fileName = "PARS_IPTV_${safeName}_$stamp.png"

            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
                put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/PARS-IPTV")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }

            val resolver = contentResolver
            val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return null
            resolver.openOutputStream(uri)?.use { out ->
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
            }
            val done = ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }
            resolver.update(uri, done, null, null)
            fileName
        } catch (_: Throwable) {
            null
        }
    }

    // --- Live Video Recording ---
    private fun toggleRecording() {
        if (streamRecorder.isRecording) {
            streamRecorder.stop()
            updateRecordButtonUi(false)
            return
        }

        val channel = channels[currentIndex]
        updateRecordButtonUi(true)
        binding.tvRecordingStatus.visibility = View.VISIBLE
        binding.tvRecordingStatus.text = "● ضبط ۰۰:۰۰"

        streamRecorder.start(
            scope = lifecycleScope,
            streamUrl = channel.streamUrl,
            channelName = channel.name,
            isRadio = channel.isRadio,
            onProgress = { elapsedSec, bytes ->
                val min = elapsedSec / 60
                val sec = elapsedSec % 60
                val mb = bytes / (1024.0 * 1024.0)
                val timeStr = String.format(Locale.US, "%02d:%02d", min, sec)
                val sizeStr = String.format(Locale.US, "%.1f MB", mb)
                val prefix = if (channel.isRadio) "● ضبط MP3 " else "● ضبط "
                binding.tvRecordingStatus.text = "$prefix${toPersianDigits(timeStr)} ($sizeStr)"
            },
            onStopped = { result ->
                updateRecordButtonUi(false)
                binding.tvRecordingStatus.visibility = View.GONE
                if (result.success) {
                    if (result.isRadio) {
                        showQuickToast("فایل MP3 رادیو در Music/PARS-IPTV ذخیره شد (${result.displayName})")
                    } else {
                        showQuickToast("ویدیو در Movies/PARS-IPTV ذخیره شد (${result.displayName})")
                    }
                } else {
                    showQuickToast(result.errorMessage ?: "ضبط انجام نشد")
                }
            }
        )
    }

    private fun updateRecordButtonUi(recording: Boolean) {
        binding.btnRecord.text = if (recording) "توقف ضبط" else if (channels.getOrNull(currentIndex)?.isRadio == true) "ضبط MP3" else "ضبط"
        binding.btnRecord.setIconResource(if (recording) R.drawable.ic_stop_record else R.drawable.ic_record)
        val tint = ContextCompat.getColor(this, if (recording) R.color.live_red else R.color.text_primary)
        binding.btnRecord.setTextColor(tint)
        binding.btnRecord.iconTint = ColorStateList.valueOf(tint)
    }

    // --- Manual Video Quality Selector ---
    private fun showQualitySheet() {
        val exo = player ?: return
        val dialog = BottomSheetDialog(this)
        val view = LayoutInflater.from(this).inflate(R.layout.dialog_button_menu, null)
        view.layoutDirection = View.LAYOUT_DIRECTION_RTL
        dialog.setContentView(view)

        val tvTitle = view.findViewById<TextView>(R.id.tvMenuTitle)
        val tvSubtitle = view.findViewById<TextView>(R.id.tvMenuSubtitle)
        val container = view.findViewById<LinearLayout>(R.id.menuButtonsContainer)

        tvTitle.text = "انتخاب دستی کیفیت پخش"
        tvSubtitle.text = "کیفیت موردنظر را از استریم این شبکه انتخاب کنید"

        data class VideoOption(
            val label: String,
            val shortLabel: String,
            val height: Int,
            val bitrate: Int,
            val group: Tracks.Group,
            val trackIndex: Int,
            val isSelected: Boolean
        )

        val options = mutableListOf<VideoOption>()
        for (group in exo.currentTracks.groups) {
            if (group.type != C.TRACK_TYPE_VIDEO) continue
            for (i in 0 until group.length) {
                if (!group.isTrackSupported(i)) continue
                val fmt = group.getTrackFormat(i)
                val h = fmt.height
                val w = fmt.width
                val br = fmt.bitrate
                val brText = if (br > 0) {
                    if (br >= 1_000_000) String.format(Locale.US, " — %.1f Mbps", br / 1_000_000.0)
                    else " — ${br / 1000} Kbps"
                } else ""
                val resText = if (h > 0) "${h}p" else if (w > 0) "${w}px" else "کیفیت ${i + 1}"
                val hdTag = when {
                    h >= 1080 -> " (Full HD)"
                    h >= 720 -> " (HD)"
                    else -> ""
                }
                options.add(
                    VideoOption(
                        label = "$resText$hdTag$brText",
                        shortLabel = resText,
                        height = h,
                        bitrate = br,
                        group = group,
                        trackIndex = i,
                        isSelected = group.isTrackSelected(i)
                    )
                )
            }
        }

        val sorted = options.sortedWith(compareByDescending<VideoOption> { it.height }.thenByDescending { it.bitrate })

        // Auto button
        addMenuActionButton(
            container = container,
            text = "خودکار (تنظیم هوشمند بر اساس سرعت اینترنت)",
            isSelected = manualQualityLabel == null
        ) {
            manualQualityLabel = null
            exo.trackSelectionParameters = exo.trackSelectionParameters
                .buildUpon()
                .clearOverridesOfType(C.TRACK_TYPE_VIDEO)
                .build()
            if (exo.isCurrentMediaItemLive) {
                exo.seekToDefaultPosition()
            }
            updateQualityButtonLabel()
            dialog.dismiss()
        }

        if (sorted.isEmpty()) {
            tvSubtitle.text = "در حال دریافت اطلاعات کیفیت شبکه..."
        } else {
            if (sorted.size == 1) {
                tvSubtitle.text = "این شبکه فقط با یک کیفیت پخش می‌شود"
            }
            sorted.forEach { opt ->
                addMenuActionButton(
                    container = container,
                    text = opt.label,
                    isSelected = (manualQualityLabel != null && opt.isSelected)
                ) {
                    manualQualityLabel = opt.shortLabel
                    exo.trackSelectionParameters = exo.trackSelectionParameters
                        .buildUpon()
                        .setOverrideForType(TrackSelectionOverride(opt.group.mediaTrackGroup, opt.trackIndex))
                        .build()
                    if (exo.isCurrentMediaItemLive) {
                        exo.seekToDefaultPosition()
                    }
                    updateQualityButtonLabel()
                    dialog.dismiss()
                }
            }
        }

        dialog.show()
    }

    // --- Codec & Technical Stream Info Sheet ---
    private fun showCodecInfoSheet() {
        val exo = player ?: return
        val channel = channels[currentIndex]
        val vFmt = exo.videoFormat
        val aFmt = exo.audioFormat

        val dialog = BottomSheetDialog(this)
        val view = LayoutInflater.from(this).inflate(R.layout.dialog_codec_info, null)
        view.layoutDirection = View.LAYOUT_DIRECTION_RTL
        dialog.setContentView(view)

        val tvTitle = view.findViewById<TextView>(R.id.tvCodecTitle)
        val rowsContainer = view.findViewById<LinearLayout>(R.id.codecRowsContainer)
        val btnClose = view.findViewById<MaterialButton>(R.id.btnCloseCodec)

        tvTitle.text = "اطلاعات فنی و کدک — ${channel.name}"

        val resolution = if (vFmt != null && vFmt.width > 0 && vFmt.height > 0) {
            "${vFmt.width} × ${vFmt.height}"
        } else "نامشخص"

        val videoCodec = buildString {
            append(vFmt?.sampleMimeType ?: "نامشخص")
            if (!vFmt?.codecs.isNullOrBlank()) append(" (${vFmt?.codecs})")
        }

        val fps = if (vFmt != null && vFmt.frameRate > 0f) {
            String.format(Locale.US, "%.2f fps", vFmt.frameRate)
        } else "نامشخص"

        val vBitrate = if (vFmt != null && vFmt.bitrate > 0) {
            if (vFmt.bitrate >= 1_000_000) String.format(Locale.US, "%.2f Mbps", vFmt.bitrate / 1_000_000.0)
            else "${vFmt.bitrate / 1000} Kbps"
        } else "متغیر (HLS)"

        val audioCodec = buildString {
            append(aFmt?.sampleMimeType ?: "نامشخص")
            if (!aFmt?.codecs.isNullOrBlank()) append(" (${aFmt?.codecs})")
        }

        val audioSpec = if (aFmt != null && aFmt.sampleRate > 0) {
            val ch = when (aFmt.channelCount) {
                1 -> "مونو (۱ کانال)"
                2 -> "استریو (۲ کانال)"
                else -> "${aFmt.channelCount} کانال"
            }
            "$ch • ${aFmt.sampleRate} Hz"
        } else "نامشخص"

        val aBitrate = if (aFmt != null && aFmt.bitrate > 0) "${aFmt.bitrate / 1000} Kbps" else "نامشخص"

        val rows = listOf(
            "رزولوشن تصویر" to resolution,
            "کدک ویدیو" to videoCodec,
            "نرخ فریم (FPS)" to fps,
            "بیت‌ریت ویدیو" to vBitrate,
            "کدک صدا" to audioCodec,
            "مشخصات صدا" to audioSpec,
            "بیت‌ریت صدا" to aBitrate,
            "تقویت‌کننده صدا" to "${audioBoostManager.currentPreset.label} — ${audioBoostManager.activeEngineName}",
            "پروتکل پخش" to if (channel.streamUrl.contains(".m3u8", true)) "HLS (M3U8)" else "Direct Stream"
        )

        rows.forEach { (label, value) ->
            val row = layoutInflater.inflate(R.layout.item_codec_row, rowsContainer, false)
            row.findViewById<TextView>(R.id.tvCodecLabel).text = label
            row.findViewById<TextView>(R.id.tvCodecValue).text = value
            rowsContainer.addView(row)
        }

        btnClose.setOnClickListener { dialog.dismiss() }
        dialog.show()
    }

    // --- Clean Audio Boost Button Menu ---
    private fun showAudioBoostSheet() {
        val dialog = BottomSheetDialog(this)
        val view = LayoutInflater.from(this).inflate(R.layout.dialog_button_menu, null)
        view.layoutDirection = View.LAYOUT_DIRECTION_RTL
        dialog.setContentView(view)

        val tvTitle = view.findViewById<TextView>(R.id.tvMenuTitle)
        val tvSubtitle = view.findViewById<TextView>(R.id.tvMenuSubtitle)
        val container = view.findViewById<LinearLayout>(R.id.menuButtonsContainer)

        tvTitle.text = "تقویت واقعی و تمیز صدا"
        tvSubtitle.text = "موتور فعال: ${audioBoostManager.activeEngineName}"

        AudioBoostManager.BoostPreset.entries.forEach { preset ->
            addMenuActionButton(
                container = container,
                text = preset.label,
                isSelected = (audioBoostManager.currentPreset == preset)
            ) {
                audioBoostManager.currentPreset = preset
                updateBoostButtonUi()
                dialog.dismiss()
            }
        }

        dialog.show()
    }

    private fun addMenuActionButton(
        container: LinearLayout,
        text: String,
        isSelected: Boolean,
        onClick: () -> Unit
    ) {
        val btn = layoutInflater.inflate(R.layout.item_menu_option_button, container, false) as MaterialButton
        btn.text = text
        val activeBg = ContextCompat.getColor(this, R.color.accent_primary)
        val activeText = ContextCompat.getColor(this, R.color.bg_dark)
        val idleBg = ContextCompat.getColor(this, R.color.surface_elevated)
        val idleText = ContextCompat.getColor(this, R.color.text_primary)
        val stroke = ContextCompat.getColor(this, if (isSelected) R.color.accent_primary else R.color.divider_subtle)

        btn.backgroundTintList = ColorStateList.valueOf(if (isSelected) activeBg else idleBg)
        btn.setTextColor(if (isSelected) activeText else idleText)
        btn.strokeColor = ColorStateList.valueOf(stroke)
        btn.setOnClickListener { onClick() }
        container.addView(btn)
    }

    // --- EPG ---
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
        binding.epgBanner.visibility = View.VISIBLE
    }

    private fun updateBoostButtonUi() {
        val preset = audioBoostManager.currentPreset
        binding.btnAudioBoost.text = preset.shortBadge
        val color = ContextCompat.getColor(
            this,
            if (preset == AudioBoostManager.BoostPreset.OFF) R.color.text_primary else R.color.boost_active
        )
        binding.btnAudioBoost.setTextColor(color)
        binding.btnAudioBoost.iconTint = ColorStateList.valueOf(color)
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
                    row.findViewById<TextView>(R.id.tvEpgItemTime).text = prog.formattedTimeRange()
                    row.findViewById<TextView>(R.id.tvEpgItemTitle).text = prog.title
                    val isCurrent = prog.isNow(nowMs)
                    row.findViewById<TextView>(R.id.tvEpgItemNowTag).visibility =
                        if (isCurrent) View.VISIBLE else View.GONE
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
            binding.btnCenterRotate.visibility = View.GONE
            binding.sidePlayerDock.visibility = View.GONE
            binding.bottomControlDeck.visibility = View.GONE
        } else {
            setHudVisible(true)
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        val isLandscape = newConfig.orientation == Configuration.ORIENTATION_LANDSCAPE
        updateImmersiveMode(isLandscape)
        updateCenterRotateVisibility()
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

    override fun onStart() {
        super.onStart()
        if (!isVolumeReceiverRegistered) {
            val filter = IntentFilter("android.media.VOLUME_CHANGED_ACTION")
            ContextCompat.registerReceiver(
                this,
                volumeBroadcastReceiver,
                filter,
                ContextCompat.RECEIVER_EXPORTED
            )
            contentResolver.registerContentObserver(
                Settings.System.CONTENT_URI,
                true,
                volumeContentObserver
            )
            isVolumeReceiverRegistered = true
        }
        updateVolumePercentLabel()
    }

    override fun onResume() {
        super.onResume()
        updateVolumePercentLabel()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) {
            val dir = if (keyCode == KeyEvent.KEYCODE_VOLUME_UP) {
                AudioManager.ADJUST_RAISE
            } else {
                AudioManager.ADJUST_LOWER
            }
            audioManager.adjustStreamVolume(AudioManager.STREAM_MUSIC, dir, AudioManager.FLAG_SHOW_UI)
            updateVolumePercentLabel()
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onStop() {
        super.onStop()
        if (isVolumeReceiverRegistered) {
            try { unregisterReceiver(volumeBroadcastReceiver) } catch (_: Exception) {}
            try { contentResolver.unregisterContentObserver(volumeContentObserver) } catch (_: Exception) {}
            isVolumeReceiverRegistered = false
        }
        if (!isInPictureInPictureMode) {
            player?.pause()
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        uiHandler.removeCallbacks(autoHideRunnable)
        epgJob?.cancel()
        if (streamRecorder.isRecording) {
            streamRecorder.stop()
        }
        audioBoostManager.release()
        binding.playerView.player = null
        player?.release()
        player = null
    }

    private fun showQuickToast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }

    private fun toPersianDigits(input: String): String {
        val digits = charArrayOf('۰', '۱', '۲', '۳', '۴', '۵', '۶', '۷', '۸', '۹')
        return buildString(input.length) {
            for (ch in input) {
                if (ch in '0'..'9') append(digits[ch - '0']) else append(ch)
            }
        }
    }

    private fun dpToPx(dp: Int): Int = (dp * resources.displayMetrics.density).toInt()
}
