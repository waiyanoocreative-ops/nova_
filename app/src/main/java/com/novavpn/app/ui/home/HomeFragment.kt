package com.novavpn.app.ui.home

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.PopupMenu
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.content.res.ResourcesCompat
import androidx.core.widget.ImageViewCompat
import androidx.fragment.app.Fragment
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.novavpn.app.BuildConfig
import com.novavpn.app.MainActivity
import com.novavpn.app.MainUiState
import com.novavpn.app.MainViewModel
import com.novavpn.app.R
import com.novavpn.app.data.CountryFlags
import com.novavpn.app.data.ServerQuality
import com.novavpn.app.data.VpnServer
import com.novavpn.app.databinding.FragmentHomeBinding
import com.novavpn.app.update.InAppUpdater
import com.novavpn.app.vpn.VpnState
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Locale

class HomeFragment : Fragment() {

    private var _binding: FragmentHomeBinding? = null
    private val binding get() = _binding!!
    private val viewModel: MainViewModel by activityViewModels()
    private lateinit var locationAdapter: HomeLocationAdapter
    private var timerJob: Job? = null
    private var updateDialogShown = false
    private var lastRenderedVpnState: VpnState? = null

    private val vpnPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            proceedToConnect()
        } else {
            Toast.makeText(
                requireContext(),
                R.string.vpn_permission_denied,
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) {
        requestVpnPermissionAndConnect()
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentHomeBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        // Force Doto rounded dot-matrix font directly so Material3 theme fontFamily cannot override it
        ResourcesCompat.getFont(requireContext(), R.font.doto)?.let { dotoTf ->
            listOf(binding.tvStatDuration, binding.tvDownloadSpeed, binding.tvUploadSpeed).forEach { tv ->
                tv.typeface = dotoTf
                tv.fontVariationSettings = "'ROND' 100, 'wght' 700"
            }
        }

        locationAdapter = HomeLocationAdapter(
            onServerClick = { server ->
                val state = viewModel.uiState.value
                val isActive = state.vpnStatus.state == VpnState.CONNECTED || state.vpnStatus.state == VpnState.CONNECTING
                val isDifferent = state.vpnStatus.activeServer?.id != server.id
                if (isActive && isDifferent) {
                    val act = activity ?: return@HomeLocationAdapter
                    viewModel.adManager.showConnectInterstitialIfReady(act) {
                        val switching = viewModel.selectServer(server, autoSwitchIfActive = true)
                        if (switching && isAdded) {
                            Toast.makeText(
                                requireContext(),
                                getString(R.string.servers_switching_toast, server.displayCountryName),
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                    }
                } else {
                    viewModel.selectServer(server, autoSwitchIfActive = true)
                }
            },
            onMoreClick = {
                (activity as? MainActivity)?.openServersTab()
            }
        )
        binding.rvHomeLocations.layoutManager = LinearLayoutManager(
            requireContext(),
            LinearLayoutManager.HORIZONTAL,
            false
        )
        binding.rvHomeLocations.adapter = locationAdapter

        binding.connectButtonContainer.setOnClickListener {
            val currentState = viewModel.uiState.value.vpnStatus.state
            if (currentState == VpnState.CONNECTED || currentState == VpnState.CONNECTING) {
                viewModel.connectSelectedOrDisconnect()
            } else {
                startConnectFlow()
            }
        }

        binding.btnDismissAnnouncement.setOnClickListener {
            viewModel.dismissAnnouncement()
        }

        binding.btnHomeMenu.setOnClickListener { anchor ->
            showHomeMenu(anchor)
        }

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.uiState.collect { state ->
                    renderState(state)
                }
            }
        }
    }

    private fun showHomeMenu(anchor: View) {
        val popup = PopupMenu(requireContext(), anchor)
        popup.menu.add(0, 1, 0, R.string.menu_share)
        popup.menu.add(0, 2, 1, R.string.menu_privacy)
        popup.menu.add(0, 3, 2, R.string.menu_about)
        popup.setOnMenuItemClickListener { item ->
            val siteUrl = viewModel.uiState.value.appConfig.websiteUrl.trim().trimEnd('/')
            when (item.itemId) {
                1 -> {
                    val text = if (siteUrl.isNotEmpty()) {
                        getString(R.string.share_message_with_url, siteUrl)
                    } else {
                        getString(R.string.share_message_default)
                    }
                    val shareIntent = Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(Intent.EXTRA_SUBJECT, getString(R.string.app_name))
                        putExtra(Intent.EXTRA_TEXT, text)
                    }
                    startActivity(Intent.createChooser(shareIntent, getString(R.string.menu_share)))
                    true
                }
                2 -> {
                    MaterialAlertDialogBuilder(requireContext())
                        .setTitle(R.string.privacy_dialog_title)
                        .setMessage(R.string.privacy_dialog_body)
                        .setPositiveButton("OK", null)
                        .apply {
                            if (siteUrl.isNotEmpty()) {
                                setNeutralButton("Open Online") { _, _ ->
                                    runCatching {
                                        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("$siteUrl/privacy.html")))
                                    }
                                }
                            }
                        }
                        .show()
                    true
                }
                3 -> {
                    MaterialAlertDialogBuilder(requireContext())
                        .setTitle(R.string.app_name)
                        .setMessage("NovaVPN v${BuildConfig.VERSION_NAME}\nFast. Private. Unlimited.")
                        .setPositiveButton("OK", null)
                        .show()
                    true
                }
                else -> false
            }
        }
        popup.show()
    }

    private fun startConnectFlow() {
        val ctx = context ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                ctx,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                return
            }
        }
        requestVpnPermissionAndConnect()
    }

    private fun requestVpnPermissionAndConnect() {
        val ctx = context ?: return
        val prepareIntent = VpnService.prepare(ctx)
        if (prepareIntent != null) {
            vpnPermissionLauncher.launch(prepareIntent)
        } else {
            proceedToConnect()
        }
    }

    private fun proceedToConnect() {
        val act = activity ?: return
        viewModel.adManager.showConnectRewardedOrInterstitial(act) {
            viewModel.connectSelectedOrDisconnect()
        }
    }

    private fun renderState(state: MainUiState) {
        val ctx = requireContext()

        // Maintenance banner (Admin Panel controlled)
        val maintenance = state.appConfig.maintenanceMode
        binding.cardMaintenance.visibility = if (maintenance) View.VISIBLE else View.GONE
        binding.tvMaintenanceMessage.text = state.appConfig.maintenanceMessage.ifBlank {
            "NovaVPN is undergoing brief maintenance. Please try again later."
        }
        binding.connectButtonContainer.isEnabled = !maintenance

        // Announcement banner (Admin Panel controlled)
        val ann = state.appConfig.announcement
        val showAnn = ann.enabled && !state.announcementDismissed && ann.message.isNotBlank()
        binding.cardAnnouncement.visibility = if (showAnn) View.VISIBLE else View.GONE
        if (showAnn) {
            binding.tvAnnouncementTitle.text = ann.title.ifBlank { "Notice" }
            binding.tvAnnouncementMessage.text = ann.message
        }

        // In-app Update Available popup (downloads APK inside app — no browser or GitHub UI)
        maybeShowUpdateDialog(
            minVersionCode = state.appConfig.minVersionCode,
            latestVersionName = state.appConfig.latestVersionName,
            updateApkUrl = state.appConfig.updateApkUrl
        )

        // Banner ad placeholder slot (Admin controlled)
        if (viewModel.adManager.isBannerEnabled()) {
            binding.adBannerContainer.visibility = View.VISIBLE
            viewModel.adManager.attachBanner(binding.adBannerContainer)
        } else {
            binding.adBannerContainer.visibility = View.GONE
        }

        // Selected server details
        val server = state.selectedServer
        if (server != null) {
            binding.tvSelectedCountryHeader.text = server.displayCountryName
            val pingStr = server.pingMs?.let { " · ${getString(R.string.ping_ms_format, it)}" }.orEmpty()
            binding.tvSelectedServerMeta.text = getString(R.string.speed_mbps_format, server.speedMbps) + pingStr
            val qColor = ContextCompat.getColor(
                ctx,
                when (server.quality) {
                    ServerQuality.GOOD -> R.color.nova_connected
                    ServerQuality.MEDIUM -> R.color.nova_connecting
                    ServerQuality.SLOW -> R.color.nova_error
                }
            )
            binding.tvSelectedServerMeta.setTextColor(qColor)
            (binding.viewSelectedSignalDot.background.mutate() as? GradientDrawable)?.setColor(qColor)
            binding.viewSelectedSignalDot.visibility = View.VISIBLE
        } else {
            binding.tvSelectedCountryHeader.text = getString(R.string.no_server_selected)
            binding.tvSelectedServerMeta.text = getString(R.string.value_dash)
            binding.tvSelectedServerMeta.setTextColor(ContextCompat.getColor(ctx, R.color.nova_text_secondary))
            binding.viewSelectedSignalDot.visibility = View.GONE
        }

        // Connection status & theme accent
        val status = state.vpnStatus
        val (accentColorRes, titleRes, hintText) = when (status.state) {
            VpnState.DISCONNECTED -> Triple(
                R.color.nova_text_primary,
                R.string.home_hero_disconnected,
                getString(R.string.status_hint_disconnected)
            )
            VpnState.CONNECTING -> Triple(
                R.color.nova_connecting,
                R.string.status_connecting,
                status.message ?: getString(R.string.status_hint_connecting)
            )
            VpnState.CONNECTED -> Triple(
                R.color.nova_primary,
                R.string.home_hero_connected,
                status.message ?: getString(R.string.status_hint_connected)
            )
            VpnState.DISCONNECTING -> Triple(
                R.color.nova_connecting,
                R.string.status_disconnecting,
                status.message ?: getString(R.string.status_hint_disconnecting)
            )
            VpnState.ERROR -> Triple(
                R.color.nova_error,
                R.string.status_error,
                status.message ?: getString(R.string.status_hint_disconnected)
            )
        }

        val accentColor = ContextCompat.getColor(ctx, accentColorRes)
        binding.tvStatusTitle.text = getString(titleRes)
        binding.tvStatusTitle.setTextColor(
            when (status.state) {
                VpnState.CONNECTED -> ContextCompat.getColor(ctx, R.color.nova_primary)
                VpnState.ERROR -> ContextCompat.getColor(ctx, R.color.nova_error)
                else -> ContextCompat.getColor(ctx, R.color.nova_text_primary)
            }
        )
        binding.tvStatusHint.text = hintText

        if (status.state == VpnState.CONNECTED) {
            binding.tvDownloadSpeed.text = "↓ ${CountryFlags.formatSpeed(status.speedInBytesPerSec)}"
            binding.tvUploadSpeed.text = "↑ ${CountryFlags.formatSpeed(status.speedOutBytesPerSec)}"
        } else {
            binding.tvDownloadSpeed.text = "↓ 0 B/s"
            binding.tvUploadSpeed.text = "↑ 0 B/s"
        }

        val ringColor = when (status.state) {
            VpnState.DISCONNECTED -> ContextCompat.getColor(ctx, R.color.nova_primary)
            else -> accentColor
        }
        binding.radarPulseView.setMode(
            when (status.state) {
                VpnState.CONNECTED -> RadarPulseView.Mode.CONNECTED
                VpnState.CONNECTING, VpnState.DISCONNECTING -> RadarPulseView.Mode.CONNECTING
                VpnState.ERROR -> RadarPulseView.Mode.ERROR
                VpnState.DISCONNECTED -> RadarPulseView.Mode.IDLE
            }
        )
        (binding.connectRing.background.mutate() as? GradientDrawable)?.apply {
            setColor(
                if (status.state == VpnState.CONNECTED) {
                    ContextCompat.getColor(ctx, R.color.nova_primary)
                } else {
                    0xFF1E2026.toInt()
                }
            )
            setStroke((2 * resources.displayMetrics.density).toInt(), ringColor)
        }
        ImageViewCompat.setImageTintList(
            binding.ivPowerIcon,
            ColorStateList.valueOf(
                if (status.state == VpnState.CONNECTED) {
                    ContextCompat.getColor(ctx, R.color.nova_bg)
                } else {
                    ContextCompat.getColor(ctx, R.color.nova_text_primary)
                }
            )
        )

        // Build horizontal carousel: More + selected country first + next fastest unique countries
        val uniqueCountries = state.servers
            .groupBy { it.countryShort }
            .values
            .map { it.first() }
            .sortedWith(
                compareByDescending<VpnServer> { it.pinned }
                    .thenBy { it.quality.sortOrder }
                    .thenByDescending { it.speedMbps }
            )
        val orderedCountries = if (server != null) {
            val selectedMatch = uniqueCountries.firstOrNull { it.countryShort == server.countryShort } ?: server
            listOf(selectedMatch) + uniqueCountries.filter { it.countryShort != selectedMatch.countryShort }
        } else {
            uniqueCountries
        }
        val carouselItems = mutableListOf<HomeLocationItem>(HomeLocationItem.More)
        orderedCountries.take(8).forEach { srv ->
            val isSel = server != null && srv.countryShort == server.countryShort
            carouselItems.add(
                HomeLocationItem.Country(
                    server = srv,
                    isSelected = isSel,
                    isConnected = isSel && status.state == VpnState.CONNECTED
                )
            )
        }
        locationAdapter.submitItems(carouselItems)

        updateTimer(status.state == VpnState.CONNECTED, status.connectedAtEpochMs)

        // One crisp vibrate + subtle shake/pop feedback when transitioning INTO Connected
        if (lastRenderedVpnState != null &&
            lastRenderedVpnState != VpnState.CONNECTED &&
            status.state == VpnState.CONNECTED
        ) {
            triggerConnectedFeedback()
        }
        lastRenderedVpnState = status.state
    }

    private fun triggerConnectedFeedback() {
        // Tactile one-shot vibration
        runCatching {
            val ctx = context ?: return@runCatching
            val vibrator: Vibrator? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                (ctx.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                ctx.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            }
            if (vibrator?.hasVibrator() == true) {
                vibrator.vibrate(VibrationEffect.createOneShot(70L, VibrationEffect.DEFAULT_AMPLITUDE))
            }
        }

        // Crisp micro-shake + gentle scale pop on the connect button
        val target = binding.connectButtonContainer
        target.animate().cancel()
        target.translationX = 0f
        val d = resources.displayMetrics.density
        val shake = android.animation.ObjectAnimator.ofFloat(
            target,
            View.TRANSLATION_X,
            0f, -10f * d, 10f * d, -7f * d, 7f * d, -3f * d, 0f
        ).apply { duration = 360L }
        shake.start()
        target.scaleX = 0.96f
        target.scaleY = 0.96f
        target.animate().scaleX(1f).scaleY(1f).setDuration(260L).start()
    }

    private fun updateTimer(isConnected: Boolean, connectedAtMs: Long?) {
        if (!isConnected || connectedAtMs == null) {
            timerJob?.cancel()
            timerJob = null
            binding.tvStatDuration.text = "00:00:00"
            return
        }
        if (timerJob?.isActive == true) return
        timerJob = viewLifecycleOwner.lifecycleScope.launch {
            while (true) {
                val elapsedSec = ((System.currentTimeMillis() - connectedAtMs) / 1000L).coerceAtLeast(0L)
                val hours = elapsedSec / 3600L
                val minutes = (elapsedSec % 3600L) / 60L
                val seconds = elapsedSec % 60L
                binding.tvStatDuration.text = String.format(
                    Locale.US,
                    "%02d:%02d:%02d",
                    hours,
                    minutes,
                    seconds
                )
                delay(1000L)
            }
        }
    }

    private fun maybeShowUpdateDialog(
        minVersionCode: Int,
        latestVersionName: String,
        updateApkUrl: String
    ) {
        if (updateDialogShown || !isAdded) return
        val needsForceUpdate = BuildConfig.VERSION_CODE < minVersionCode
        val hasOptionalUpdate = isNewerVersion(latestVersionName, BuildConfig.VERSION_NAME)
        if (!needsForceUpdate && !hasOptionalUpdate) return
        if (updateApkUrl.isBlank()) return
        updateDialogShown = true
        val act = requireActivity()
        val versionLabel = latestVersionName.ifBlank { "latest" }
        MaterialAlertDialogBuilder(act)
            .setTitle(R.string.update_title)
            .setMessage(getString(R.string.update_message, versionLabel))
            .setCancelable(!needsForceUpdate)
            .setPositiveButton(R.string.update_now) { _, _ ->
                InAppUpdater.downloadAndInstall(
                    activity = act,
                    scope = act.lifecycleScope,
                    apkUrl = updateApkUrl,
                    versionLabel = versionLabel
                )
            }
            .apply {
                if (!needsForceUpdate) {
                    setNegativeButton(R.string.update_later, null)
                }
            }
            .show()
    }

    private fun isNewerVersion(remote: String, local: String): Boolean {
        if (remote.isBlank() || remote == local) return false
        val rParts = remote.split(".").mapNotNull { it.toIntOrNull() }
        val lParts = local.split(".").mapNotNull { it.toIntOrNull() }
        val maxLen = maxOf(rParts.size, lParts.size)
        for (i in 0 until maxLen) {
            val r = rParts.getOrElse(i) { 0 }
            val l = lParts.getOrElse(i) { 0 }
            if (r != l) return r > l
        }
        return false
    }

    override fun onDestroyView() {
        timerJob?.cancel()
        timerJob = null
        super.onDestroyView()
        _binding = null
    }
}
