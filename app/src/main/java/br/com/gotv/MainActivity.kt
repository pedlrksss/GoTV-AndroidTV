package br.com.gotv

import android.app.Activity
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.KeyEvent
import android.graphics.Color
import android.content.res.ColorStateList
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.*
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.ui.PlayerView
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.URL
import java.text.Collator
import java.text.Normalizer
import java.util.Locale
import kotlin.concurrent.thread

data class Channel(val name: String, val url: String)
data class SavedList(val name: String, val url: String)

class MainActivity : Activity() {
    private val preset = "https://raw.githubusercontent.com/Ramys/Iptv-Brasil-2027/master/S%C3%B3-Canais%20%282%29.m3u8"
    private val prefs by lazy { getSharedPreferences("gotv_lists", MODE_PRIVATE) }
    private val saved = mutableListOf<SavedList>()
    private val channels = mutableListOf<Channel>()
    private var primary = ""
    private var alphabetical = false
    private var page = "picker"
    private var current: SavedList? = null
    private var player: ExoPlayer? = null
    private var playerView: PlayerView? = null
    private var listView: ListView? = null
    private var status: TextView? = null
    private var request = 0
    private val handler = Handler(Looper.getMainLooper())
    private var selected: Channel? = null
    private var desiredPlaying = false
    private var activeUrl: String? = null
    private var originalUrl: String? = null
    private var formatHost = ""
    private var tryingHls = false
    private var formatStarted = false
    private val hlsSupport = mutableMapOf<String, Boolean>()
    private val formatCheck = Runnable {
        if (desiredPlaying && tryingHls && !formatStarted) useOriginalFormat()
    }
    private var fallbackChannel: Channel? = null
    private var usingFallback = false
    private var hasPlayed = false
    private var bufferingSince = 0L
    private val rebuffers = mutableListOf<Long>()
    private val fallbackCheck = Runnable {
        val p = player
        if (desiredPlaying && p != null && !usingFallback &&
            (p.playbackState == Player.STATE_BUFFERING || p.playerError != null || rebuffers.size >= 2)) {
            switchToFallback()
        }
    }
    private var unhealthySince = 0L
    private var lastPosition = -1L
    private var lastAdvance = 0L
    private var lastRecovery = 0L
    private var fullOverlay: View? = null
    private val hideOverlay = Runnable { fullOverlay?.visibility = View.GONE }
    private val monitor = object : Runnable {
        override fun run() {
            val p = player ?: return
            val channel = selected ?: return
            if (!desiredPlaying || isFinishing || isDestroyed) return
            val now = SystemClock.elapsedRealtime()
            val stalled = when {
                p.playerError != null -> true
                p.playbackState == Player.STATE_IDLE || p.playbackState == Player.STATE_ENDED -> true
                p.playbackState == Player.STATE_BUFFERING -> true
                p.playbackSuppressionReason != Player.PLAYBACK_SUPPRESSION_REASON_NONE -> false
                !p.isPlaying -> true
                else -> {
                    val position = p.currentPosition
                    if (position != lastPosition) {
                        lastPosition = position
                        lastAdvance = now
                    }
                    now - lastAdvance > 30000
                }
            }
            if (stalled) {
                if (unhealthySince == 0L) unhealthySince = now
                val delay = if (p.playbackState == Player.STATE_BUFFERING || p.isPlaying) 25000L else 8000L
                if (now - unhealthySince >= delay && now - lastRecovery >= 30000L) {
                    lastRecovery = now
                    unhealthySince = 0L
                    lastPosition = -1L
                    lastAdvance = now
                    try {
                        status?.text = "Reconectando: " + channel.name
                        p.setMediaItem(mediaItem(activeUrl ?: channel.url))
                        p.prepare()
                        p.play()
                    } catch (_: Exception) { }
                }
            } else {
                unhealthySince = 0L
                if (!p.isPlaying) {
                    lastPosition = -1L
                    lastAdvance = now
                }
            }
            handler.postDelayed(this, 5000L)
        }
    }
    private val bg = Color.rgb(13, 19, 31)
    private val panel = Color.rgb(23, 33, 49)
    private val accent = Color.rgb(39, 194, 160)

