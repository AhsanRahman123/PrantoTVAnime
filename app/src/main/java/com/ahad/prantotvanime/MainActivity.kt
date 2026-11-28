package com.ahad.prantotvanime

import android.app.Activity
import android.content.Context
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.net.ConnectivityManager
import android.net.Network
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.ui.PlayerView
import java.io.File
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
    private lateinit var fullscreenBtn: Button
    private lateinit var fullscreenOverlayBtn: TextView
    private var isFullscreen = false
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
        playerView = PlayerView(this).apply {
            useController = false
            setBackgroundColor(Color.BLACK)
            setOnClickListener { togglePause() }
        }
        playerBox.addView(playerView, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        fullscreenOverlayBtn = label("⛶", 20f, Color.WHITE, gravity = Gravity.CENTER).apply {
            setBackgroundColor(0x88000000.toInt())
            isClickable = true
            setOnClickListener { toggleFullscreen() }
        }
        playerBox.addView(fullscreenOverlayBtn, FrameLayout.LayoutParams(dp(52), dp(44)).apply {
            gravity = Gravity.BOTTOM or Gravity.END
            rightMargin = dp(10); bottomMargin = dp(10)
        })
        playerRoot.addView(playerBox)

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
        val controls = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, dp(10), 0, 0)
        }
        val prevBtn = Button(this).apply {
            text = "⏮"
            textSize = 19f
            setOnClickListener { zap(-1) }
        }
        controls.addView(prevBtn, LinearLayout.LayoutParams(dp(64), dp(52)))
        playPauseBtn = Button(this).apply {
            text = "⏸"
            textSize = 21f
            setOnClickListener { togglePause() }
        }
        controls.addView(playPauseBtn, LinearLayout.LayoutParams(dp(76), dp(52)).apply {
            leftMargin = dp(10); rightMargin = dp(10)
        })
        val nextBtn = Button(this).apply {
            text = "⏭"
            textSize = 19f
            setOnClickListener { zap(1) }
        }
        controls.addView(nextBtn, LinearLayout.LayoutParams(dp(64), dp(52)))
        fullscreenBtn = Button(this).apply {
            text = "⛶ Full"
            textSize = 15f
            setOnClickListener { toggleFullscreen() }
        }
        controls.addView(fullscreenBtn, LinearLayout.LayoutParams(dp(84), dp(52)).apply {
            leftMargin = dp(10)
        })
        info.addView(controls)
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

    private fun layoutPlayerForOrientation() {
        val landscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        val full = isFullscreen || landscape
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
            if (::fullscreenOverlayBtn.isInitialized) fullscreenOverlayBtn.text = "✕"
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
            if (::fullscreenOverlayBtn.isInitialized) fullscreenOverlayBtn.text = "⛶"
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
        ) {
            prefs.edit().putString("decoder", if (softwarePreferred()) "hw" else "sw").apply()
            buildSettings()
            val idx = currentIndex
            buildPlayer()
            if (idx >= 0) playChannel(idx, currentUrlIdx)
            toast("Decoder preference saved")
        })
        settingsBox.addView(settingsRow(
            "Clear image cache",
            "Removes downloaded channel logos; they will download again as needed"
        ) {
            logoLoader.clearDisk()
            toast("Image cache cleared")
        })
        settingsBox.addView(sectionTitle("About"))
        settingsBox.addView(label(
            "Pranto TV Anime v1.0\n" +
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
        playerVisible = true
        homeRoot.visibility = View.GONE
        playerRoot.visibility = View.VISIBLE
        layoutPlayerForOrientation()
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
        playerRoot.visibility = View.GONE
        homeRoot.visibility = View.VISIBLE
        updateNowPlayingBar()
        refreshHome()
    }

    override fun onBackPressed() {
        if (playerVisible && (isFullscreen ||
            resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE)) {
            exitFullscreen()
        } else if (playerVisible) closePlayer() else super.onBackPressed()
    }

    private fun updateNowPlayingBar() {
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
    override fun onStop() { super.onStop(); player?.pause() }
    override fun onDestroy() { super.onDestroy(); player?.release(); player = null }
}
