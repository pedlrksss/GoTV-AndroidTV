package br.com.gotv

import android.app.Activity
import android.os.Bundle
import android.graphics.Color
import android.content.res.ColorStateList
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.*
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.URL
import java.text.Collator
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
        val exit = button("Sair da tela cheia") {
            immersive()
            renderChannels(channels.size.toString() + " canais")
        }
        frame.addView(exit, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.END))
        setContentView(frame)
        immersive()
        exit.requestFocus()
    }
    private fun play(channel: Channel) {
        try {
            if (player == null) player = ExoPlayer.Builder(this).build()
            playerView?.player = player
            player?.setMediaItem(MediaItem.fromUri(channel.url))
            player?.prepare()
            player?.play()
            status?.text = "Reproduzindo: " + channel.name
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
        playerView?.player = null
        player?.release()
        player = null
        super.onDestroy()
    }
}