    private fun dp(n: Int) = (n * resources.displayMetrics.density + 0.5f).toInt()
    private fun column() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setBackgroundColor(bg)
    }
    private fun row() = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }
    private fun label(value: String, size: Float = 16f, color: Int = Color.WHITE) =
        TextView(this).apply {
            text = value
            textSize = size
            setTextColor(color)
            gravity = Gravity.CENTER_VERTICAL
        }
    private fun button(value: String, action: () -> Unit) = Button(this).apply {
        text = value
        isAllCaps = false
        textSize = 14f
        setTextColor(Color.WHITE)
        backgroundTintList = ColorStateList.valueOf(Color.rgb(39, 66, 83))
        setOnClickListener { action() }
    }
    private fun paddedColumn() = column().apply { setPadding(dp(16), dp(10), dp(16), dp(10)) }
    private fun immersive() {
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_FULLSCREEN or
            View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        immersive()
        readSettings()
        val start = saved.find { it.url == primary }
        if (start != null) openList(start) else showPicker()
    }

    private fun readSettings() {
        if (!prefs.contains("lists")) {
            saved.add(SavedList("Só-Canais", preset))
        } else {
            try {
                val array = JSONArray(prefs.getString("lists", "[]"))
                for (i in 0 until array.length()) {
                    val item = array.getJSONObject(i)
                    val url = item.getString("url")
                    if (validUrl(url)) saved.add(SavedList(item.getString("name"), url))
                }
            } catch (_: Exception) { saved.clear(); saved.add(SavedList("Só-Canais", preset)) }
        }
        primary = prefs.getString("primary", "") ?: ""
        alphabetical = prefs.getBoolean("alphabetical", false)
    }
    private fun persist() {
        val array = JSONArray()
        saved.forEach { item ->
            array.put(JSONObject().put("name", item.name).put("url", item.url))
        }
        prefs.edit().putString("lists", array.toString()).putString("primary", primary)
            .putBoolean("alphabetical", alphabetical).apply()
    }
    private fun validUrl(value: String): Boolean = try {
        val url = URL(value)
        (url.protocol == "https" || url.protocol == "http") && !url.host.isNullOrBlank()
    } catch (_: Exception) { false }

    private fun showPicker() {
        page = "picker"
        request++
        desiredPlaying = false
        selected = null
        handler.removeCallbacks(monitor)
        handler.removeCallbacks(fallbackCheck)
        handler.removeCallbacks(formatCheck)
        handler.removeCallbacks(hideOverlay)
        fullOverlay = null
        playerView?.player = null
        playerView = null
        player?.release()
        player = null
        channels.clear()
        current = null
        val root = paddedColumn()
        root.addView(label("GoTV • Listas", 26f, accent), -1, dp(46))
        root.addView(label("Abra uma lista salva ou adicione uma nova.", 15f), -1, dp(32))
        val scroll = ScrollView(this)
        val body = column()
        scroll.addView(body)
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        saved.forEach { item ->
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setBackgroundColor(panel)
                setPadding(dp(10), dp(4), dp(10), dp(6))
            }
            card.addView(label(item.name + if (primary == item.url) "  •  Principal" else "", 18f), -1, dp(34))
            val actions = row()
            actions.addView(button("Abrir") { openList(item) })
            actions.addView(button(if (primary == item.url) "Desmarcar principal" else "Tornar principal") {
                primary = if (primary == item.url) "" else item.url
                persist()
                showPicker()
            })
            actions.addView(button("Excluir") {
                saved.removeAll { it.url == item.url }
                if (primary == item.url) primary = ""
                persist()
                showPicker()
            })
            card.addView(actions)
            body.addView(card, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })
        }
        body.addView(label("Adicionar lista", 20f, accent), -1, dp(38))
        val name = EditText(this).apply {
            hint = "Nome da lista"
            setHintTextColor(Color.LTGRAY)
            setTextColor(Color.WHITE)
            setSingleLine(true)
        }
        val url = EditText(this).apply {
            hint = "URL HTTP ou HTTPS da lista M3U"
            setHintTextColor(Color.LTGRAY)
            setTextColor(Color.WHITE)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            setSingleLine(true)
        }
        val main = CheckBox(this).apply {
            text = "Definir como principal"
            setTextColor(Color.WHITE)
        }
        body.addView(name, -1, dp(48))
        body.addView(url, -1, dp(48))
        body.addView(main)
        val add = button("Salvar e abrir") {
            val address = url.text.toString().trim()
            if (!validUrl(address)) {
                url.error = "Informe uma URL válida"
            } else {
                val item = SavedList(name.text.toString().trim().ifBlank { "Minha lista" }, address)
                saved.removeAll { it.url == address }
                saved.add(item)
                if (main.isChecked) primary = address
                persist()
                openList(item)
            }
        }
        body.addView(add)
        if (current != null) { /* The active list is cleared when opening the picker. */ }
        setContentView(root)
    }

    private fun openList(item: SavedList) {
        current = item
        channels.clear()
        renderChannels("Carregando lista…")
        val id = ++request
        thread {
            try {
                val connection = URL(item.url).openConnection().apply {
                    connectTimeout = 15000
                    readTimeout = 20000
                }
                val contents = connection.getInputStream().use { input ->
                    val output = ByteArrayOutputStream()
                    val buffer = ByteArray(8192)
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        if (output.size() + count > 8 * 1024 * 1024) throw IllegalArgumentException("Lista muito grande")
                        output.write(buffer, 0, count)
                    }
                    output.toString("UTF-8")
                }
                val parsed = parseM3u(contents)
                runOnUiThread {
                    if (id != request || isFinishing || isDestroyed) return@runOnUiThread
                    channels.clear()
                    channels.addAll(parsed)
                    if (page == "channels") renderChannels(if (parsed.isEmpty()) "Nenhum canal encontrado." else parsed.size.toString() + " canais")
                }
            } catch (_: Exception) {
                runOnUiThread {
                    if (id == request && !isFinishing && !isDestroyed && page == "channels")
                        status?.text = "Falha ao carregar. Use Atualizar para tentar novamente."
                }
            }
        }
    }
    private fun parseM3u(contents: String): List<Channel> {
        val result = mutableListOf<Channel>()
        var name = "Canal"
        contents.removePrefix("\uFEFF").lineSequence().forEach { raw ->
            val line = raw.trim()
            if (line.startsWith("#EXTINF", true)) {
                name = line.substringAfterLast(",", "Canal").trim().ifBlank { "Canal" }
            } else if ((line.startsWith("http://", true) || line.startsWith("https://", true)) && validUrl(line)) {
                result.add(Channel(name, line))
                name = "Canal"
            }
        }
        return result
    }
    private fun orderedChannels(): List<Channel> {
        if (!alphabetical) return channels.toList()
        val collator = Collator.getInstance(Locale("pt", "BR"))
        collator.strength = Collator.PRIMARY
        return channels.sortedWith(Comparator { a, b -> collator.compare(a.name, b.name) })
    }
    private fun renderChannels(message: String) {
        page = "channels"
        handler.removeCallbacks(hideOverlay)
        fullOverlay = null
        playerView?.player = null
        val root = paddedColumn()
        val header = row()
        header.addView(label("GoTV", 24f, accent), dp(84), dp(48))
        header.addView(label(current?.name ?: "Canais", 17f), LinearLayout.LayoutParams(0, dp(48), 1f))
        header.addView(button("Listas") { showPicker() })
        header.addView(button("Atualizar") { current?.let { openList(it) } })
        header.addView(button(if (alphabetical) "Ordem original" else "A–Z") {
            alphabetical = !alphabetical
            persist()
            renderChannels(channels.size.toString() + " canais")
        })
        header.addView(button("Tela cheia") { showFull() })
        root.addView(header)
        status = label(message, 14f, Color.LTGRAY)
        root.addView(status, -1, dp(28))
        val content = row()
        val shown = orderedChannels()
        val list = ListView(this).apply {
            setBackgroundColor(panel)
            adapter = object : ArrayAdapter<Channel>(this@MainActivity, android.R.layout.simple_list_item_1, shown) {
                override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                    return (convertView as? TextView ?: label("")).apply {
                        text = getItem(position)?.name ?: ""
                        textSize = 16f
                        setTextColor(Color.WHITE)
                        setPadding(dp(12), dp(8), dp(8), dp(8))
                        minHeight = dp(44)
                    }
                }
            }
            onItemClickListener = AdapterView.OnItemClickListener { _, _, position, _ -> play(shown[position]) }
        }
        listView = list
        content.addView(list, LinearLayout.LayoutParams(0, -1, 0.36f))
        val video = newPlayerView()
        content.addView(video, LinearLayout.LayoutParams(0, -1, 0.64f))
        root.addView(content, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)
        list.requestFocus()
    }
    private fun newPlayerView(): PlayerView = PlayerView(this).apply {
        useController = true
        setShowBuffering(PlayerView.SHOW_BUFFERING_WHEN_PLAYING)
        this.player = this@MainActivity.player
        playerView = this
    }
    private fun showFull() {
        page = "full"
        playerView?.player = null
        val frame = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        frame.addView(newPlayerView(), FrameLayout.LayoutParams(-1, -1))
        val overlay = row().apply {
            setBackgroundColor(Color.argb(190, 13, 19, 31))
            setPadding(dp(12), 0, dp(8), 0)
        }
        overlay.addView(label(fullCaption(), 16f), LinearLayout.LayoutParams(0, dp(48), 1f))
        val exit = button("Voltar à lista") {
            immersive()
            renderChannels(channels.size.toString() + " canais")
        }
        overlay.addView(exit)
        fullOverlay = overlay
        frame.addView(overlay, FrameLayout.LayoutParams(-1, -2, Gravity.TOP))
        setContentView(frame)
        immersive()
        showChannelInfo()
    }
    private fun fullCaption() = (selected?.name ?: "GoTV") +
        (if (usingFallback) "   •   SD automático" else "") + "   •   ↑ ↓ trocar canal"
    private fun showChannelInfo() {
        val overlay = fullOverlay ?: return
        val title = (overlay as? ViewGroup)?.getChildAt(0) as? TextView
        title?.text = fullCaption()
        overlay.visibility = View.VISIBLE
        handler.removeCallbacks(hideOverlay)
        handler.postDelayed(hideOverlay, 4000L)
    }
    private fun changeChannel(direction: Int) {
        val ordered = orderedChannels()
        if (ordered.isEmpty()) return
        val index = ordered.indexOf(selected)
        val next = if (index < 0) 0 else (index + direction + ordered.size) % ordered.size
        play(ordered[next])
        showChannelInfo()
    }
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (page == "full" && (event.keyCode == KeyEvent.KEYCODE_DPAD_UP || event.keyCode == KeyEvent.KEYCODE_DPAD_DOWN)) {
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0)
                changeChannel(if (event.keyCode == KeyEvent.KEYCODE_DPAD_UP) -1 else 1)
            return true
        }
        return super.dispatchKeyEvent(event)
    }
    private fun mediaItem(url: String): MediaItem = MediaItem.Builder().setUri(url)
        .setLiveConfiguration(MediaItem.LiveConfiguration.Builder().setTargetOffsetMs(15000).build())
        .build()

    private fun prepareFormat(url: String): String {
        handler.removeCallbacks(formatCheck)
        originalUrl = url
        formatStarted = false
        formatHost = try { URL(url).host.lowercase(Locale.ROOT) } catch (_: Exception) { "" }
        val extension = Regex("""\.ts(?=[?#]|$)""", RegexOption.IGNORE_CASE)
        tryingHls = extension.containsMatchIn(url) && hlsSupport[formatHost] != false
        return if (tryingHls) url.replaceFirst(extension, ".m3u8") else url
    }
    private fun useOriginalFormat() {
        val p = player ?: return
        val url = originalUrl ?: return
        if (!desiredPlaying || !tryingHls || formatStarted) return
        hlsSupport[formatHost] = false
        tryingHls = false
        activeUrl = url
        bufferingSince = 0L
        unhealthySince = 0L
        lastPosition = -1L
        lastAdvance = SystemClock.elapsedRealtime()
        handler.removeCallbacks(fallbackCheck)
        p.setMediaItem(mediaItem(url))
        p.prepare()
        p.play()
    }

    private fun quality(name: String): String {
        val upper = name.uppercase(Locale.ROOT)
        return when {
            Regex("""\b(?:HD|FHD|UHD|4K|1080[PI]?|720[PI]?)\b""").containsMatchIn(upper) -> "HD"
            Regex("""\b(?:SD|480[PI]?|576[PI]?|360[PI]?|240[PI]?)\b""").containsMatchIn(upper) -> "SD"
            else -> ""
        }
    }
    private fun channelKey(name: String): String {
        val stripped = name
            .replace(Regex("""\b(?:H\.?265|HEVC|X265|H\.?264|AVC|X264)\b""", RegexOption.IGNORE_CASE), "")
            .replace(Regex("""\b(?:FULL[\s-]*HD|FHD|UHD|HD|SD|4K|(?:1080|720|576|480|360|240)[PI]?)\b""", RegexOption.IGNORE_CASE), "")
            .replace(Regex("""\[\s*]|\(\s*\)|\{\s*}"""), "")
            .trim().trim('|', ':', '-', '·', '–').replace(Regex("""\s+"""), " ")
        return Normalizer.normalize(stripped, Normalizer.Form.NFD)
            .replace(Regex("""\p{M}+"""), "").lowercase(Locale.ROOT)
    }
    private fun findFallback(channel: Channel): Channel? {
        if (quality(channel.name) != "HD") return null
        val key = channelKey(channel.name)
        if (key.isBlank()) return null
        return channels.firstOrNull { it.url != channel.url && quality(it.name) == "SD" && channelKey(it.name) == key }
    }
    private fun switchToFallback() {
        val alternative = fallbackChannel ?: return
        val p = player ?: return
        if (!desiredPlaying || usingFallback) return
        usingFallback = true
        activeUrl = prepareFormat(alternative.url)
        fallbackChannel = null
        handler.removeCallbacks(fallbackCheck)
        bufferingSince = 0L
        hasPlayed = false
        rebuffers.clear()
        unhealthySince = 0L
        lastPosition = -1L
        lastAdvance = SystemClock.elapsedRealtime()
        lastRecovery = 0L
        p.setMediaItem(mediaItem(activeUrl ?: alternative.url))
        p.prepare()
        p.play()
        status?.text = "SD automático para reduzir travamentos"
        if (page == "full") showChannelInfo()
    }
    private fun play(channel: Channel) {
        try {
            if (player == null) {
                val loadControl = DefaultLoadControl.Builder()
                    .setBufferDurationsMs(15000, 60000, 2500, 6000).build()
                val sources = DefaultMediaSourceFactory(this)
                    .setLoadErrorHandlingPolicy(DefaultLoadErrorHandlingPolicy(6))
                player = ExoPlayer.Builder(this).setLoadControl(loadControl)
                    .setMediaSourceFactory(sources).build().also { p ->
                    p.addListener(object : Player.Listener {
                        override fun onIsPlayingChanged(isPlaying: Boolean) {
                            if (isPlaying) {
                                hasPlayed = true
                                if (tryingHls) {
                                    formatStarted = true
                                    hlsSupport[formatHost] = true
                                    handler.removeCallbacks(formatCheck)
                                }
                            }
                        }
                        override fun onPlaybackStateChanged(state: Int) {
                            val now = SystemClock.elapsedRealtime()
                            if (state == Player.STATE_BUFFERING && desiredPlaying) {
                                handler.removeCallbacks(fallbackCheck)
                                if (bufferingSince == 0L) bufferingSince = now
                                if (tryingHls && !formatStarted) {
                                    handler.removeCallbacks(formatCheck)
                                    handler.postDelayed(formatCheck, 8000L)
                                }
                                handler.postDelayed(fallbackCheck, 12000L)
                            } else if (state == Player.STATE_READY) {
                                handler.removeCallbacks(fallbackCheck)
                                if (hasPlayed && bufferingSince != 0L && now - bufferingSince >= 1500L) {
                                    rebuffers.removeAll { now - it > 120000L }
                                    rebuffers.add(now)
                                    if (rebuffers.size >= 2) handler.post(fallbackCheck)
                                }
                                bufferingSince = 0L
                            }
                        }
                        override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                            handler.removeCallbacks(fallbackCheck)
                            handler.removeCallbacks(formatCheck)
                            if (desiredPlaying) {
                                if (tryingHls && !formatStarted) handler.postDelayed(formatCheck, 2500L)
                                else handler.postDelayed(fallbackCheck, 3000L)
                            }
                        }
                        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                            if (!playWhenReady && reason == Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM && selected != null) {
                                desiredPlaying = true
                                handler.removeCallbacks(monitor)
                                handler.postDelayed(monitor, 5000L)
                                return
                            }
                            if (!playWhenReady) {
                                desiredPlaying = false
                                handler.removeCallbacks(monitor)
                                handler.removeCallbacks(fallbackCheck)
                                handler.removeCallbacks(formatCheck)
                            } else {
                                desiredPlaying = true
                                handler.removeCallbacks(monitor)
                                handler.postDelayed(monitor, 5000L)
                            }
                        }
                    })
                }
            }
            selected = channel
            desiredPlaying = true
            activeUrl = prepareFormat(channel.url)
            fallbackChannel = findFallback(channel)
            usingFallback = false
            hasPlayed = false
            bufferingSince = 0L
            rebuffers.clear()
            handler.removeCallbacks(fallbackCheck)
            unhealthySince = 0L
            lastPosition = -1L
            lastAdvance = SystemClock.elapsedRealtime()
            lastRecovery = 0L
            playerView?.player = player
            player?.setMediaItem(mediaItem(activeUrl ?: channel.url))
            player?.prepare()
            player?.play()
            status?.text = "Reproduzindo: " + channel.name
            handler.removeCallbacks(monitor)
            handler.postDelayed(monitor, 5000L)
            if (page == "channels") showFull()
        } catch (_: Exception) { status?.text = "Não foi possível iniciar o canal." }
    }
    @Deprecated("Android back navigation")
    override fun onBackPressed() {
        when (page) {
            "full" -> { immersive(); renderChannels(channels.size.toString() + " canais") }
            "channels" -> showPicker()
            else -> super.onBackPressed()
        }
    }
    override fun onDestroy() {
        request++
        desiredPlaying = false
        handler.removeCallbacksAndMessages(null)
        playerView?.player = null
        player?.release()
        player = null
        super.onDestroy()
    }
}

