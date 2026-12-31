package br.com.gotv

import android.app.Activity
import android.os.Bundle
import android.graphics.Color
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.KeyEvent
import android.widget.*
import android.text.InputType
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import java.net.URL
import kotlin.concurrent.thread

data class Channel(val name: String, val url: String)

class MainActivity : Activity() {
    private var player: ExoPlayer? = null
    private lateinit var playerView: PlayerView
    private lateinit var list: ListView
    private lateinit var status: TextView
    private lateinit var urlInput: EditText
    private val channels = mutableListOf<Channel>()
    private lateinit var adapter: ArrayAdapter<String>

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.decorView.systemUiVisibility =
            View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
            View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY

        val bg = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.rgb(13, 19, 31))
            setPadding(24, 18, 24, 18)
        }
        val title = TextView(this).apply {
            text = "GoTV"
            textSize = 28f
            setTextColor(Color.rgb(39, 194, 160))
            gravity = Gravity.CENTER_VERTICAL
        }
        bg.addView(title, LinearLayout.LayoutParams(-1, 54))

        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        urlInput = EditText(this).apply {
            hint = "URL de uma lista M3U autorizada"
            setHintTextColor(Color.LTGRAY)
            setTextColor(Color.WHITE)
            textSize = 15f
            inputType = InputType.TYPE_TEXT_VARIATION_URI
            setSingleLine(true)
            setBackgroundColor(Color.rgb(35, 45, 61))
        }
        row.addView(urlInput, LinearLayout.LayoutParams(0, 54, 1f))
        val load = Button(this).apply {
            text = "CARREGAR"
            setOnClickListener { loadPlaylist(urlInput.text.toString().trim()) }
        }
        row.addView(load, LinearLayout.LayoutParams(-2, 54))
        bg.addView(row)

        status = TextView(this).apply {
            text = "Informe uma lista M3U que você tenha autorização para utilizar."
            setTextColor(Color.LTGRAY)
            textSize = 13f
        }
        bg.addView(status, LinearLayout.LayoutParams(-1, 38))

        val content = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        list = ListView(this).apply {
            setBackgroundColor(Color.rgb(20, 29, 44))
            setSelector(android.R.drawable.list_selector_background)
            val channelAdapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_list_item_1, mutableListOf<String>())
            adapter = channelAdapter
            this@MainActivity.adapter = channelAdapter
            onItemClickListener = AdapterView.OnItemClickListener { _, _, position, _ ->
                play(channels[position])
            }
        }
        content.addView(list, LinearLayout.LayoutParams(0, 0, 0.38f).apply { height = ViewGroup.LayoutParams.MATCH_PARENT })
        playerView = PlayerView(this).apply {
            useController = true
            setShowBuffering(PlayerView.SHOW_BUFFERING_WHEN_PLAYING)
        }
        content.addView(playerView, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 0.62f))
        bg.addView(content, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(bg)
        urlInput.setText("https://")
        load.requestFocus()
    }

    private fun loadPlaylist(address: String) {
        if (!address.startsWith("https://") && !address.startsWith("http://")) {
            status.text = "Informe um endereço HTTP ou HTTPS válido."
            return
        }
        status.text = "Carregando lista..."
        thread {
            try {
                val text = URL(address).openStream().bufferedReader().use { it.readText() }
                val parsed = parseM3u(text)
                runOnUiThread {
                    channels.clear()
                    channels.addAll(parsed)
                    adapter.clear()
                    adapter.addAll(parsed.map { it.name })
                    adapter.notifyDataSetChanged()
                    status.text = "${parsed.size} canais encontrados."
                }
            } catch (e: Exception) {
                runOnUiThread { status.text = "Não foi possível carregar a lista. Verifique o endereço e a conexão." }
            }
        }
    }

    private fun parseM3u(text: String): List<Channel> {
        val result = mutableListOf<Channel>()
        var name = "Canal"
        text.lineSequence().forEach { raw ->
            val line = raw.trim()
            if (line.startsWith("#EXTINF", true)) {
                name = line.substringAfterLast(",", "Canal").trim().ifBlank { "Canal" }
            } else if (line.isNotBlank() && !line.startsWith("#") &&
                (line.startsWith("http://") || line.startsWith("https://"))) {
                result.add(Channel(name, line))
                name = "Canal"
            }
        }
        return result
    }

    private fun play(channel: Channel) {
        try {
            if (player == null) {
                player = ExoPlayer.Builder(this).build()
                playerView.player = player
            }
            player?.setMediaItem(MediaItem.fromUri(channel.url))
            player?.prepare()
            player?.play()
            status.text = "Reproduzindo: ${channel.name}"
        } catch (e: Exception) {
            status.text = "Não foi possível iniciar este canal."
        }
    }

    override fun onDestroy() {
        playerView.player = null
        player?.release()
        player = null
        super.onDestroy()
    }
}
