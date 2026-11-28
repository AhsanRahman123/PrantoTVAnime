package com.ahad.prantotvanime

import android.app.Activity
import android.app.AlertDialog
import android.app.PendingIntent
import android.app.PictureInPictureParams
import android.app.RemoteAction
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.graphics.drawable.Icon
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.Network
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.util.Rational
import android.view.GestureDetector
import android.view.Gravity
import android.view.ScaleGestureDetector
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import java.io.File
import java.util.Locale
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.Executors
import kotlin.concurrent.thread

/**
 * Pranto TV Anime — cartoon/anime-only mobile player.
 *
 * Single activity, all UI built in code (same proven pattern as Pranto TV).
 * Home (continue/recents/category chips/channel list), Favourites, Search and
 * Settings live behind a bottom nav; the player is a full-screen page with a
 * 16:9 video area (fullscreen in landscape), server chips, prev/next and an
 * up-next list. Playback self-heals exactly like Pranto TV: per-channel
 * backup servers with auto-failover, network-loss auto-retry, frozen-stream
 * reload, software-decoder preference with decoder fallback, and a channel
 * list that re-fetches from GitHub on every start (cache -> asset fallback).
 */
class MainActivity : Activity() {

    data class Channel(
        val name: String,
        val group: String,
        val lang: String,
        val logo: String,
        val urls: MutableList<String>
    )

    companion object {
        const val REMOTE_LIST_URL =
            "https://raw.githubusercontent.com/AhsanRahman123/PrantoTVAnime/main/channels.m3u"
        val CATEGORY_ORDER = listOf("Anime", "Cartoon", "Kids", "Animated Movies")
        val ORANGE = Color.parseColor("#FF7A00")
        val ORANGE_DARK = Color.parseColor("#E65100")
        val ORANGE_SOFT = Color.parseColor("#FFF1E0")
        val BG = Color.parseColor("#FAFAFA")
        val INK = Color.parseColor("#212121")
        val MUTED = Color.parseColor("#757575")
        val LINE = Color.parseColor("#E8E8E8")
        const val ALL = "All"
        const val ACTION_PIP_CONTROL = "com.ahad.prantotvanime.PIP_CONTROL"
    }

    private var channels = mutableListOf<Channel>()
    private val prefs by lazy { getSharedPreferences("anime", Context.MODE_PRIVATE) }
    private var favourites: MutableSet<String> = mutableSetOf()
    private var recents: MutableList<String> = mutableListOf()

    private var player: ExoPlayer? = null
    private lateinit var playerView: PlayerView
    private var currentIndex = -1
    private var currentUrlIdx = 0
    private var userPaused = false
    private var playerVisible = false

    private val handler = Handler(Looper.getMainLooper())

    // watchdog state (same scheme as Pranto TV)
    private var loadStartedAt = 0L
    private var firstFrameDone = false
    private var lastPosition = -1L
    private var lastPositionAt = 0L
    private var stallReloads = 0
    private var networkDown = false

    // ---------- views ----------
    private lateinit var root: FrameLayout
    private lateinit var homeRoot: LinearLayout
    private lateinit var pageBox: FrameLayout
    private lateinit var pageHome: ScrollView
    private lateinit var pageFav: ScrollView
    private lateinit var pageSearch: LinearLayout
    private lateinit var pageSettings: ScrollView
    private lateinit var homeListBox: LinearLayout
    private lateinit var continueBox: LinearLayout
    private lateinit var recentsBox: LinearLayout
    private lateinit var chipsRow: LinearLayout
    private lateinit var favListBox: LinearLayout
    private lateinit var searchInput: EditText
    private lateinit var searchListBox: LinearLayout
    private lateinit var settingsBox: LinearLayout
    private lateinit var nowPlayingBar: LinearLayout
    private lateinit var nowPlayingName: TextView
    private lateinit var nowPlayingBtn: Button
    private var navButtons = mutableListOf<TextView>()
    private var currentPage = 0
    private var homeFilter = ALL

    private lateinit var playerRoot: LinearLayout
    private lateinit var playerHeader: LinearLayout
    private lateinit var playerTitle: TextView
    private lateinit var playerFavBtn: TextView
    private lateinit var playerBox: FrameLayout
    private lateinit var playerMeta: TextView
    private lateinit var serverRow: LinearLayout
    private lateinit var playPauseBtn: Button
    private lateinit var statsView: TextView
    private lateinit var playerInfo: LinearLayout
    private lateinit var upNextTitleView: TextView
    private lateinit var upNextScroll: ScrollView
    private var isFullscreen = false

    // ---------- MX-style control overlay (v1.2) ----------
    private lateinit var controlOverlay: FrameLayout
    private lateinit var ovTitle: TextView
    private lateinit var ovMeta: TextView
    private lateinit var goLiveBtn: TextView
    private lateinit var qualityBtn: View
    private lateinit var audioBtn: View
    private lateinit var ccBtn: View
    private lateinit var gestureIndicator: TextView
    private lateinit var unlockBtn: TextView
    private var controlsVisible = false
    private var controlsLocked = false
    private var aspectMode = 0 // 0 = Fit, 1 = Stretch, 2 = Crop-fill

    // gesture state (volume / brightness swipes on the video)
    private var gestureMode = 0 // 0 = none, 1 = volume, 2 = brightness
    private var gestureStartVol = 0
    private var gestureStartBright = 0.5f
    private val audioManager by lazy { getSystemService(Context.AUDIO_SERVICE) as AudioManager }

    // ---------- Picture-in-Picture (v1.2) ----------
    private var inPip = false
    private var wasInPip = false
    private var backgroundPlay = false

