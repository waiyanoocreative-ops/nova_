package com.novavpn.app.ui.home

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.widget.ImageViewCompat
import androidx.fragment.app.Fragment
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.novavpn.app.BuildConfig
import com.novavpn.app.MainActivity
import com.novavpn.app.MainUiState
import com.novavpn.app.MainViewModel
import com.novavpn.app.R
import com.novavpn.app.data.CountryFlags
import com.novavpn.app.data.ServerQuality
import com.novavpn.app.databinding.FragmentHomeBinding
import com.novavpn.app.vpn.VpnState
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Locale

class HomeFragment : Fragment() {

    private var _binding: FragmentHomeBinding? = null
    private val binding get() = _binding!!
    private val viewModel: MainViewModel by activityViewModels()
    private var timerJob: Job? = null
    private var updateDialogShown = false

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

        binding.connectButtonContainer.setOnClickListener {
            val currentState = viewModel.uiState.value.vpnStatus.state
            if (currentState == VpnState.CONNECTED || currentState == VpnState.CONNECTING) {
                viewModel.connectSelectedOrDisconnect()
            } else {
                startConnectFlow()
            }
        }

        binding.cardSelectedServer.setOnClickListener {
            (activity as? MainActivity)?.openServersTab()
        }

        binding.btnDismissAnnouncement.setOnClickListener {
            viewModel.dismissAnnouncement()
        }

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.uiState.collect { state ->
                    renderState(state)
                }
            }
        }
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
        viewModel.adManager.showConnectInterstitialIfReady(act) {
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

        // In-app Update Available popup (Admin Panel controlled via minVersionCode / latestVersionName)
        maybeShowUpdateDialog(state.appConfig.minVersionCode, state.appConfig.latestVersionName)

        // Banner ad placeholder slot (Admin controlled)
        if (viewModel.adManager.isBannerEnabled()) {
            binding.adBannerContainer.visibility = View.VISIBLE
            viewModel.adManager.attachBanner(binding.adBannerContainer)
        } else {
            binding.adBannerContainer.visibility = View.GONE
        }

        // Selected server: clean flag + country + color-coded speed
        val server = state.selectedServer
        if (server != null) {
            binding.tvSelectedCode.text = CountryFlags.toEmoji(server.countryShort)
            binding.tvSelectedServerName.text = server.displayCountryName
            binding.tvSelectedServerMeta.text = getString(R.string.speed_mbps_format, server.speedMbps)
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
            binding.tvSelectedCode.text = "🌐"
            binding.tvSelectedServerName.text = getString(R.string.no_server_selected)
            binding.tvSelectedServerMeta.text = getString(R.string.value_dash)
            binding.tvSelectedServerMeta.setTextColor(ContextCompat.getColor(ctx, R.color.nova_text_secondary))
            binding.viewSelectedSignalDot.visibility = View.GONE
        }

        // Connection status & live speed
        val status = state.vpnStatus
        val (accentColorRes, titleRes, hintText) = when (status.state) {
            VpnState.DISCONNECTED -> Triple(
                R.color.nova_primary,
                R.string.status_disconnected,
                getString(R.string.status_hint_disconnected)
            )
            VpnState.CONNECTING -> Triple(
                R.color.nova_connecting,
                R.string.status_connecting,
                status.message ?: getString(R.string.status_hint_connecting)
            )
            VpnState.CONNECTED -> Triple(
                R.color.nova_connected,
                R.string.status_connected,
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
            if (status.state == VpnState.DISCONNECTED) {
                ContextCompat.getColor(ctx, R.color.nova_text_primary)
            } else {
                accentColor
            }
        )
        binding.tvStatusHint.text = hintText

        if (status.state == VpnState.CONNECTED) {
            binding.tvDownloadSpeed.text = CountryFlags.formatSpeed(status.speedInBytesPerSec)
            binding.tvUploadSpeed.text = CountryFlags.formatSpeed(status.speedOutBytesPerSec)
        } else {
            binding.tvDownloadSpeed.text = "0 B/s"
            binding.tvUploadSpeed.text = "0 B/s"
        }

        (binding.connectRing.background.mutate() as? GradientDrawable)?.setStroke(
            (3 * resources.displayMetrics.density).toInt(),
            accentColor
        )
        (binding.connectGlow.background.mutate() as? GradientDrawable)?.setColor(
            (accentColor and 0x00FFFFFF) or 0x26000000
        )
        ImageViewCompat.setImageTintList(
            binding.ivPowerIcon,
            ColorStateList.valueOf(accentColor)
        )

        updateTimer(status.state == VpnState.CONNECTED, status.connectedAtEpochMs)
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

    private fun maybeShowUpdateDialog(minVersionCode: Int, latestVersionName: String) {
        if (updateDialogShown || !isAdded) return
        val needsForceUpdate = BuildConfig.VERSION_CODE < minVersionCode
        val hasOptionalUpdate = isNewerVersion(latestVersionName, BuildConfig.VERSION_NAME)
        if (!needsForceUpdate && !hasOptionalUpdate) return
        updateDialogShown = true
        val ctx = requireContext()
        MaterialAlertDialogBuilder(ctx)
            .setTitle(R.string.update_title)
            .setMessage(getString(R.string.update_message, latestVersionName.ifBlank { "latest" }))
            .setCancelable(!needsForceUpdate)
            .setPositiveButton(R.string.update_now) { _, _ ->
                runCatching {
                    startActivity(
                        Intent(
                            Intent.ACTION_VIEW,
                            Uri.parse("https://github.com/waiyanoocreative-ops/nova_/releases/latest")
                        )
                    )
                }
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
