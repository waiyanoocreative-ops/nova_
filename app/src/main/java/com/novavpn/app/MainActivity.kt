package com.novavpn.app

import android.content.res.ColorStateList
import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.widget.ImageViewCompat
import androidx.fragment.app.Fragment
import com.novavpn.app.databinding.ActivityMainBinding
import com.novavpn.app.ui.home.HomeFragment
import com.novavpn.app.ui.servers.ServersFragment

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private var currentTab: Int = TAB_HOME

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.tabHome.setOnClickListener { selectTab(TAB_HOME) }
        binding.tabServers.setOnClickListener { selectTab(TAB_SERVERS) }

        if (savedInstanceState == null) {
            selectTab(TAB_HOME, force = true)
        } else {
            currentTab = savedInstanceState.getInt(KEY_TAB, TAB_HOME)
            updateTabVisuals(currentTab)
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt(KEY_TAB, currentTab)
    }

    fun openServersTab() {
        selectTab(TAB_SERVERS)
    }

    fun openHomeTab() {
        selectTab(TAB_HOME)
    }

    private fun selectTab(tab: Int, force: Boolean = false) {
        if (!force && currentTab == tab) return
        currentTab = tab
        updateTabVisuals(tab)
        val target: Fragment = if (tab == TAB_HOME) HomeFragment() else ServersFragment()
        supportFragmentManager.beginTransaction()
            .replace(R.id.fragmentContainer, target)
            .commit()
    }

    private fun updateTabVisuals(tab: Int) {
        val activeInk = ContextCompat.getColor(this, R.color.nova_bg)
        val inactiveInk = ContextCompat.getColor(this, R.color.nova_text_secondary)

        val homeActive = tab == TAB_HOME
        binding.tabHome.setBackgroundResource(if (homeActive) R.drawable.bg_nav_pill_active else 0)
        binding.tvTabHome.setTextColor(if (homeActive) activeInk else inactiveInk)
        ImageViewCompat.setImageTintList(
            binding.ivTabHome,
            ColorStateList.valueOf(if (homeActive) activeInk else inactiveInk)
        )

        val serversActive = tab == TAB_SERVERS
        binding.tabServers.setBackgroundResource(if (serversActive) R.drawable.bg_nav_pill_active else 0)
        binding.tvTabServers.setTextColor(if (serversActive) activeInk else inactiveInk)
        ImageViewCompat.setImageTintList(
            binding.ivTabServers,
            ColorStateList.valueOf(if (serversActive) activeInk else inactiveInk)
        )
    }

    companion object {
        private const val TAB_HOME = 0
        private const val TAB_SERVERS = 1
        private const val KEY_TAB = "selected_tab"
    }
}