    // ---------- In-app mini player (v1.3) ----------
    // videoStage holds the PlayerView + control overlay + unlock chip and
    // is the ONLY piece that moves: playerBox on the player page, the mini
    // window while browsing. The player and its stream never move.
    private lateinit var videoStage: FrameLayout
    private lateinit var miniWindow: LinearLayout
    private lateinit var miniStageHolder: FrameLayout
    private lateinit var miniName: TextView
    private lateinit var miniPlayBtn: TextView
    private var miniMode = false
    private var pipFromMini = false
    private var miniDownX = 0f
    private var miniDownY = 0f
    private var miniStartTx = 0f
    private var miniStartTy = 0f
    private var miniMoved = false
    private var miniDownAt = 0L
    // v1.3.1: pinch-to-resize + free placement (no snap-to-corner). The
    // scale detector is by lazy for the same reason as videoGestureDetector
    // (the v1.2.1 launch crash): no framework-context machinery may run
    // during class initialisation. It is only ever fed touches in mini
    // mode — in full-player mode the surface routes to the volume /
    // brightness detector instead, so the two never fight.
    private val miniScaleDetector by lazy {
        ScaleGestureDetector(this,
            object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
                override fun onScaleBegin(detector: ScaleGestureDetector): Boolean {
                    miniPinching = true
                    return true
                }
                override fun onScale(detector: ScaleGestureDetector): Boolean {
                    resizeMiniByFactor(detector.scaleFactor.toDouble())
                    return true
                }
                override fun onScaleEnd(detector: ScaleGestureDetector) {
                    saveMiniPlacement()
                }
            })
    }
    private var miniPinching = false     // a two-finger pinch is in progress
    private var miniGestureSpent = false // a pinch happened: rest of this touch stream is inert
    private var miniMultiTouch = false   // a second finger joined this touch stream
    private var miniWinWidth = 0         // session-persisted window width px (0 = default size)
    private var miniTx = 0f              // session-persisted translation
    private var miniTy = 0f
    private var miniPlaced = false       // custom size/position chosen this session
    private var miniPendingOpen: Runnable? = null // delayed tap-to-open (double-tap window)
    private var miniSecondTap = false

    // ---------- Fullscreen channel browser (v1.4) ----------
    // A bottom-sheet channel browser inside landscape fullscreen, opened
    // from the Channels button in the control overlay's top bar. The
    // panel is a child of videoStage (above the control overlay); the
    // video keeps playing behind/above it — opening, browsing and
    // closing never touch the player.
    private lateinit var channelsBtn: View
    private lateinit var channelPanel: FrameLayout
    private lateinit var panelChipsRow: LinearLayout
    private lateinit var panelRail: HorizontalScrollView
    private lateinit var panelRailBox: LinearLayout
    private var channelPanelOpen = false
    private var panelFilter = ALL
    private lateinit var upNextBox: LinearLayout
    private lateinit var spinner: ProgressBar
    private lateinit var msgView: TextView

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.statusBarColor = ORANGE_DARK

        favourites = (prefs.getStringSet("favs", emptySet()) ?: emptySet()).toMutableSet()
        recents = (prefs.getString("recents", "") ?: "")
            .split("\n").filter { it.isNotBlank() }.toMutableList()

        channels = loadBestLocalList()
        buildUi()
        buildPlayer()
        registerPipReceiver()
        registerNetworkWatch()
        startWatchdog()
        fetchRemoteList(manual = false)

        // resume card target: last watched channel, if it still exists
        val lastName = prefs.getString("lastName", null)
        if (lastName != null) {
            val i = channels.indexOfFirst { it.name == lastName }
            if (i >= 0) currentIndex = i
        }
        refreshHome()
    }

    // ---------- Player setup ----------

    // Cheap hardware video decoders corrupt some streams (green picture,
    // glitch bands) and choke on interlaced feeds. Default (Pranto TV's
    // proven fix): prefer software decoders, decoder fallback on. The user
    // can flip this in Settings; the choice persists.
    private fun softwarePreferred() = prefs.getString("decoder", "sw") != "hw"

    private fun isSoftwareDecoder(name: String): Boolean {
        val n = name.lowercase()
        return n.startsWith("omx.google.") || n.startsWith("c2.android.") ||
            n.contains("software") || n.contains(".sw.") || n.endsWith(".sw")
    }

    private fun buildRenderersFactory(): DefaultRenderersFactory {
        if (!softwarePreferred()) {
            return DefaultRenderersFactory(this).setEnableDecoderFallback(true)
        }
        val selector = object : MediaCodecSelector {
            override fun getDecoderInfos(
                mimeType: String,
                requiresSecureDecoder: Boolean,
                requiresTunnelingDecoder: Boolean
            ): List<MediaCodecInfo> {
                val infos = MediaCodecSelector.DEFAULT.getDecoderInfos(
                    mimeType, requiresSecureDecoder, requiresTunnelingDecoder)
                if (!MimeTypes.isVideo(mimeType)) return infos
                if (infos.none { isSoftwareDecoder(it.name) }) return infos
                return infos.sortedWith(
                    compareBy { if (isSoftwareDecoder(it.name)) 0 else 1 })
            }
        }
        return DefaultRenderersFactory(this)
            .setEnableDecoderFallback(true)
            .setMediaCodecSelector(selector)
    }

    private fun buildPlayer() {
        player?.release()
        player = ExoPlayer.Builder(this, buildRenderersFactory()).build().also { p ->
            playerView.player = p
            p.addListener(object : Player.Listener {
                override fun onPlayerError(error: PlaybackException) {
                    if (playerVisible || currentIndex >= 0) onStreamFailed()
                }
                override fun onRenderedFirstFrame() {
                    firstFrameDone = true
                    stallReloads = 0
                    hideMessage()
                    spinner.visibility = View.GONE
                    updateStats()
                }
                override fun onPlaybackStateChanged(state: Int) {
                    if (state == Player.STATE_READY) {
                        firstFrameDone = true
                        spinner.visibility = View.GONE
                        updateStats()
                    } else if (state == Player.STATE_BUFFERING && !userPaused) {
                        spinner.visibility = View.VISIBLE
                    }
                }
                override fun onVideoSizeChanged(videoSize: VideoSize) {
                    updateStats()
                }
                override fun onIsPlayingChanged(isPlaying: Boolean) {
                    playPauseBtn.text = if (isPlaying) "⏸" else "▶"
                    nowPlayingBtn.text = if (isPlaying) "⏸" else "▶"
                    if (::miniPlayBtn.isInitialized) {
                        miniPlayBtn.text = if (isPlaying) "⏸" else "▶"
                    }
                    updateLiveUi()
                    if (inPip) refreshPipParams()
                }
                override fun onTracksChanged(tracks: Tracks) {
                    refreshTrackButtons()
                }
            })
        }
    }

    // ---------- tiny in-house logo loader (memory + disk cache) ----------

    private inner class LogoLoader {
        private val mem = object : LinkedHashMap<String, Bitmap>(64, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Bitmap>) =
                size > 80
        }
        private val pool = Executors.newFixedThreadPool(3)
        private val diskDir: File by lazy { File(cacheDir, "logos").apply { mkdirs() } }

        fun clearDisk() {
            thread { try { diskDir.listFiles()?.forEach { it.delete() } } catch (e: Exception) { } }
            synchronized(mem) { mem.clear() }
        }

        private fun diskFile(url: String): File {
            val md = MessageDigest.getInstance("MD5").digest(url.toByteArray())
            val hex = md.joinToString("") { "%02x".format(it) }
            return File(diskDir, hex)
        }

        fun load(url: String, target: ImageView, fallback: TextView) {
            if (url.isBlank()) {
                target.visibility = View.GONE
                fallback.visibility = View.VISIBLE
                return
            }
            target.tag = url
            synchronized(mem) { mem[url] }?.let { bmp ->
                fallback.visibility = View.GONE
                target.visibility = View.VISIBLE
                target.setImageBitmap(bmp)
                return
            }
            target.visibility = View.GONE
            fallback.visibility = View.VISIBLE
            pool.execute {
                var bmp: Bitmap? = null
                try {
                    val f = diskFile(url)
                    if (f.exists() && f.length() > 0) {
                        bmp = BitmapFactory.decodeFile(f.absolutePath)
                    }
                    if (bmp == null) {
                        val conn = URL(url).openConnection() as HttpURLConnection
                        conn.connectTimeout = 8000
                        conn.readTimeout = 8000
                        conn.setRequestProperty("User-Agent", "Mozilla/5.0")
                        val bytes = conn.inputStream.use { it.readBytes() }
                        val opts = BitmapFactory.Options().apply { inSampleSize = 2 }
                        bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
                        if (bmp != null) {
                            try { f.writeBytes(bytes) } catch (e: Exception) { }
                        }
                    }
                } catch (e: Exception) { bmp = null }
                val done = bmp
                if (done != null) synchronized(mem) { mem[url] = done }
                runOnUiThread {
                    if (target.tag == url && done != null) {
                        fallback.visibility = View.GONE
                        target.visibility = View.VISIBLE
                        target.setImageBitmap(done)
                    }
                }
            }
        }
    }

    private val logoLoader = LogoLoader()

    // ---------- UI construction ----------

    private fun roundedBg(color: Int, radiusDp: Int, strokeColor: Int? = null): GradientDrawable {
        return GradientDrawable().apply {
            setColor(color)
            cornerRadius = dp(radiusDp).toFloat()
            if (strokeColor != null) setStroke(dp(1), strokeColor)
        }
    }

    private fun label(
        text: String, size: Float, color: Int, bold: Boolean = false,
        gravity: Int = Gravity.START or Gravity.CENTER_VERTICAL
    ): TextView {
        return TextView(this).apply {
            this.text = text
            textSize = size
            setTextColor(color)
            this.gravity = gravity
            if (bold) typeface = Typeface.DEFAULT_BOLD
            setPadding(0, 0, 0, 0)
        }
    }

    private fun buildUi() {
        root = FrameLayout(this).apply { setBackgroundColor(BG) }

        // ===== home scaffold: top bar / pages / now-playing / bottom nav =====
        homeRoot = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(BG)
        }

        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(ORANGE)
            setPadding(dp(16), dp(12), dp(8), dp(12))
        }
        topBar.addView(label("Pranto TV Anime", 21f, Color.WHITE, bold = true),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val searchBtn = label("🔍", 20f, Color.WHITE, gravity = Gravity.CENTER).apply {
            isClickable = true
            setOnClickListener { showPage(2) }
        }
        topBar.addView(searchBtn, LinearLayout.LayoutParams(dp(44), dp(44)))
        val settingsBtn = label("⚙", 21f, Color.WHITE, gravity = Gravity.CENTER).apply {
            isClickable = true
            setOnClickListener { showPage(3) }
        }
        topBar.addView(settingsBtn, LinearLayout.LayoutParams(dp(44), dp(44)))
        homeRoot.addView(topBar)

        pageBox = FrameLayout(this)
        homeRoot.addView(pageBox, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        // --- Home page ---
        pageHome = ScrollView(this)
        val homeCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(16))
        }
        continueBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        homeCol.addView(continueBox)
        recentsBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        homeCol.addView(recentsBox)
        val chipsScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            setPadding(0, dp(6), 0, dp(8))
        }
        chipsRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        chipsScroll.addView(chipsRow)
        homeCol.addView(chipsScroll)
        homeListBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        homeCol.addView(homeListBox)
        pageHome.addView(homeCol)
        pageBox.addView(pageHome)

        // --- Favourites page ---
        pageFav = ScrollView(this).apply { visibility = View.GONE }
        favListBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(16))
        }
        pageFav.addView(favListBox)
        pageBox.addView(pageFav)

        // --- Search page ---
        pageSearch = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(dp(14), dp(12), dp(14), 0)
        }
        searchInput = EditText(this).apply {
            hint = "Search channels…"
            textSize = 17f
            setSingleLine(true)
            background = roundedBg(Color.WHITE, 10, LINE)
            setPadding(dp(14), dp(10), dp(14), dp(10))
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: Editable?) { refreshSearch() }
            })
        }
        pageSearch.addView(searchInput, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        val searchScroll = ScrollView(this)
        searchListBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(10), 0, dp(16))
        }
        searchScroll.addView(searchListBox)
        pageSearch.addView(searchScroll, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        pageBox.addView(pageSearch)

        // --- Settings page ---
        pageSettings = ScrollView(this).apply { visibility = View.GONE }
        settingsBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(16))
        }
        pageSettings.addView(settingsBox)
        pageBox.addView(pageSettings)

        // --- Now playing bar (appears after the first play) ---
        nowPlayingBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.WHITE)
            setPadding(dp(14), dp(8), dp(8), dp(8))
            visibility = View.GONE
            elevation = dp(4).toFloat()
            isClickable = true
            setOnClickListener { if (currentIndex >= 0) openPlayer(currentIndex, keepPlaying = true) }
        }
        nowPlayingName = label("", 15f, INK, bold = true)
        nowPlayingBar.addView(nowPlayingName,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        nowPlayingBtn = Button(this).apply {
            text = "⏸"
            textSize = 17f
            setOnClickListener { togglePause() }
        }
        nowPlayingBar.addView(nowPlayingBtn, LinearLayout.LayoutParams(dp(52), dp(44)))
        homeRoot.addView(nowPlayingBar)

        // --- Bottom nav ---
        val nav = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(Color.WHITE)
            setPadding(dp(4), dp(6), dp(4), dp(6))
            elevation = dp(6).toFloat()
        }
        val navItems = listOf("🏠  Home", "★  Favourites", "🔍  Search", "⚙  Settings")
        navButtons.clear()
        for ((i, t) in navItems.withIndex()) {
            val b = label(t, 14f, MUTED, bold = true, gravity = Gravity.CENTER).apply {
                isClickable = true
                setPadding(dp(4), dp(10), dp(4), dp(10))
                setOnClickListener { showPage(i) }
            }
            navButtons.add(b)
            nav.addView(b, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }
        homeRoot.addView(nav)
        root.addView(homeRoot)

        buildPlayerUi()
        buildSettings()

        // spinner + message overlays (shared)
        spinner = ProgressBar(this).apply { visibility = View.GONE }
        root.addView(spinner, FrameLayout.LayoutParams(dp(90), dp(90)).apply {
            gravity = Gravity.CENTER
        })
        msgView = label("", 17f, Color.WHITE, bold = true, gravity = Gravity.CENTER).apply {
            setBackgroundColor(Color.parseColor("#CC212121"))
            setPadding(dp(22), dp(14), dp(22), dp(14))
            visibility = View.GONE
        }
        root.addView(msgView, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { gravity = Gravity.CENTER })

        setContentView(root)
        showPage(0)
    }

    private fun buildPlayerUi() {
        playerRoot = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(BG)
            visibility = View.GONE
        }
        playerHeader = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(ORANGE)
            setPadding(dp(6), dp(8), dp(10), dp(8))
        }
        val backBtn = label("←", 24f, Color.WHITE, gravity = Gravity.CENTER).apply {
            isClickable = true
            setOnClickListener { closePlayer() }
        }
        playerHeader.addView(backBtn, LinearLayout.LayoutParams(dp(46), dp(44)))
        playerTitle = label("", 18f, Color.WHITE, bold = true)
        playerHeader.addView(playerTitle,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        playerFavBtn = label("☆", 26f, Color.WHITE, gravity = Gravity.CENTER).apply {
            isClickable = true
            setOnClickListener {
                val ch = channels.getOrNull(currentIndex) ?: return@setOnClickListener
                toggleFavourite(ch)
                updatePlayerHeader()
            }
        }
        playerHeader.addView(playerFavBtn, LinearLayout.LayoutParams(dp(46), dp(44)))
        playerRoot.addView(playerHeader)

        playerBox = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        // The video stage (PlayerView + control overlay + unlock chip) is
        // the one piece that moves: playerBox on the player page, the mini
        // window while browsing (v1.3). The PlayerView is inflated from
        // res/layout/player_view.xml with a TextureView surface — a
        // TextureView survives reparenting without the surface teardown /
        // black flash a SurfaceView suffers, and ExoPlayer re-attaches to
        // the moved surface without re-preparing the stream, so playback
        // continues with no reload and no rebuffer when the stage moves.
        videoStage = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        playerView = LayoutInflater.from(this)
            .inflate(R.layout.player_view, videoStage, false) as PlayerView
        playerView.useController = false
        // MX-style surface input: tap toggles the control overlay,
        // vertical swipes adjust volume (right half) / brightness (left).
        // In mini mode the same surface feeds the mini window's drag/tap
        // handling instead.
        playerView.setOnTouchListener { _, ev ->
            if (miniMode) {
                handleMiniTouch(ev)
            } else if (!inPip) {
                if (ev.action == MotionEvent.ACTION_UP ||
                    ev.action == MotionEvent.ACTION_CANCEL) endGesture()
                videoGestureDetector.onTouchEvent(ev)
            }
            true
        }
        videoStage.addView(playerView, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        buildControlOverlay()
        videoStage.addView(controlOverlay, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        unlockBtn = label("🔓  Tap to unlock", 14f, Color.WHITE, bold = true,
            gravity = Gravity.CENTER).apply {
            background = roundedBg(0xAA000000.toInt(), 18)
            setPadding(dp(16), dp(10), dp(16), dp(10))
            visibility = View.GONE
            isClickable = true
            setOnClickListener { unlockControls() }
        }
        videoStage.addView(unlockBtn, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.START
            leftMargin = dp(14); bottomMargin = dp(14)
        })
        // v1.4: the fullscreen channel browser panel — topmost child of
        // the stage, hidden until the Channels button opens it.
        buildChannelPanel()
        videoStage.addView(channelPanel, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        playerBox.addView(videoStage, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        playerRoot.addView(playerBox)
        buildMiniPlayer()

        val info = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.WHITE)
            setPadding(dp(16), dp(12), dp(16), dp(12))
        }
        playerMeta = label("", 14f, MUTED)
        info.addView(playerMeta)
        serverRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(10), 0, 0)
        }
        info.addView(serverRow)
        // Transport controls live in the video overlay now (v1.2) — the area
        // below the video keeps only meta, server chips and the stats line.
        statsView = label("", 12.5f, MUTED, gravity = Gravity.CENTER)
        statsView.setPadding(0, dp(8), 0, 0)
        info.addView(statsView)
        playerInfo = info
        playerRoot.addView(info)

        val upNextTitle = label("Up next — same category", 15f, INK, bold = true)
        upNextTitle.setPadding(dp(16), dp(14), dp(16), dp(6))
        upNextTitleView = upNextTitle
        playerRoot.addView(upNextTitle)
        val upScroll = ScrollView(this)
        upNextScroll = upScroll
        upNextBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), 0, dp(14), dp(16))
        }
        upScroll.addView(upNextBox)
        playerRoot.addView(upScroll, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        root.addView(playerRoot)
        layoutPlayerForOrientation()
    }

    // ---------- In-app mini player (v1.3) ----------
    //
    // Leaving the player page with Back used to leave only an audio bar
    // (♪ name + pause). Now the video itself comes along: the video stage
    // moves into this small floating window over the browsing UI, YouTube
    // style — same player, same stream, nothing reloaded. The window has
    // the channel name, play/pause and a ✕ that stops playback entirely;
    // tapping the window returns to the full player page; it can be
    // dragged anywhere. Since v1.3.1 it behaves like system PiP: a
    // two-finger pinch resizes it, a drag leaves it exactly where it is
    // dropped (no snap), and its size + spot are remembered for the
    // session. System PiP (Home) still takes over from either state.

    private fun buildMiniPlayer() {
        miniWindow = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedBg(Color.BLACK, 12)
            elevation = dp(10).toFloat()
            visibility = View.GONE
            setOnTouchListener { _, ev -> handleMiniTouch(ev); true }
        }
        miniStageHolder = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        miniWindow.addView(miniStageHolder, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.parseColor("#212121"))
            setPadding(dp(10), 0, dp(2), 0)
        }
        miniName = label("", 13.5f, Color.WHITE, bold = true).apply {
            setSingleLine(true)
            ellipsize = TextUtils.TruncateAt.END
        }
        bar.addView(miniName, LinearLayout.LayoutParams(
            0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        miniPlayBtn = label("⏸", 19f, Color.WHITE, gravity = Gravity.CENTER).apply {
            isClickable = true
            setOnClickListener { togglePause() }
        }
        bar.addView(miniPlayBtn, LinearLayout.LayoutParams(dp(42), dp(40)))
        val closeBtn = label("✕", 17f, Color.WHITE, gravity = Gravity.CENTER).apply {
            isClickable = true
            setOnClickListener { stopPlaybackCompletely() }
        }
        bar.addView(closeBtn, LinearLayout.LayoutParams(dp(42), dp(40)))
        miniWindow.addView(bar, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(40)))
        root.addView(miniWindow)
    }

    private fun moveStageTo(parent: ViewGroup) {
        // Reparenting the stage never touches the player or its media
        // item — playback continues; only the render surface moves.
        // Fail-safe: a failure here leaves the stage where it was.
        try {
            (videoStage.parent as? ViewGroup)?.removeView(videoStage)
            parent.addView(videoStage, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        } catch (t: Throwable) { }
    }

    private fun showMiniPlayer() {
        val ch = channels.getOrNull(currentIndex) ?: return
        try {
            miniMode = true
            miniName.text = ch.name
            miniPlayBtn.text = if (userPaused) "▶" else "⏸"
            hideControlsNow()
            if (::unlockBtn.isInitialized) unlockBtn.visibility = View.GONE
            moveStageTo(miniStageHolder)
            // Default size: a little over half the screen wide; 16:9
            // video + the bar. If he resized / moved the window earlier
            // in this session, restore that size and spot (v1.3.1).
            val screenW = if (root.width > 0) root.width
                else resources.displayMetrics.widthPixels
            val winW = if (miniWinWidth > 0)
                miniWinWidth.coerceIn(miniMinWidth(screenW), miniMaxWidth(screenW))
            else (screenW * 0.55f).toInt().coerceIn(dp(190), dp(340))
            val winH = winW * 9 / 16 + dp(40)
            miniWindow.layoutParams = FrameLayout.LayoutParams(winW, winH).apply {
                gravity = Gravity.BOTTOM or Gravity.END
                rightMargin = dp(12)
                bottomMargin = dp(72)
            }
            if (miniPlaced) {
                val b = miniTranslationBounds(winW, winH)
                miniWindow.translationX = miniTx.coerceIn(b[0], b[1])
                miniWindow.translationY = miniTy.coerceIn(b[2], b[3])
            } else {
                miniWindow.translationX = 0f
                miniWindow.translationY = 0f
            }
            miniWindow.visibility = View.VISIBLE
        } catch (t: Throwable) { }
        // The mini window replaces the audio now-playing bar.
        updateNowPlayingBar()
    }

    private fun exitMiniPlayer() {
        try {
            cancelPendingMiniOpen()
            miniMode = false
            if (::miniWindow.isInitialized) miniWindow.visibility = View.GONE
            moveStageTo(playerBox)
        } catch (t: Throwable) { }
    }

    private fun stopPlaybackCompletely() {
        cancelPendingMiniOpen()
        try {
            player?.stop()
            player?.clearMediaItems()
        } catch (t: Throwable) { }
        currentIndex = -1
        userPaused = false
        if (::spinner.isInitialized) spinner.visibility = View.GONE
        hideMessage()
        if (miniMode) {
            miniMode = false
            miniWindow.visibility = View.GONE
            moveStageTo(playerBox) // park the stage in the hidden player page
        }
        updateNowPlayingBar()
    }

    private fun handleMiniTouch(ev: MotionEvent) {
        // One handler for the whole window: the PlayerView forwards its
        // touches here in mini mode, and the window's own listener covers
        // the frame/bar. Gestures (v1.3.1, system-PiP style):
        //   one-finger drag   -> move; the window STAYS where dropped
        //   two-finger pinch  -> resize live, 16:9 kept
        //   tap               -> reopen the full player
        //   double-tap        -> toggle default <-> large size
        // The scale detector sees every event first; once a second
        // finger joins, the single-finger logic stands down for the rest
        // of that touch stream, so a pinch can never fire a tap or leave
        // the remaining finger dragging the window by itself.
        try {
            miniScaleDetector.onTouchEvent(ev)
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    miniWindow.animate().cancel()
                    // A fresh touch inside the double-tap window cancels
                    // the pending open; if it ends as a clean tap it is
                    // the second half of a double-tap.
                    miniSecondTap = miniPendingOpen != null
                    cancelPendingMiniOpen()
                    miniDownX = ev.rawX
                    miniDownY = ev.rawY
                    miniStartTx = miniWindow.translationX
                    miniStartTy = miniWindow.translationY
                    miniMoved = false
                    miniMultiTouch = false
                    miniGestureSpent = false
                    miniDownAt = System.currentTimeMillis()
                }
                MotionEvent.ACTION_POINTER_DOWN -> {
                    miniMultiTouch = true
                    miniMoved = true // a pinch is never a tap or a drag
                }
                MotionEvent.ACTION_MOVE -> {
                    if (miniPinching || miniGestureSpent || miniMultiTouch) return
                    val dx = ev.rawX - miniDownX
                    val dy = ev.rawY - miniDownY
                    if (!miniMoved &&
                        Math.hypot(dx.toDouble(), dy.toDouble()) > dp(10)) miniMoved = true
                    if (miniMoved) {
                        val b = miniTranslationBounds(miniWindow.width, miniWindow.height)
                        miniWindow.translationX = (miniStartTx + dx).coerceIn(b[0], b[1])
                        miniWindow.translationY = (miniStartTy + dy).coerceIn(b[2], b[3])
                    }
                }
                MotionEvent.ACTION_POINTER_UP -> {
                    // One finger of a pinch lifted: the stream is spent —
                    // the remaining finger must not start dragging.
                    if (miniPinching || miniMultiTouch) miniGestureSpent = true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    val wasTap = !miniMoved && !miniMultiTouch && !miniGestureSpent &&
                        System.currentTimeMillis() - miniDownAt < 500
                    if (miniMoved && !miniMultiTouch) saveMiniPlacement()
                    miniPinching = false
                    miniGestureSpent = false
                    miniMultiTouch = false
                    if (wasTap) {
                        if (miniSecondTap) toggleMiniSize()
                        else scheduleMiniOpen()
                    }
                    miniSecondTap = false
                }
            }
        } catch (t: Throwable) { }
    }

    // Tap-to-open is posted with a short delay so a double-tap can
    // cancel it and toggle the size instead (220 ms — inside the usual
    // double-tap window, short enough to feel instant).
    private fun scheduleMiniOpen() {
        if (currentIndex < 0) return
        cancelPendingMiniOpen()
        val r = Runnable {
            miniPendingOpen = null
            if (miniMode && currentIndex >= 0) {
                openPlayer(currentIndex, keepPlaying = true)
            }
        }
        miniPendingOpen = r
        handler.postDelayed(r, 220)
    }

    private fun cancelPendingMiniOpen() {
        miniPendingOpen?.let { handler.removeCallbacks(it) }
        miniPendingOpen = null
    }

    private fun miniMinWidth(screenW: Int) = (screenW * 0.40f).toInt()
    private fun miniMaxWidth(screenW: Int) = (screenW * 0.92f).toInt()

    private fun resizeMiniByFactor(factor: Double) {
        val lpW = miniWindow.layoutParams?.width ?: 0
        val cur = if (lpW > 0) lpW else miniWindow.width
        if (cur <= 0) return
        setMiniWidth((cur * factor).toInt())
    }

    // Resize keeping 16:9 (height follows width) and the window's centre
    // where it is; the result is clamped fully inside the root. The
    // TextureView video scales with its container — no player contact.
    private fun setMiniWidth(newWidth: Int) {
        try {
            val rw = root.width
            val rh = root.height
            if (rw == 0 || rh == 0) return
            val lp = miniWindow.layoutParams as? FrameLayout.LayoutParams ?: return
            val oldW = if (lp.width > 0) lp.width else miniWindow.width
            val oldH = if (lp.height > 0) lp.height else miniWindow.height
            if (oldW == 0 || oldH == 0) return
            val w = newWidth.coerceIn(miniMinWidth(rw), miniMaxWidth(rw))
            if (w == oldW) return
            val h = w * 9 / 16 + dp(40)
            val centreX = (rw - dp(12) - oldW) + miniWindow.translationX + oldW / 2f
            val centreY = (rh - dp(72) - oldH) + miniWindow.translationY + oldH / 2f
            lp.width = w
            lp.height = h
            miniWindow.layoutParams = lp
            val b = miniTranslationBounds(w, h)
            miniWindow.translationX =
                (centreX - w / 2f - (rw - dp(12) - w)).coerceIn(b[0], b[1])
            miniWindow.translationY =
                (centreY - h / 2f - (rh - dp(72) - h)).coerceIn(b[2], b[3])
        } catch (t: Throwable) { }
    }

    private fun toggleMiniSize() {
        try {
            val rw = root.width
            if (rw == 0) return
            val defaultW = (rw * 0.55f).toInt().coerceIn(dp(190), dp(340))
            val largeW = miniMaxWidth(rw)
            val cur = if (miniWindow.width > 0) miniWindow.width
                else miniWindow.layoutParams?.width ?: 0
            setMiniWidth(if (cur < (defaultW + largeW) / 2) largeW else defaultW)
            saveMiniPlacement()
        } catch (t: Throwable) { }
    }

    // Session memory: the last size + spot he chose, restored when the
    // mini player is reopened in the same session (v1.3.1).
    private fun saveMiniPlacement() {
        try {
            val w = miniWindow.layoutParams?.width ?: 0
            if (w > 0) miniWinWidth = w
            miniTx = miniWindow.translationX
            miniTy = miniWindow.translationY
            miniPlaced = true
        } catch (t: Throwable) { }
    }

    // Translation range that keeps the whole window inside the root with
    // a small margin on every side. Free placement (v1.3.1): the window
    // may float over any content — including the bottom nav area, like a
    // system PiP overlay — and stays grabbable there because it is the
    // topmost child of the root; the root itself starts below the status
    // bar, so the window can never slide under it. Translations are
    // relative to the window's laid-out base position (bottom-right,
    // 12dp / 72dp margins).
    private fun miniTranslationBounds(w: Int, h: Int): FloatArray {
        val rw = root.width
        val rh = root.height
        if (w == 0 || h == 0 || rw == 0 || rh == 0) return floatArrayOf(0f, 0f, 0f, 0f)
        val baseLeft = rw - dp(12) - w
        val baseTop = rh - dp(72) - h
        return floatArrayOf(
            (dp(8) - baseLeft).toFloat(),
            (rw - dp(8) - w - baseLeft).toFloat(),
            (dp(8) - baseTop).toFloat(),
            (rh - dp(8) - h - baseTop).toFloat())
    }

    // After a rotation the root's bounds changed: keep his size and
    // spot, just pulled back inside the new bounds.
    private fun clampMiniIntoBounds() {
        try {
            val rw = root.width
            if (rw == 0 || root.height == 0 || miniWindow.width == 0) return
            val w = miniWindow.width.coerceIn(miniMinWidth(rw), miniMaxWidth(rw))
            if (w != miniWindow.width) setMiniWidth(w)
            val b = miniTranslationBounds(miniWindow.width, miniWindow.height)
            miniWindow.translationX = miniWindow.translationX.coerceIn(b[0], b[1])
            miniWindow.translationY = miniWindow.translationY.coerceIn(b[2], b[3])
            saveMiniPlacement()
        } catch (t: Throwable) { }
    }

    private fun layoutPlayerForOrientation() {
        val landscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        val full = isFullscreen || landscape
        // v1.4: the Channels entry point exists only in the fullscreen
        // layout (the portrait page already has its up-next list), and
        // leaving fullscreen closes the channel browser panel.
        if (::channelsBtn.isInitialized) {
            channelsBtn.visibility = if (full) View.VISIBLE else View.GONE
        }
        if (!full) hideChannelPanel()
        if (full) {
            playerHeader.visibility = View.GONE
            if (::playerInfo.isInitialized) playerInfo.visibility = View.GONE
            if (::upNextTitleView.isInitialized) upNextTitleView.visibility = View.GONE
            if (::upNextScroll.isInitialized) upNextScroll.visibility = View.GONE
            val lp = playerBox.layoutParams as LinearLayout.LayoutParams
            lp.height = 0
            lp.weight = 1f
            playerBox.layoutParams = lp
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = (View.SYSTEM_UI_FLAG_FULLSCREEN
                or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                or View.SYSTEM_UI_FLAG_LAYOUT_STABLE)
        } else {
            playerHeader.visibility = View.VISIBLE
            if (::playerInfo.isInitialized) playerInfo.visibility = View.VISIBLE
            if (::upNextTitleView.isInitialized) upNextTitleView.visibility = View.VISIBLE
            if (::upNextScroll.isInitialized) upNextScroll.visibility = View.VISIBLE
            val w = resources.displayMetrics.widthPixels
            val lp = playerBox.layoutParams as LinearLayout.LayoutParams
            lp.height = w * 9 / 16
            lp.weight = 0f
            playerBox.layoutParams = lp
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LAYOUT_STABLE
        }
    }

    private fun toggleFullscreen() {
        val landscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        if (isFullscreen || landscape) exitFullscreen() else enterFullscreen()
    }

    private fun enterFullscreen() {
        isFullscreen = true
        // Force rotation even when the phone's auto-rotate is off — this was
        // the reported bug: rotating the phone alone did nothing for him.
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
        layoutPlayerForOrientation()
    }

    private fun exitFullscreen() {
        isFullscreen = false
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        layoutPlayerForOrientation()
        // Unlock back to sensor after the portrait turn has happened, so
        // natural rotation works again on the next turn.
        handler.postDelayed({
            if (!isFullscreen) requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR
        }, 700)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (playerVisible) layoutPlayerForOrientation()
        if (miniMode) {
            // Rotation changes the root's bounds — keep his size and
            // spot, re-clamped into the new bounds once the new layout
            // has settled (v1.3.1; v1.3 re-docked to the default spot).
            try { miniWindow.post { clampMiniIntoBounds() } } catch (t: Throwable) { }
        }
    }

    // ---------- MX-style control overlay (v1.2) ----------
    //
    // One control surface for both portrait half-screen and landscape
    // fullscreen: tap the video to show/hide it, auto-hide after ~3.5 s
    // while playing. Top bar (title, LIVE badge, overflow), centre
    // transport (prev / play-pause / next), bottom row (Quality, Audio,
    // Subs, Aspect, Rotate, PiP, Fullscreen), Go-LIVE pill when behind the
    // live edge, and MX's signature gestures: right-half vertical swipe =
    // volume, left-half vertical swipe = brightness. No seek bar and no
    // speed control — these are live streams; pause + Go LIVE covers it.

    private val hideControlsRunnable = Runnable {
        if (!userPaused && !controlsLocked && !inPip && !channelPanelOpen) {
            if (::controlOverlay.isInitialized) controlOverlay.visibility = View.GONE
            controlsVisible = false
        }
    }

    private val hideIndicatorRunnable = Runnable {
        if (::gestureIndicator.isInitialized) gestureIndicator.visibility = View.GONE
    }

    private val unlockHideRunnable = Runnable {
        if (controlsLocked && ::unlockBtn.isInitialized) unlockBtn.visibility = View.GONE
    }

    private val liveCheckRunnable = object : Runnable {
        override fun run() {
            if (playerVisible) {
                updateLiveUi()
                handler.postDelayed(this, 2000)
            }
        }
    }

    private fun showControls() {
        if (controlsLocked || inPip) return
        controlOverlay.visibility = View.VISIBLE
        controlsVisible = true
        updateLiveUi()
        refreshTrackButtons()
        pokeControls()
    }

    private fun hideControlsNow() {
        handler.removeCallbacks(hideControlsRunnable)
        if (::controlOverlay.isInitialized) controlOverlay.visibility = View.GONE
        controlsVisible = false
    }

    private fun pokeControls() {
        handler.removeCallbacks(hideControlsRunnable)
        if (controlsVisible && !userPaused && !controlsLocked) {
            handler.postDelayed(hideControlsRunnable, 3500)
        }
    }

    private fun toggleControlsVisibility() {
        if (controlsLocked) { showUnlockChip(); return }
        if (controlsVisible) hideControlsNow() else showControls()
    }

    // Created lazily on first touch — NOT eagerly. An eager property
    // initializer runs in <init>, before the framework attaches the
    // activity's base context, and GestureDetector's constructor resolves
    // ViewConfiguration from that context: on Android 12 that reaches
    // Activity.getSystemService, which throws IllegalStateException
    // ("System services not available to Activities before onCreate()").
    // That was the v1.2 launch crash (v1.2.1 fix). By first touch the
    // activity is fully created, so lazy creation is always safe.
    private val videoGestureDetector by lazy {
        GestureDetector(this,
        object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent): Boolean {
                gestureStartVol = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
                val attr = window.attributes.screenBrightness
                gestureStartBright = if (attr >= 0f) attr else {
                    try {
                        Settings.System.getInt(
                            contentResolver, Settings.System.SCREEN_BRIGHTNESS, 128) / 255f
                    } catch (e2: Exception) { 0.5f }
                }
                return true
            }

            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                toggleControlsVisibility()
                return true
            }

            override fun onScroll(
                e1: MotionEvent?, e2: MotionEvent, distanceX: Float, distanceY: Float
            ): Boolean {
                if (controlsLocked || inPip || e1 == null) return false
                val w = playerBox.width
                val h = playerBox.height
                if (w == 0 || h == 0) return false
                val totalDy = e1.y - e2.y
                val totalDx = e2.x - e1.x
                if (gestureMode == 0) {
                    if (Math.abs(totalDy) < dp(24) ||
                        Math.abs(totalDy) < Math.abs(totalDx) * 1.2f) return false
                    gestureMode = if (e1.x < w / 2) 2 else 1
                }
                val fraction = totalDy / h.toFloat()
                if (gestureMode == 1) {
                    val max = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
                    val target = (gestureStartVol + fraction * max).toInt().coerceIn(0, max)
                    try {
                        audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, target, 0)
                    } catch (e: Exception) { }
                    showGestureIndicator("🔊  ${if (max > 0) target * 100 / max else 0}%")
                } else {
                    val target = (gestureStartBright + fraction).coerceIn(0.01f, 1f)
                    val lp = window.attributes
                    lp.screenBrightness = target
                    window.attributes = lp
                    showGestureIndicator("☀  ${(target * 100).toInt()}%")
                }
                return true
            }
        })
    }

    private fun showGestureIndicator(text: String) {
        gestureIndicator.text = text
        gestureIndicator.visibility = View.VISIBLE
        handler.removeCallbacks(hideIndicatorRunnable)
    }

    private fun endGesture() {
        if (gestureMode != 0) {
            gestureMode = 0
            handler.removeCallbacks(hideIndicatorRunnable)
            handler.postDelayed(hideIndicatorRunnable, 450)
        }
    }

    private fun circleBtn(glyph: String, textSize: Float, onClick: () -> Unit): Button {
        return Button(this).apply {
            text = glyph
            this.textSize = textSize
            setTextColor(Color.WHITE)
            setPadding(0, 0, 0, 0)
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(0x66000000)
                setStroke(dp(1), 0x99FFFFFF.toInt())
            }
            isClickable = true
            setOnClickListener { onClick(); pokeControls() }
        }
    }

    private fun overlayIconBtn(glyph: String, text: String, onClick: () -> Unit): LinearLayout {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(4), dp(7), dp(4), dp(7))
            isClickable = true
            setOnClickListener { onClick(); pokeControls() }
        }
        box.addView(label(glyph, 18f, Color.WHITE, bold = true, gravity = Gravity.CENTER))
        box.addView(label(text, 10f, Color.WHITE, gravity = Gravity.CENTER))
        return box
    }

    private fun buildControlOverlay() {
        controlOverlay = FrameLayout(this).apply {
            visibility = View.GONE
            // Empty-area touches feed the same gesture handling as the video
            // surface; buttons inside consume their own taps first.
            setOnTouchListener { _, ev ->
                if (!inPip) {
                    if (ev.action == MotionEvent.ACTION_UP ||
                        ev.action == MotionEvent.ACTION_CANCEL) endGesture()
                    videoGestureDetector.onTouchEvent(ev)
                }
                false
            }
        }

        // --- top bar: back, title + meta, LIVE badge, overflow ---
        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(0x66000000)
            setPadding(dp(4), dp(6), dp(4), dp(6))
        }
        val back = label("‹", 30f, Color.WHITE, gravity = Gravity.CENTER).apply {
            isClickable = true
            setOnClickListener {
                if (isFullscreen || resources.configuration.orientation ==
                    Configuration.ORIENTATION_LANDSCAPE) exitFullscreen() else closePlayer()
            }
        }
        topBar.addView(back, LinearLayout.LayoutParams(dp(44), dp(44)))
        val titles = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        ovTitle = label("", 16f, Color.WHITE, bold = true)
        titles.addView(ovTitle)
        ovMeta = label("", 12f, Color.parseColor("#DDDDDD"))
        titles.addView(ovMeta)
        topBar.addView(titles, LinearLayout.LayoutParams(
            0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val liveBadge = label("● LIVE", 11f, Color.WHITE, bold = true,
            gravity = Gravity.CENTER).apply {
            background = roundedBg(Color.parseColor("#D32F2F"), 6)
            setPadding(dp(8), dp(4), dp(8), dp(4))
        }
        topBar.addView(liveBadge, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { rightMargin = dp(6) })
        // v1.4: Channels button — opens the fullscreen channel browser
        // (buildChannelPanel). It sits beside the overflow in the top
        // bar; layoutPlayerForOrientation only shows it in the
        // fullscreen layout, because the portrait player page already
        // has its up-next list.
        val channelsPill = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            background = roundedBg(0x33FFFFFF, 16)
            setPadding(dp(12), dp(7), dp(12), dp(7))
            isClickable = true
            setOnClickListener { showChannelPanel() }
        }
        channelsPill.addView(label("▦", 15f, Color.WHITE, bold = true,
            gravity = Gravity.CENTER))
        val channelsLbl = label("Channels", 13f, Color.WHITE, bold = true,
            gravity = Gravity.CENTER)
        channelsLbl.setPadding(dp(6), 0, 0, 0)
        channelsPill.addView(channelsLbl)
        channelsBtn = channelsPill
        topBar.addView(channelsPill, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { rightMargin = dp(4) })
        val overflow = label("⋮", 24f, Color.WHITE, gravity = Gravity.CENTER).apply {
            isClickable = true
            setOnClickListener { showOverflowMenu(it) }
        }
        topBar.addView(overflow, LinearLayout.LayoutParams(dp(44), dp(44)))
        controlOverlay.addView(topBar, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { gravity = Gravity.TOP })

        // --- Go LIVE pill (appears when behind the live edge) ---
        goLiveBtn = label("⏩  Go LIVE", 13f, Color.WHITE, bold = true,
            gravity = Gravity.CENTER).apply {
            background = roundedBg(ORANGE, 16)
            setPadding(dp(14), dp(8), dp(14), dp(8))
            visibility = View.GONE
            isClickable = true
            setOnClickListener { jumpToLive() }
        }
        controlOverlay.addView(goLiveBtn, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply {
            gravity = Gravity.TOP or Gravity.END
            topMargin = dp(64); rightMargin = dp(12)
        })

        // --- centre transport: prev / play-pause / next ---
        val centre = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        val prev = circleBtn("⏮", 20f) { zap(-1) }
        centre.addView(prev, LinearLayout.LayoutParams(dp(56), dp(56)))
        playPauseBtn = circleBtn("⏸", 27f) { togglePause() }
        centre.addView(playPauseBtn, LinearLayout.LayoutParams(dp(74), dp(74)).apply {
            leftMargin = dp(22); rightMargin = dp(22)
        })
        val next = circleBtn("⏭", 20f) { zap(1) }
        centre.addView(next, LinearLayout.LayoutParams(dp(56), dp(56)))
        controlOverlay.addView(centre, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { gravity = Gravity.CENTER })

        // --- gesture indicator (volume / brightness) ---
        gestureIndicator = label("", 17f, Color.WHITE, bold = true,
            gravity = Gravity.CENTER).apply {
            background = roundedBg(0xAA000000.toInt(), 12)
            setPadding(dp(18), dp(10), dp(18), dp(10))
            visibility = View.GONE
        }
        controlOverlay.addView(gestureIndicator, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            topMargin = dp(64)
        })

        // --- bottom control row ---
        val bottom = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setBackgroundColor(0x66000000)
            setPadding(dp(2), dp(2), dp(2), dp(2))
        }
        val cell = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        qualityBtn = overlayIconBtn("HD", "Quality") { showQualityMenu() }
        bottom.addView(qualityBtn, cell)
        audioBtn = overlayIconBtn("♪", "Audio") { showAudioMenu() }
        bottom.addView(audioBtn, LinearLayout.LayoutParams(
            0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        ccBtn = overlayIconBtn("CC", "Subs") { showSubtitleMenu() }
        bottom.addView(ccBtn, LinearLayout.LayoutParams(
            0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        bottom.addView(overlayIconBtn("▭", "Aspect") { cycleAspect() },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        bottom.addView(overlayIconBtn("⟳", "Rotate") { rotatePlayer() },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        bottom.addView(overlayIconBtn("⧉", "PiP") {
            if (!enterPip()) toast("Picture-in-Picture isn't available on this device")
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        bottom.addView(overlayIconBtn("⛶", "Full") { toggleFullscreen() },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        controlOverlay.addView(bottom, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { gravity = Gravity.BOTTOM })
    }

    // ---------- Fullscreen channel browser (v1.4) ----------
    //
    // In landscape fullscreen there was no way to browse channels without
    // leaving fullscreen — the up-next list lives on the portrait page.
    // The Channels button in the overlay's top bar opens this panel: a
    // bottom sheet over the still-playing video (the sheet takes the
    // lower portion, the video stays visible above it) with the same
    // category chips as Home and a horizontal rail of channel cards
    // (logo + letter fallback via the same LogoLoader as the home rows,
    // name, language chip). Tapping a card switches playback to that
    // channel immediately, staying in fullscreen, and closes the panel;
    // Back, a tap on the dimmed area above the sheet, or the sheet's ✕
    // closes it without switching. Opening and browsing never touch the
    // player. Fail-safe like everything since v1.2.1: every entry point
    // is try/catch-wrapped — a panel failure can never crash playback.

    private fun buildChannelPanel() {
        channelPanel = FrameLayout(this).apply {
            visibility = View.GONE
            // light dim only — the playing video stays clearly visible
            // above the sheet; a tap here (outside the sheet) closes.
            setBackgroundColor(0x30000000)
            isClickable = true
            setOnClickListener { hideChannelPanel() }
        }
        val sheet = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(0xF21F1F1F.toInt())
                cornerRadii = floatArrayOf(
                    dp(16).toFloat(), dp(16).toFloat(),
                    dp(16).toFloat(), dp(16).toFloat(),
                    0f, 0f, 0f, 0f)
            }
            setPadding(dp(14), dp(10), dp(14), dp(12))
            // consume taps on the sheet itself so they don't fall
            // through to the backdrop's close handler
            isClickable = true
        }
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(label("Channels", 16f, Color.WHITE, bold = true),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val closeX = label("✕", 18f, Color.WHITE, gravity = Gravity.CENTER).apply {
            isClickable = true
            setOnClickListener { hideChannelPanel() }
        }
        header.addView(closeX, LinearLayout.LayoutParams(dp(40), dp(36)))
        sheet.addView(header)

        val chipsScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            setPadding(0, dp(8), 0, dp(2))
        }
        panelChipsRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        chipsScroll.addView(panelChipsRow)
        sheet.addView(chipsScroll)

        panelRail = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
        }
        panelRailBox = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(8), 0, dp(2))
        }
        panelRail.addView(panelRailBox)
        sheet.addView(panelRail)
        channelPanel.addView(sheet, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { gravity = Gravity.BOTTOM })
    }

    private fun showChannelPanel() {
        try {
            val landscape = resources.configuration.orientation ==
                Configuration.ORIENTATION_LANDSCAPE
            if (!playerVisible || miniMode || inPip || controlsLocked) return
            if (!isFullscreen && !landscape) return // fullscreen only
            // Open on the playing channel's category so its card — with
            // the Playing highlight — is the first thing he sees.
            panelFilter = channels.getOrNull(currentIndex)?.group ?: ALL
            refreshChannelPanel()
            channelPanel.visibility = View.VISIBLE
            channelPanelOpen = true
            // keep the control overlay up while he browses (the hide
            // runnable also stands down while the panel is open)
            showControls()
            handler.removeCallbacks(hideControlsRunnable)
        } catch (t: Throwable) { }
    }

    private fun hideChannelPanel() {
        try {
            if (::channelPanel.isInitialized) channelPanel.visibility = View.GONE
            if (channelPanelOpen) {
                channelPanelOpen = false
                pokeControls()
            }
        } catch (t: Throwable) { }
    }

    private fun refreshChannelPanel() {
        try {
            // category chips — same set and order as Home
            panelChipsRow.removeAllViews()
            val cats = mutableListOf(ALL)
            for (c in CATEGORY_ORDER) if (channels.any { it.group == c }) cats.add(c)
            if (panelFilter != ALL && panelFilter !in cats) panelFilter = ALL
            for (c in cats) {
                val selected = panelFilter == c
                val chip = label(c, 13.5f, Color.WHITE, bold = true,
                    gravity = Gravity.CENTER).apply {
                    background = if (selected) roundedBg(ORANGE, 16)
                        else roundedBg(0x33FFFFFF, 16, 0x66FFFFFF)
                    setPadding(dp(13), dp(7), dp(13), dp(7))
                    isClickable = true
                    setOnClickListener { panelFilter = c; refreshChannelPanel() }
                }
                panelChipsRow.addView(chip, LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { rightMargin = dp(8) })
            }
            // channel cards rail. The channels list is already in
            // category order (then A-Z), so "All" reads like Home.
            panelRailBox.removeAllViews()
            val shown = if (panelFilter == ALL) channels
                else channels.filter { it.group == panelFilter }
            var playingCard: View? = null
            for (ch in shown) {
                val card = channelCard(ch)
                if (channels.indexOf(ch) == currentIndex) playingCard = card
                panelRailBox.addView(card, LinearLayout.LayoutParams(
                    dp(108), ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { rightMargin = dp(10) })
            }
            if (shown.isEmpty()) {
                panelRailBox.addView(label("No channels here yet.", 14f,
                    Color.parseColor("#BBBBBB")))
            }
            // bring the playing channel's card into view
            val pc = playingCard
            if (pc != null) {
                panelRail.post {
                    try {
                        panelRail.scrollTo((pc.left - dp(14)).coerceAtLeast(0), 0)
                    } catch (t: Throwable) { }
                }
            } else {
                panelRail.post {
                    try { panelRail.scrollTo(0, 0) } catch (t: Throwable) { }
                }
            }
        } catch (t: Throwable) { }
    }

    private fun channelCard(ch: Channel): View {
        val playing = channels.indexOf(ch) == currentIndex
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            background = if (playing) roundedBg(0xFF2E2E2E.toInt(), 12, ORANGE)
                else roundedBg(0xFF2E2E2E.toInt(), 12, 0x55FFFFFF)
            setPadding(dp(8), dp(10), dp(8), dp(8))
            isClickable = true
            setOnClickListener {
                val idx = channels.indexOf(ch)
                hideChannelPanel()
                // tapping the playing channel's card just closes the
                // panel — the stream is never restarted
                if (idx >= 0 && idx != currentIndex) playChannel(idx, 0)
                pokeControls()
            }
        }
        // logo tile with the orange letter fallback — same content and
        // the same loader as the home list rows
        val tile = FrameLayout(this)
        val letter = label(
            ch.name.trim().firstOrNull()?.uppercase() ?: "?", 22f, Color.WHITE,
            bold = true, gravity = Gravity.CENTER
        ).apply { background = roundedBg(ORANGE, 9) }
        tile.addView(letter, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        val img = ImageView(this).apply { scaleType = ImageView.ScaleType.FIT_CENTER }
        tile.addView(img, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        card.addView(tile, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(56)))
        logoLoader.load(ch.logo, img, letter)

        val name = label(ch.name, 13f, Color.WHITE, bold = true,
            gravity = Gravity.CENTER).apply {
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        }
        card.addView(name, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(7) })

        if (ch.lang.isNotBlank()) {
            card.addView(langTag(ch.lang), LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(5) })
        }
        val state = label(if (playing) "▶ Playing" else " ", 11f, ORANGE,
            bold = true, gravity = Gravity.CENTER)
        card.addView(state, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(5) })
        return card
    }

    // ---------- live-edge handling ----------

    private fun behindLiveMs(): Long {
        val p = player ?: return 0
        return try {
            if (!p.isCurrentMediaItemLive) return 0
            val dur = p.duration
            if (dur == C.TIME_UNSET) return 0
            (dur - p.currentPosition).coerceAtLeast(0)
        } catch (e: Exception) { 0 }
    }

    private fun updateLiveUi() {
        if (!::goLiveBtn.isInitialized) return
        goLiveBtn.visibility =
            if (playerVisible && behindLiveMs() > 10000) View.VISIBLE else View.GONE
    }

    private fun jumpToLive() {
        val p = player ?: return
        userPaused = false
        try { p.seekToDefaultPosition() } catch (e: Exception) { }
        p.playWhenReady = true
        spinner.visibility = View.VISIBLE
        updateLiveUi()
        pokeControls()
    }

    // ---------- track pickers (Quality / Audio / Subtitles) ----------

    private data class TrackOption(val label: String, val group: Tracks.Group, val index: Int)

    private fun trackOptions(type: Int): List<TrackOption> {
        val p = player ?: return emptyList()
        val out = mutableListOf<TrackOption>()
        try {
            for (g in p.currentTracks.groups) {
                if (g.type != type) continue
                for (i in 0 until g.length) {
                    if (!g.isTrackSupported(i)) continue
                    val f = g.getTrackFormat(i)
                    val lbl = when (type) {
                        C.TRACK_TYPE_VIDEO -> videoTrackLabel(f)
                        C.TRACK_TYPE_AUDIO -> audioTrackLabel(f, out.size)
                        else -> textTrackLabel(f, out.size)
                    }
                    out.add(TrackOption(lbl, g, i))
                }
            }
        } catch (e: Exception) { }
        return out
    }

    private fun videoTrackLabel(f: Format): String {
        val res = when {
            f.height >= 2000 -> "4K"
            f.height > 0 -> "${f.height}p"
            f.width > 0 -> "${f.width}×${f.height}"
            else -> "Video"
        }
        val kbps = if (f.averageBitrate > 0)
            "  •  ${Math.round(f.averageBitrate / 1000.0)} kbps" else ""
        return res + kbps
    }

    private fun languageName(code: String?): String {
        if (code.isNullOrBlank()) return ""
        return try {
            val name = Locale(code).getDisplayLanguage(Locale.ENGLISH)
            if (name.isBlank() || name.equals(code, ignoreCase = true)) code
            else "$name ($code)"
        } catch (e: Exception) { code }
    }

    private fun audioTrackLabel(f: Format, n: Int): String {
        val base = f.label ?: languageName(f.language)
        return if (base.isNotBlank()) base else "Audio ${n + 1}"
    }

    private fun textTrackLabel(f: Format, n: Int): String {
        val base = f.label ?: languageName(f.language)
        return if (base.isNotBlank()) base else "Subtitle ${n + 1}"
    }

    private fun applyTrackOverride(type: Int, opt: TrackOption?) {
        val p = player ?: return
        try {
            val b = p.trackSelectionParameters.buildUpon()
            b.clearOverridesOfType(type)
            if (type == C.TRACK_TYPE_TEXT) {
                b.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, opt == null)
            }
            if (opt != null) {
                b.setOverrideForType(TrackSelectionOverride(opt.group.mediaTrackGroup, opt.index))
            }
            p.trackSelectionParameters = b.build()
        } catch (e: Exception) { }
    }

    private fun refreshTrackButtons() {
        // Fail-safe (v1.2.1): called from the player's onTracksChanged,
        // which can fire at any time — a failure here just leaves the
        // previous button visibility in place.
        try {
            if (!::qualityBtn.isInitialized) return
            qualityBtn.visibility =
                if (trackOptions(C.TRACK_TYPE_VIDEO).isNotEmpty()) View.VISIBLE else View.GONE
            audioBtn.visibility =
                if (trackOptions(C.TRACK_TYPE_AUDIO).size > 1) View.VISIBLE else View.GONE
            ccBtn.visibility =
                if (trackOptions(C.TRACK_TYPE_TEXT).isNotEmpty()) View.VISIBLE else View.GONE
        } catch (t: Throwable) { }
    }

    private fun showQualityMenu() {
        val opts = trackOptions(C.TRACK_TYPE_VIDEO)
        if (opts.isEmpty()) { toast("No quality options in this stream"); return }
        val p = player ?: return
        val hasOverride = p.trackSelectionParameters.overrides.values.any {
            it.mediaTrackGroup.type == C.TRACK_TYPE_VIDEO
        }
        val labels = mutableListOf("Auto (recommended)")
        opts.forEach { labels.add(it.label) }
        var checked = 0
        if (hasOverride) {
            val sel = opts.indexOfFirst { it.group.isTrackSelected(it.index) }
            if (sel >= 0) checked = sel + 1
        }
        AlertDialog.Builder(this)
            .setTitle("Quality")
            .setSingleChoiceItems(labels.toTypedArray(), checked) { d, which ->
                if (which == 0) applyTrackOverride(C.TRACK_TYPE_VIDEO, null)
                else applyTrackOverride(C.TRACK_TYPE_VIDEO, opts[which - 1])
                d.dismiss()
                pokeControls()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showAudioMenu() {
        val opts = trackOptions(C.TRACK_TYPE_AUDIO)
        if (opts.size <= 1) { toast("Only one audio track in this stream"); return }
        val labels = opts.map { it.label }
        val checked = opts.indexOfFirst { it.group.isTrackSelected(it.index) }
            .let { if (it < 0) 0 else it }
        AlertDialog.Builder(this)
            .setTitle("Audio")
            .setSingleChoiceItems(labels.toTypedArray(), checked) { d, which ->
                applyTrackOverride(C.TRACK_TYPE_AUDIO, opts[which])
                d.dismiss()
                pokeControls()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showSubtitleMenu() {
        val opts = trackOptions(C.TRACK_TYPE_TEXT)
        if (opts.isEmpty()) { toast("No subtitles in this stream"); return }
        val p = player ?: return
        val textOff = p.trackSelectionParameters.disabledTrackTypes.contains(C.TRACK_TYPE_TEXT)
        val labels = mutableListOf("Off")
        opts.forEach { labels.add(it.label) }
        var checked = 0
        if (!textOff) {
            val sel = opts.indexOfFirst { it.group.isTrackSelected(it.index) }
            if (sel >= 0) checked = sel + 1
        }
        AlertDialog.Builder(this)
            .setTitle("Subtitles")
            .setSingleChoiceItems(labels.toTypedArray(), checked) { d, which ->
                if (which == 0) applyTrackOverride(C.TRACK_TYPE_TEXT, null)
                else applyTrackOverride(C.TRACK_TYPE_TEXT, opts[which - 1])
                d.dismiss()
                pokeControls()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    // ---------- aspect / rotate / overflow / lock ----------

    private fun cycleAspect() {
        aspectMode = (aspectMode + 1) % 3
        playerView.resizeMode = when (aspectMode) {
            1 -> AspectRatioFrameLayout.RESIZE_MODE_FILL
            2 -> AspectRatioFrameLayout.RESIZE_MODE_ZOOM
            else -> AspectRatioFrameLayout.RESIZE_MODE_FIT
        }
        toast("Aspect: " + when (aspectMode) {
            1 -> "Stretch"
            2 -> "Crop (fill screen)"
            else -> "Fit"
        })
    }

    private fun rotatePlayer() {
        val landscape = resources.configuration.orientation ==
            Configuration.ORIENTATION_LANDSCAPE
        if (landscape) exitFullscreen()
        else requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
    }

    private fun showOverflowMenu(anchor: View) {
        val menu = PopupMenu(this, anchor)
        menu.menu.add(0, 1, 0,
            if (softwarePreferred()) "Decoder: Software — tap for Hardware"
            else "Decoder: Hardware — tap for Software")
        menu.menu.add(0, 2, 0, "Playback info")
        menu.menu.add(0, 3, 0, if (controlsLocked) "Unlock controls" else "Lock controls")
        menu.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                1 -> flipDecoder()
                2 -> showPlaybackInfo()
                3 -> if (controlsLocked) unlockControls() else lockControls()
            }
            pokeControls()
            true
        }
        menu.show()
    }

    private fun showPlaybackInfo() {
        val ch = channels.getOrNull(currentIndex) ?: return
        val p = player ?: return
        val vs = p.videoSize
        val res = if (vs.width > 0 && vs.height > 0) "${vs.width}×${vs.height}" else "…"
        val br = try { p.videoFormat?.averageBitrate ?: -1 } catch (e: Exception) { -1 }
        val brText = when {
            br <= 0 -> "…"
            br >= 1000000 -> String.format(Locale.US, "%.1f Mbps", br / 1000000.0)
            else -> "${br / 1000} kbps"
        }
        val behind = behindLiveMs()
        val liveText = if (behind > 10000)
            "\nBehind live by ~${behind / 1000}s — tap Go LIVE" else "\nAt the live edge"
        AlertDialog.Builder(this)
            .setTitle("Playback info")
            .setMessage(
                "${ch.name}\n${ch.group} • Language: ${ch.lang}\n" +
                    "Server ${currentUrlIdx + 1} of ${ch.urls.size}\n" +
                    "Resolution: $res\nBitrate: $brText\n" +
                    "Decoder: " + (if (softwarePreferred()) "Software (preferred)" else "Hardware") +
                    liveText)
            .setPositiveButton("OK", null)
            .show()
    }

    private fun lockControls() {
        controlsLocked = true
        hideControlsNow()
        showUnlockChip()
        toast("Controls locked")
    }

    private fun unlockControls() {
        controlsLocked = false
        if (::unlockBtn.isInitialized) unlockBtn.visibility = View.GONE
        handler.removeCallbacks(unlockHideRunnable)
        showControls()
    }

    private fun showUnlockChip() {
        if (!::unlockBtn.isInitialized) return
        unlockBtn.visibility = View.VISIBLE
        handler.removeCallbacks(unlockHideRunnable)
        handler.postDelayed(unlockHideRunnable, 2500)
    }

    private fun flipDecoder() {
        prefs.edit().putString("decoder", if (softwarePreferred()) "hw" else "sw").apply()
        buildSettings()
        val idx = currentIndex
        buildPlayer()
        if (idx >= 0) playChannel(idx, currentUrlIdx)
        toast("Decoder preference saved")
    }

    // ---------- Picture-in-Picture (v1.2) ----------

    private val pipReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == ACTION_PIP_CONTROL) {
                togglePause()
                refreshPipParams()
            }
        }
    }

    private fun registerPipReceiver() {
        try {
            val filter = IntentFilter(ACTION_PIP_CONTROL)
            if (Build.VERSION.SDK_INT >= 33) {
                registerReceiver(pipReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                registerReceiver(pipReceiver, filter)
            }
        } catch (t: Throwable) { }
    }

    private fun pipAspectRatio(): Rational {
        try {
            val vs = player?.videoSize
            if (vs != null && vs.width > 0 && vs.height > 0) {
                val r = vs.width.toDouble() / vs.height.toDouble()
                if (r in 0.42..2.39) return Rational(vs.width, vs.height)
            }
        } catch (t: Throwable) { }
        return Rational(16, 9)
    }

    private fun buildPipParams(): PictureInPictureParams? {
        // Fail-safe (v1.2.1): any failure here must read as "PiP
        // unavailable" (callers fall back to background audio), never as
        // a crash. pipAspectRatio() already guards a zero/unknown video
        // size with the 16:9 fallback, so the Rational is always valid.
        return try {
            if (Build.VERSION.SDK_INT < 26) return null
            val playing = player?.playWhenReady == true && !userPaused
            val iconRes = if (playing) android.R.drawable.ic_media_pause
                else android.R.drawable.ic_media_play
            val title = if (playing) "Pause" else "Play"
            val pending = PendingIntent.getBroadcast(
                this, 101,
                Intent(ACTION_PIP_CONTROL).setPackage(packageName),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            val action = RemoteAction(Icon.createWithResource(this, iconRes), title, title, pending)
            PictureInPictureParams.Builder()
                .setAspectRatio(pipAspectRatio())
                .setActions(listOf(action))
                .build()
        } catch (t: Throwable) { null }
    }

    private fun refreshPipParams() {
        if (!inPip || Build.VERSION.SDK_INT < 26) return
        try { buildPipParams()?.let { setPictureInPictureParams(it) } } catch (t: Throwable) { }
    }

    private fun enterPip(): Boolean {
        if (Build.VERSION.SDK_INT < 26 || currentIndex < 0) return false
        return try {
            if (miniMode) {
                // System PiP shows the activity's video surface — bring
                // the stage back to the full player page first so PiP
                // gets the real video, and remember to return to the
                // mini window afterwards (onResume consumes pipFromMini).
                pipFromMini = true
                exitMiniPlayer()
                playerVisible = true
                homeRoot.visibility = View.GONE
                playerRoot.visibility = View.VISIBLE
                layoutPlayerForOrientation()
            }
            val params = buildPipParams() ?: return false
            enterPictureInPictureMode(params)
        } catch (t: Throwable) { false }
    }

    private fun applyPipChrome(inPipMode: Boolean) {
        // Fail-safe (v1.2.1): PiP callbacks arrive from the system,
        // sometimes at odd moments on OEM ROMs — chrome juggling must
        // never be able to crash the app.
        try {
        if (inPipMode) {
            hideControlsNow()
            hideChannelPanel()
            playerHeader.visibility = View.GONE
            if (::playerInfo.isInitialized) playerInfo.visibility = View.GONE
            if (::upNextTitleView.isInitialized) upNextTitleView.visibility = View.GONE
            if (::upNextScroll.isInitialized) upNextScroll.visibility = View.GONE
            if (::unlockBtn.isInitialized) unlockBtn.visibility = View.GONE
            if (::gestureIndicator.isInitialized) gestureIndicator.visibility = View.GONE
            msgView.visibility = View.GONE
            spinner.visibility = View.GONE
            val lp = playerBox.layoutParams as LinearLayout.LayoutParams
            lp.height = 0
            lp.weight = 1f
            playerBox.layoutParams = lp
        } else if (playerVisible) {
            layoutPlayerForOrientation()
        }
        } catch (t: Throwable) { }
    }

    // ---------- shared channel row ----------

    private fun langTag(lang: String): TextView {
        return label(lang, 11f, ORANGE_DARK, bold = true, gravity = Gravity.CENTER).apply {
            background = roundedBg(ORANGE_SOFT, 6)
            setPadding(dp(7), dp(3), dp(7), dp(3))
        }
    }

    private fun channelRow(ch: Channel, showCategory: Boolean): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.WHITE)
            setPadding(dp(10), dp(9), dp(8), dp(9))
            isClickable = true
            setOnClickListener { openPlayer(channels.indexOf(ch), keepPlaying = false) }
        }
        val tile = FrameLayout(this)
        val letter = label(
            ch.name.trim().firstOrNull()?.uppercase() ?: "?", 19f, Color.WHITE,
            bold = true, gravity = Gravity.CENTER
        ).apply { background = roundedBg(ORANGE, 9) }
        tile.addView(letter, FrameLayout.LayoutParams(dp(48), dp(48)))
        val img = ImageView(this).apply { scaleType = ImageView.ScaleType.FIT_CENTER }
        tile.addView(img, FrameLayout.LayoutParams(dp(48), dp(48)))
        row.addView(tile, LinearLayout.LayoutParams(dp(48), dp(48)))
        logoLoader.load(ch.logo, img, letter)

        val texts = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), 0, dp(8), 0)
        }
        texts.addView(label(ch.name, 16f, INK, bold = true))
        val sub = if (showCategory) "${ch.group} • ${ch.urls.size} server(s)" else "${ch.urls.size} server(s)"
        texts.addView(label(sub, 12.5f, MUTED))
        row.addView(texts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        if (ch.lang.isNotBlank()) row.addView(langTag(ch.lang))
        val star = label(if (favourites.contains(ch.name)) "★" else "☆", 23f, ORANGE,
            gravity = Gravity.CENTER).apply {
            isClickable = true
            setOnClickListener {
                toggleFavourite(ch)
                refreshHome(); refreshFavourites(); refreshSearch()
            }
        }
        row.addView(star, LinearLayout.LayoutParams(dp(42), dp(44)))
        row.setOnLongClickListener {
            toggleFavourite(ch)
            refreshHome(); refreshFavourites(); refreshSearch()
            true
        }
        val wrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(row)
            addView(View(this@MainActivity).apply { setBackgroundColor(LINE) },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1)))
        }
        return wrap
    }

    // ---------- pages ----------

    private fun showPage(i: Int) {
        currentPage = i
        pageHome.visibility = if (i == 0) View.VISIBLE else View.GONE
        pageFav.visibility = if (i == 1) View.VISIBLE else View.GONE
        pageSearch.visibility = if (i == 2) View.VISIBLE else View.GONE
        pageSettings.visibility = if (i == 3) View.VISIBLE else View.GONE
        for ((j, b) in navButtons.withIndex()) {
            b.setTextColor(if (j == i) ORANGE_DARK else MUTED)
        }
        when (i) {
            0 -> refreshHome()
            1 -> refreshFavourites()
            2 -> refreshSearch()
        }
    }

    private fun sectionTitle(text: String): TextView {
        val t = label(text, 15f, INK, bold = true)
        t.setPadding(0, dp(14), 0, dp(6))
        return t
    }

    private fun refreshHome() {
        // Continue watching card
        continueBox.removeAllViews()
        val lastName = prefs.getString("lastName", null)
        val lastCh = channels.firstOrNull { it.name == lastName }
        if (lastCh != null) {
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = roundedBg(ORANGE, 12)
                setPadding(dp(16), dp(14), dp(16), dp(14))
                isClickable = true
                setOnClickListener { openPlayer(channels.indexOf(lastCh), keepPlaying = false) }
            }
            card.addView(label("▶  Continue watching", 13f, Color.WHITE, bold = true))
            val nm = label(lastCh.name, 19f, Color.WHITE, bold = true)
            nm.setPadding(0, dp(4), 0, 0)
            card.addView(nm)
            card.addView(label("${lastCh.group} • ${lastCh.lang}", 13f, Color.WHITE))
            continueBox.addView(card)
            continueBox.setPadding(0, 0, 0, dp(4))
        }
        // Recents row
        recentsBox.removeAllViews()
        val recentChs = recents.mapNotNull { n -> channels.firstOrNull { it.name == n } }
            .filter { it.name != lastName }.take(8)
        if (recentChs.isNotEmpty()) {
            recentsBox.addView(sectionTitle("Recently watched"))
            val h = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false }
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            for (ch in recentChs) {
                val chip = label(ch.name, 14f, INK, bold = true, gravity = Gravity.CENTER).apply {
                    background = roundedBg(Color.WHITE, 10, LINE)
                    setPadding(dp(14), dp(10), dp(14), dp(10))
                    isClickable = true
                    setOnClickListener { openPlayer(channels.indexOf(ch), keepPlaying = false) }
                }
                row.addView(chip, LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { rightMargin = dp(8) })
            }
            h.addView(row)
            recentsBox.addView(h)
        }
        // Category chips
        chipsRow.removeAllViews()
        val cats = mutableListOf(ALL)
        for (c in CATEGORY_ORDER) if (channels.any { it.group == c }) cats.add(c)
        for (c in cats) {
            val selected = homeFilter == c
            val chip = label(c, 14f, if (selected) Color.WHITE else ORANGE_DARK,
                bold = true, gravity = Gravity.CENTER).apply {
                background = if (selected) roundedBg(ORANGE, 16) else roundedBg(Color.WHITE, 16, ORANGE)
                setPadding(dp(14), dp(8), dp(14), dp(8))
                isClickable = true
                setOnClickListener { homeFilter = c; refreshHome() }
            }
            chipsRow.addView(chip, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { rightMargin = dp(8) })
        }
        // Channel list
        homeListBox.removeAllViews()
        val shown = if (homeFilter == ALL) channels else channels.filter { it.group == homeFilter }
        if (shown.isEmpty()) {
            homeListBox.addView(label("No channels here yet.", 15f, MUTED))
        } else if (homeFilter == ALL) {
            for (c in CATEGORY_ORDER) {
                val inCat = shown.filter { it.group == c }
                if (inCat.isEmpty()) continue
                homeListBox.addView(sectionTitle("$c (${inCat.size})"))
                for (ch in inCat) homeListBox.addView(channelRow(ch, showCategory = false))
            }
            val others = shown.filter { it.group !in CATEGORY_ORDER }
            for (ch in others) homeListBox.addView(channelRow(ch, showCategory = true))
        } else {
            for (ch in shown) homeListBox.addView(channelRow(ch, showCategory = false))
        }
    }

    private fun refreshFavourites() {
        favListBox.removeAllViews()
        favListBox.addView(sectionTitle("Your favourites"))
        val favs = channels.filter { favourites.contains(it.name) }
        if (favs.isEmpty()) {
            favListBox.addView(label(
                "Nothing here yet.\nTap the ☆ on any channel (or long-press a channel) to add it.",
                15f, MUTED))
        } else {
            for (ch in favs) favListBox.addView(channelRow(ch, showCategory = true))
        }
    }

    private fun refreshSearch() {
        searchListBox.removeAllViews()
        val q = searchInput.text?.toString()?.trim()?.lowercase().orEmpty()
        val hits = if (q.isEmpty()) channels
            else channels.filter { it.name.lowercase().contains(q) }
        if (hits.isEmpty()) {
            searchListBox.addView(label("No channels match \"$q\".", 15f, MUTED))
        } else {
            for (ch in hits) searchListBox.addView(channelRow(ch, showCategory = true))
        }
    }

    private fun settingsRow(title: String, sub: String, action: () -> Unit): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.WHITE)
            setPadding(dp(14), dp(12), dp(14), dp(12))
            isClickable = true
            setOnClickListener { action() }
        }
        row.addView(label(title, 16f, INK, bold = true))
        row.addView(label(sub, 13f, MUTED))
        val wrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(row)
            addView(View(this@MainActivity).apply { setBackgroundColor(LINE) },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1)))
        }
        return wrap
    }

    private fun buildSettings() {
        settingsBox.removeAllViews()
        settingsBox.addView(sectionTitle("Settings"))
        settingsBox.addView(settingsRow(
            "Refresh channel list now",
            "Downloads the newest list from GitHub (the app also does this on every start)"
        ) { fetchRemoteList(manual = true) })
        settingsBox.addView(settingsRow(
            if (softwarePreferred()) "Video decoder: Software (preferred)" else "Video decoder: Hardware",
            "Software fixes green/glitchy pictures on some phones. Tap to switch; playback restarts."
        ) { flipDecoder() })
        settingsBox.addView(settingsRow(
            "Clear image cache",
            "Removes downloaded channel logos; they will download again as needed"
        ) {
            logoLoader.clearDisk()
            toast("Image cache cleared")
        })
        settingsBox.addView(sectionTitle("About"))
        settingsBox.addView(label(
            "Pranto TV Anime v1.4\n" +
                "${channels.size} cartoon & anime channels • " +
                "${channels.sumOf { it.urls.size }} streams\n" +
                "Languages: English, Hindi, Bangla, Urdu + English-subtitled anime.\n" +
                "Channel list updates itself from GitHub — no app update needed for new channels.",
            13.5f, MUTED))
    }

    private fun toast(text: String) {
        Toast.makeText(this, text, Toast.LENGTH_SHORT).show()
    }

    // ---------- favourites / recents ----------

    private fun toggleFavourite(ch: Channel) {
        if (favourites.contains(ch.name)) favourites.remove(ch.name) else favourites.add(ch.name)
        prefs.edit().putStringSet("favs", favourites).apply()
        toast(if (favourites.contains(ch.name)) "★ Added to Favourites" else "Removed from Favourites")
    }

    private fun pushRecent(name: String) {
        recents.remove(name)
        recents.add(0, name)
        while (recents.size > 10) recents.removeAt(recents.size - 1)
        prefs.edit().putString("recents", recents.joinToString("\n")).apply()
    }

    // ---------- player page ----------

    private fun openPlayer(index: Int, keepPlaying: Boolean) {
        if (index < 0 || index >= channels.size) return
        if (miniMode) exitMiniPlayer() // stage returns to the player page
        playerVisible = true
        homeRoot.visibility = View.GONE
        playerRoot.visibility = View.VISIBLE
        layoutPlayerForOrientation()
        showControls()
        handler.removeCallbacks(liveCheckRunnable)
        handler.post(liveCheckRunnable)
        if (!keepPlaying || index != currentIndex) {
            playChannel(index, 0)
        } else {
            updatePlayerHeader()
            updateServerChips()
            updateUpNext()
            updateStats()
        }
    }

    private fun closePlayer() {
        if (isFullscreen) {
            isFullscreen = false
            requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LAYOUT_STABLE
        }
        playerVisible = false
        handler.removeCallbacks(liveCheckRunnable)
        hideControlsNow()
        if (::unlockBtn.isInitialized) unlockBtn.visibility = View.GONE
        playerRoot.visibility = View.GONE
        homeRoot.visibility = View.VISIBLE
        // Back from the player with a channel loaded: the video follows
        // into the floating mini window (v1.3) instead of dropping to
        // the audio-only bar. Paused counts too — the window shows the
        // frozen frame with a ▶ button.
        if (currentIndex >= 0) showMiniPlayer() else updateNowPlayingBar()
        refreshHome()
    }

    override fun onBackPressed() {
        // v1.4: Back closes the channel browser first, without switching
        if (channelPanelOpen) { hideChannelPanel(); return }
        if (playerVisible && (isFullscreen ||
            resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE)) {
            exitFullscreen()
        } else if (playerVisible) closePlayer() else super.onBackPressed()
    }

    private fun updateNowPlayingBar() {
        if (miniMode) {
            // The mini window carries the name + pause button now.
            nowPlayingBar.visibility = View.GONE
            return
        }
        val ch = channels.getOrNull(currentIndex)
        if (ch == null) {
            nowPlayingBar.visibility = View.GONE
            return
        }
        nowPlayingBar.visibility = View.VISIBLE
        nowPlayingName.text = "♪ ${ch.name}  •  ${ch.lang}"
    }

    private fun updatePlayerHeader() {
        val ch = channels.getOrNull(currentIndex) ?: return
        playerTitle.text = ch.name
        playerMeta.text = "${ch.group}  •  Language: ${ch.lang}" +
            if (ch.urls.size > 1) "  •  ${ch.urls.size} servers" else ""
        playerFavBtn.text = if (favourites.contains(ch.name)) "★" else "☆"
        if (::ovTitle.isInitialized) {
            ovTitle.text = ch.name
            ovMeta.text = "${ch.group}  •  ${ch.lang}"
        }
    }

    private fun updateServerChips() {
        serverRow.removeAllViews()
        val ch = channels.getOrNull(currentIndex) ?: return
        if (ch.urls.size <= 1) {
            serverRow.addView(label("Server 1", 13f, MUTED, bold = true))
            return
        }
        serverRow.addView(label("Server:", 13.5f, MUTED, bold = true).apply {
            setPadding(0, 0, dp(8), 0)
        })
        for (i in ch.urls.indices) {
            val active = i == currentUrlIdx
            val chip = label("Server ${i + 1}", 13.5f,
                if (active) Color.WHITE else ORANGE_DARK, bold = true, gravity = Gravity.CENTER).apply {
                background = if (active) roundedBg(ORANGE, 14) else roundedBg(Color.WHITE, 14, ORANGE)
                setPadding(dp(12), dp(7), dp(12), dp(7))
                isClickable = true
                setOnClickListener { if (currentUrlIdx != i) playChannel(currentIndex, i) }
            }
            serverRow.addView(chip, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { rightMargin = dp(8) })
        }
    }

    private fun updateUpNext() {
        upNextBox.removeAllViews()
        val cur = channels.getOrNull(currentIndex) ?: return
        val same = channels.filter { it.group == cur.group && it.name != cur.name }
        if (same.isEmpty()) {
            upNextBox.addView(label("No other channels in this category.", 14f, MUTED))
            return
        }
        for (ch in same) upNextBox.addView(channelRow(ch, showCategory = false))
    }

    private fun updateStats() {
        val ch = channels.getOrNull(currentIndex) ?: return
        val p = player ?: return
        val vs = p.videoSize
        val res = if (vs.width > 0 && vs.height > 0) "${vs.width}×${vs.height}" else "…"
        statsView.text = "Server ${currentUrlIdx + 1} of ${ch.urls.size}  •  $res" +
            if (softwarePreferred()) "  •  Software decoding" else "  •  Hardware decoding"
    }

    // ---------- playback core (ported from Pranto TV) ----------

    private fun playChannel(index: Int, urlIdx: Int) {
        // any channel switch closes the fullscreen channel browser (v1.4)
        hideChannelPanel()
        val ch = channels.getOrNull(index) ?: return
        if (ch.urls.isEmpty()) { advanceAfterFailure(); return }
        currentIndex = index
        currentUrlIdx = urlIdx.coerceIn(0, ch.urls.size - 1)
        userPaused = false
        prefs.edit().putString("lastName", ch.name).apply()
        pushRecent(ch.name)
        loadStartedAt = System.currentTimeMillis()
        firstFrameDone = false
        lastPosition = -1
        spinner.visibility = View.VISIBLE
        val url = ch.urls[currentUrlIdx]
        val item = MediaItem.Builder()
            .setUri(url)
            .apply { if (url.contains("m3u", ignoreCase = true)) setMimeType(MimeTypes.APPLICATION_M3U8) }
            .build()
        player?.apply {
            setMediaItem(item)
            prepare()
            playWhenReady = true
        }
        playPauseBtn.text = "⏸"
        updatePlayerHeader()
        updateServerChips()
        updateUpNext()
        updateStats()
        updateNowPlayingBar()
    }

    private fun zap(delta: Int) {
        if (channels.isEmpty() || currentIndex < 0) return
        // zap stays inside the current channel's category when possible
        val cur = channels[currentIndex]
        val sameCat = channels.withIndex().filter { it.value.group == cur.group }
        val pos = sameCat.indexOfFirst { it.index == currentIndex }
        val target = if (pos >= 0 && sameCat.size > 1) {
            sameCat[(pos + delta + sameCat.size) % sameCat.size].index
        } else {
            (currentIndex + delta + channels.size) % channels.size
        }
        playChannel(target, 0)
    }

    // Pause like YouTube live: freeze now; resume jumps to the live edge.
    private fun togglePause() {
        val p = player ?: return
        if (currentIndex < 0) return
        if (userPaused) {
            userPaused = false
            spinner.visibility = View.VISIBLE
            try { p.seekToDefaultPosition() } catch (e: Exception) { }
            p.playWhenReady = true
        } else {
            userPaused = true
            p.playWhenReady = false
            spinner.visibility = View.GONE
        }
        playPauseBtn.text = if (userPaused) "▶" else "⏸"
        nowPlayingBtn.text = if (userPaused) "▶" else "⏸"
        if (::miniPlayBtn.isInitialized) miniPlayBtn.text = if (userPaused) "▶" else "⏸"
        updateLiveUi()
        refreshPipParams()
        if (playerVisible) {
            // Paused: keep the controls up (and the Go LIVE pill reachable).
            // Resumed: restart the auto-hide countdown.
            if (userPaused) showControls() else pokeControls()
        }
    }

    private fun onStreamFailed() {
        val ch = channels.getOrNull(currentIndex) ?: return
        if (currentUrlIdx + 1 < ch.urls.size) {
            showMessage("Server ${currentUrlIdx + 1} didn't work — trying server ${currentUrlIdx + 2}…", 2200)
            playChannel(currentIndex, currentUrlIdx + 1)
        } else {
            advanceAfterFailure()
        }
    }

    private fun advanceAfterFailure() {
        showMessage("This channel isn't working right now.\nMoving to the next one…", 3000)
        handler.postDelayed({ if (currentIndex >= 0) zap(1) }, 3000)
    }

    private fun startWatchdog() {
        handler.postDelayed(object : Runnable {
            override fun run() {
                try {
                    val p = player
                    if (p != null && currentIndex >= 0 && !networkDown && !userPaused) {
                        val now = System.currentTimeMillis()
                        if (!firstFrameDone && now - loadStartedAt > 12000) {
                            onStreamFailed()
                        } else if (p.playbackState == Player.STATE_READY && p.playWhenReady) {
                            val pos = p.currentPosition
                            if (lastPosition >= 0 && pos == lastPosition && now - lastPositionAt > 25000) {
                                if (stallReloads < 1) {
                                    stallReloads++
                                    playChannel(currentIndex, currentUrlIdx)
                                } else {
                                    stallReloads = 0
                                    onStreamFailed()
                                }
                                lastPosition = -1
                            } else if (pos != lastPosition) {
                                lastPosition = pos
                                lastPositionAt = now
                            }
                        }
                    }
                } catch (e: Exception) { /* watchdog must never crash the app */ }
                handler.postDelayed(this, 5000)
            }
        }, 5000)
    }

    private fun registerNetworkWatch() {
        // registerDefaultNetworkCallback needs API 26+; guard + catch
        // Throwable so old devices never crash at startup over this.
        if (android.os.Build.VERSION.SDK_INT < 26) return
        try {
            val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            cm.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
                override fun onLost(network: Network) {
                    networkDown = true
                    handler.post { showMessage("No internet — retrying automatically…", 0) }
                }
                override fun onAvailable(network: Network) {
                    networkDown = false
                    handler.post {
                        hideMessage()
                        if (currentIndex >= 0) playChannel(currentIndex, currentUrlIdx)
                    }
                }
            })
        } catch (t: Throwable) { /* watchdog still covers retries */ }
    }

    // ---------- messages ----------

    private val msgHide = Runnable { msgView.visibility = View.GONE }
    private fun showMessage(text: String, autoHideMs: Long) {
        msgView.text = text
        msgView.visibility = View.VISIBLE
        handler.removeCallbacks(msgHide)
        if (autoHideMs > 0) handler.postDelayed(msgHide, autoHideMs)
    }
    private fun hideMessage() {
        handler.removeCallbacks(msgHide)
        msgView.visibility = View.GONE
    }

    // ---------- channel list loading ----------

    private fun parseM3u(text: String): MutableList<Channel> {
        val out = mutableListOf<Channel>()
        var name: String? = null
        var group = "Cartoon"
        var lang = "EN"
        var logo = ""
        for (raw in text.lines()) {
            val line = raw.trim()
            if (line.startsWith("#EXTINF")) {
                name = line.substringAfterLast(",", "").trim()
                Regex("""group-title="([^"]*)"""").find(line)?.groupValues?.get(1)
                    ?.let { if (it.isNotBlank()) group = it }
                Regex("""x-lang="([^"]*)"""").find(line)?.groupValues?.get(1)
                    ?.let { if (it.isNotBlank()) lang = it }
                Regex("""tvg-logo="([^"]*)"""").find(line)?.groupValues?.get(1)
                    ?.let { logo = it }
            } else if (line.startsWith("http")) {
                val url = line.split("#")[0].trim()
                val n = name ?: continue
                val last = out.lastOrNull()
                if (last != null && last.name == n && last.group == group) {
                    if (!last.urls.contains(url)) last.urls.add(url)
                } else {
                    out.add(Channel(n, group, lang, logo, mutableListOf(url)))
                }
                name = null
                logo = ""
            }
        }
        // stable order: category order, then A-Z inside the category
        val sorted = out.sortedWith(
            compareBy<Channel> { CATEGORY_ORDER.indexOf(it.group).let { i -> if (i < 0) 99 else i } }
                .thenBy { it.name.lowercase() })
        return sorted.toMutableList()
    }

    private fun loadBestLocalList(): MutableList<Channel> {
        try {
            val f = File(filesDir, "channels.m3u")
            if (f.exists()) {
                val parsed = parseM3u(f.readText())
                if (parsed.size >= 3) return parsed
            }
        } catch (e: Exception) { }
        try {
            val text = assets.open("channels.m3u").bufferedReader().use { it.readText() }
            val parsed = parseM3u(text)
            if (parsed.isNotEmpty()) return parsed
        } catch (e: Exception) { }
        return mutableListOf()
    }

    private fun fetchRemoteList(manual: Boolean) {
        thread {
            try {
                val conn = URL(REMOTE_LIST_URL).openConnection() as HttpURLConnection
                conn.connectTimeout = 12000
                conn.readTimeout = 20000
                conn.setRequestProperty("User-Agent", "Mozilla/5.0")
                val body = conn.inputStream.bufferedReader().use { it.readText() }
                val parsed = parseM3u(body)
                if (parsed.size >= 3) {
                    try { File(filesDir, "channels.m3u").writeText(body) } catch (e: Exception) { }
                    runOnUiThread {
                        val curName = channels.getOrNull(currentIndex)?.name
                        channels = parsed
                        currentIndex = if (curName != null)
                            channels.indexOfFirst { it.name == curName } else currentIndex
                        refreshHome()
                        if (currentPage == 1) refreshFavourites()
                        if (currentPage == 2) refreshSearch()
                        buildSettings()
                        if (playerVisible) {
                            updatePlayerHeader(); updateServerChips(); updateUpNext()
                        }
                        updateNowPlayingBar()
                        if (manual) toast("Channel list updated: ${channels.size} channels")
                    }
                } else if (manual) {
                    runOnUiThread { toast("Update failed — keeping the saved list") }
                }
            } catch (e: Exception) {
                if (manual) runOnUiThread { toast("Update failed — keeping the saved list") }
            }
        }
    }

    override fun onStart() { super.onStart(); if (!userPaused && currentIndex >= 0) player?.play() }

    override fun onResume() {
        super.onResume()
        backgroundPlay = false
        if (wasInPip && !inPip) wasInPip = false // expanded back from PiP
        if (pipFromMini && !inPip) {
            // Returning from a system PiP that was entered from the mini
            // window (or from a PiP entry that failed after the stage was
            // moved back): restore the mini window he left. closePlayer()
            // shows it because a channel is still loaded.
            pipFromMini = false
            if (playerVisible) closePlayer()
        }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        // Leaving via Home with a channel playing: float it as a PiP video
        // window (API 26+). If PiP can't start (old Android, or PiP disabled
        // for the app in system settings), backgroundPlay keeps the audio
        // going instead — playback never just stops. Back-button exits do
        // not come through here, so they keep their old behaviour.
        try {
            if (currentIndex >= 0 && !userPaused && player?.playWhenReady == true) {
                backgroundPlay = true
                if (playerVisible || miniMode) enterPip()
            }
        } catch (t: Throwable) { }
    }

    override fun onPictureInPictureModeChanged(
        isInPictureInPictureMode: Boolean, newConfig: Configuration
    ) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        inPip = isInPictureInPictureMode
        if (isInPictureInPictureMode) wasInPip = true
        applyPipChrome(isInPictureInPictureMode)
    }

    override fun onStop() {
        super.onStop()
        when {
            // The PiP window was closed (X): stop like a normal leave.
            wasInPip -> { wasInPip = false; player?.pause() }
            // Still floating in PiP — never stop playback.
            inPip -> { }
            // Left via Home on purpose: background audio keeps playing.
            backgroundPlay -> { }
            else -> player?.pause()
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        try { unregisterReceiver(pipReceiver) } catch (t: Throwable) { }
        player?.release(); player = null
    }
}
