package com.litemusic.ui

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.ImageButton
import android.widget.TextView
import android.widget.Toast
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.litemusic.Api
import com.litemusic.AudioCache
import com.litemusic.R
import com.litemusic.Song
import com.litemusic.player.PlayerService
import java.util.Locale

/**
 * 已缓存的歌：列出磁盘音频缓存，支持直接离线播放。
 *
 * 老版本的缓存文件没有元数据，打开页面时按 id 补查一次歌曲信息并写回；
 * 补查失败时用占位信息展示，但仍可播放本地文件。
 */
class CachedSongsActivity : BaseActivity() {

    companion object {
        fun launch(ctx: Context): Intent = Intent(ctx, CachedSongsActivity::class.java)
    }

    private lateinit var recycler: RecyclerView
    private lateinit var emptyTip: TextView
    private lateinit var subtitle: TextView
    private lateinit var loading: LoadingBar
    private lateinit var clearCache: MaterialButton
    private lateinit var mini: MiniPlayerController

    private var songs: List<Song> = emptyList()
    private var unknownIds: List<Long> = emptyList()
    private var sizes: Map<Long, Long> = emptyMap()
    private var totalBytes = 0L
    private var firstResume = true
    private var clearingCache = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_cached_songs)

        recycler = findViewById(R.id.recycler)
        emptyTip = findViewById(R.id.empty_tip)
        subtitle = findViewById(R.id.subtitle)
        loading = findViewById(R.id.progress)
        clearCache = findViewById(R.id.btn_clear_cache)

        recycler.layoutManager = LinearLayoutManager(this)
        findViewById<ImageButton>(R.id.btn_back).setOnClickListener { finish() }
        clearCache.setOnClickListener { confirmClearCache() }

        mini = MiniPlayerController(this, findViewById(android.R.id.content))
        loading.show()
        reload()
    }

    override fun onStart() {
        super.onStart()
        mini.onStart()
    }

    override fun onResume() {
        super.onResume()
        // 从播放页返回时缓存可能已变化，重新统计一次
        if (firstResume) firstResume = false else reload()
    }

    override fun onStop() {
        mini.onStop()
        super.onStop()
    }

    override fun onDestroy() {
        loading.hide()
        super.onDestroy()
    }

    private fun reload() {
        loading.show()
        Thread {
            val entries = AudioCache.entries()
            val known = LinkedHashMap<Long, Song>()
            val unknown = ArrayList<Long>()
            for (e in entries) {
                val meta = AudioCache.readMeta(e.file)
                if (meta != null) {
                    if (!known.containsKey(meta.id)) known[meta.id] = meta
                } else if (!unknown.contains(e.id)) {
                    unknown.add(e.id)
                }
            }
            val bytes = AudioCache.summary().second
            val sizeMap = AudioCache.sizesById()
            runOnUiThread {
                if (isFinishing) return@runOnUiThread
                songs = known.values.toList()
                unknownIds = unknown
                sizes = sizeMap
                totalBytes = bytes
                render()
                resolveUnknown()
            }
        }.start()
    }

    private fun render() {
        val count = songs.size + unknownIds.size
        subtitle.text = getString(R.string.cached_songs_summary, count, formatSize(totalBytes))
        emptyTip.visibility = if (count == 0) View.VISIBLE else View.GONE
        clearCache.isEnabled = count > 0 && !clearingCache
        recycler.adapter = SongAdapter(
            songs = songs,
            showLike = false,
            sizes = sizes,
            onSizeLongClick = { song -> deleteCache(song) },
        ) { index ->
            PlayerService.playCached(this, songs, index)
        }
        if (unknownIds.isEmpty()) loading.hide()
    }

    /** 老缓存文件没有元数据：按 id 补查歌曲信息并写回 .meta，下次打开直接可用 */
    private fun resolveUnknown() {
        val ids = unknownIds
        if (ids.isEmpty()) {
            loading.hide()
            return
        }
        Api.songDetail(ids.take(300)) { r ->
            if (isFinishing) return@songDetail
            val found = r.getOrNull().orEmpty()
            for (s in found) AudioCache.writeMetaFor(s.id, s)

            val merged = LinkedHashMap<Long, Song>()
            for (s in songs) merged[s.id] = s
            for (s in found) if (!merged.containsKey(s.id)) merged[s.id] = s
            // 查询失败也不能丢文件：用占位歌曲保证列表里仍可播放
            for (id in ids) {
                if (!merged.containsKey(id)) {
                    merged[id] = Song(
                        id = id,
                        name = getString(R.string.unknown_song),
                        artists = getString(R.string.unknown_song_artist),
                        artistId = 0,
                        album = "",
                        albumId = 0,
                        duration = 0,
                        cover = null,
                        fee = 0,
                        offline = false,
                    )
                }
            }
            songs = merged.values.toList()
            unknownIds = emptyList()
            render()
        }
    }

    private fun formatSize(bytes: Long): String {
        val mb = bytes / 1024.0 / 1024.0
        return if (mb >= 1024) String.format(Locale.US, "%.1f GB", mb / 1024) else
            String.format(Locale.US, "%.0f MB", mb)
    }

    /** 长按右侧缓存大小：只删除这一首歌的缓存 */
    private fun deleteCache(song: Song) {
        Thread {
            AudioCache.deleteSongNow(song.id)
            runOnUiThread {
                if (isFinishing) return@runOnUiThread
                Toast.makeText(this, R.string.cache_removed, Toast.LENGTH_SHORT).show()
                reload()
            }
        }.start()
    }

    /** 清除缓存：与设置页原逻辑一致，删除全部缓存但保留正在播放的歌曲文件。 */
    private fun confirmClearCache() {
        if (clearingCache) return
        val count = songs.size + unknownIds.size
        if (count == 0) {
            Toast.makeText(this, R.string.clear_cache_empty, Toast.LENGTH_SHORT).show()
            return
        }
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.clear_cache)
            .setMessage(R.string.clear_cache_confirm)
            .setPositiveButton(android.R.string.ok) { _, _ -> clearAudioCache() }
            .setNegativeButton(R.string.cancel, null)
            .show()
        ThemeAccent.applyDialog(dialog, this)
    }

    private fun clearAudioCache() {
        if (clearingCache) return
        clearingCache = true
        clearCache.isEnabled = false
        AudioCache.clearAll(PlayerService.instance?.currentSong?.id) {
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                clearingCache = false
                Toast.makeText(this, R.string.clear_cache_done, Toast.LENGTH_SHORT).show()
                // 当前播放歌曲的缓存被保留，重新扫描后列表可能仍有这一首，需要刷新统计与条目。
                reload()
            }
        }
    }
}
