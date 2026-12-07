package com.louisgeek.appmultiplayer

import android.content.Intent
import android.os.Bundle
import androidx.media3.common.util.UnstableApi
import com.louisgeek.appmultiplayer.databinding.ActivityEntryBinding

/**
 * 入口菜单（MAIN/LAUNCHER）：只做路由，不持有播放器，避免与任何一路生命周期纠缠。
 * 三入口分别为单路基准 / 多路同屏 / 一致性自检，adb 可直接拉起各 Activity。
 */
@UnstableApi
class EntryActivity : BasePlaybackActivity() {
    private lateinit var binding: ActivityEntryBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setupEdgeToEdge()
        binding = ActivityEntryBinding.inflate(layoutInflater)
        setContentView(binding.root)
        applyWindowInsets(binding.root)

        binding.btnEntrySingle.setOnClickListener { launch(SinglePlayerActivity::class.java) }
        binding.btnEntryMulti.setOnClickListener { launch(MultiPlayerActivity::class.java) }
        binding.btnEntrySelfCheck.setOnClickListener { launch(SelfCheckActivity::class.java) }
    }

    private fun launch(target: Class<*>) {
        startActivity(Intent(this, target))
    }
}
