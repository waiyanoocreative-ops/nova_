package com.novavpn.app.ui.settings

import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.novavpn.app.BuildConfig
import com.novavpn.app.MainViewModel
import com.novavpn.app.R
import com.novavpn.app.data.DnsProvider
import com.novavpn.app.databinding.FragmentSettingsBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class SettingsFragment : Fragment() {

    private var _binding: FragmentSettingsBinding? = null
    private val binding get() = _binding!!
    private val viewModel: MainViewModel by activityViewModels()
    private var isUpdatingUi = false

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentSettingsBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        binding.tvVersion.text = getString(
            R.string.settings_version_format,
            BuildConfig.VERSION_NAME,
            BuildConfig.VERSION_CODE
        )
        binding.tvEngineDesc.text =
            "${viewModel.vpnEngine.engineName} · vpn/vpn auth & legacy CBC cipher fallback active"

        binding.rgDns.setOnCheckedChangeListener { _, checkedId ->
            if (isUpdatingUi) return@setOnCheckedChangeListener
            val provider = when (checkedId) {
                R.id.rbCloudflare -> DnsProvider.CLOUDFLARE
                R.id.rbGoogle -> DnsProvider.GOOGLE
                R.id.rbQuad9 -> DnsProvider.QUAD9
                else -> return@setOnCheckedChangeListener
            }
            viewModel.setDnsProvider(provider)
        }

        binding.switchPreferUdp.setOnCheckedChangeListener { _, isChecked ->
            if (!isUpdatingUi) viewModel.setPreferUdp(isChecked)
        }

        binding.switchBypassLan.setOnCheckedChangeListener { _, isChecked ->
            if (!isUpdatingUi) viewModel.setBypassLan(isChecked)
        }

        binding.switchAutoReconnect.setOnCheckedChangeListener { _, isChecked ->
            if (!isUpdatingUi) viewModel.setAutoReconnect(isChecked)
        }

        binding.switchSplitTunnel.setOnCheckedChangeListener { _, isChecked ->
            if (!isUpdatingUi) viewModel.setSplitTunnelingEnabled(isChecked)
        }

        binding.btnPickSplitApps.setOnClickListener {
            showSplitTunnelAppPicker()
        }

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.uiState.collect { state ->
                    isUpdatingUi = true
                    val radioId = when (state.settings.dnsProvider) {
                        DnsProvider.CLOUDFLARE -> R.id.rbCloudflare
                        DnsProvider.GOOGLE -> R.id.rbGoogle
                        DnsProvider.QUAD9 -> R.id.rbQuad9
                    }
                    if (binding.rgDns.checkedRadioButtonId != radioId) {
                        binding.rgDns.check(radioId)
                    }
                    binding.switchPreferUdp.isChecked = state.settings.preferUdp
                    binding.switchBypassLan.isChecked = state.settings.bypassLan
                    binding.switchAutoReconnect.isChecked = state.settings.autoReconnect
                    binding.switchSplitTunnel.isChecked = state.settings.splitTunnelingEnabled
                    binding.btnPickSplitApps.isVisible = state.settings.splitTunnelingEnabled
                    val count = state.settings.splitTunnelPackages.size
                    binding.btnPickSplitApps.text = getString(R.string.split_tunnel_pick_apps, count)

                    binding.tvAdsStatus.text = getString(
                        if (state.appConfig.ads.enabled) {
                            R.string.settings_ads_desc_on
                        } else {
                            R.string.settings_ads_desc_off
                        }
                    )
                    isUpdatingUi = false
                }
            }
        }
    }

    private fun showSplitTunnelAppPicker() {
        val ctx = requireContext()
        val pm = ctx.packageManager
        val selfPkg = ctx.packageName
        val currentSelected = viewModel.uiState.value.settings.splitTunnelPackages.toMutableSet()

        viewLifecycleOwner.lifecycleScope.launch {
            val apps = withContext(Dispatchers.IO) {
                @Suppress("DEPRECATION")
                pm.getInstalledApplications(PackageManager.GET_META_DATA)
                    .filter { app ->
                        app.packageName != selfPkg &&
                            (app.flags and ApplicationInfo.FLAG_SYSTEM) == 0
                    }
                    .map { app ->
                        val label = pm.getApplicationLabel(app).toString()
                        label to app.packageName
                    }
                    .sortedBy { it.first.lowercase() }
            }

            if (!isAdded) return@launch
            if (apps.isEmpty()) {
                MaterialAlertDialogBuilder(ctx)
                    .setTitle(R.string.settings_split_tunnel_title)
                    .setMessage(R.string.split_tunnel_no_apps)
                    .setPositiveButton(android.R.string.ok, null)
                    .show()
                return@launch
            }

            val labels = apps.map { it.first }.toTypedArray()
            val checked = BooleanArray(apps.size) { index ->
                currentSelected.contains(apps[index].second)
            }

            MaterialAlertDialogBuilder(ctx)
                .setTitle(R.string.split_tunnel_dialog_title)
                .setMultiChoiceItems(labels, checked) { _, which, isChecked ->
                    val pkg = apps[which].second
                    if (isChecked) currentSelected.add(pkg) else currentSelected.remove(pkg)
                }
                .setPositiveButton(R.string.save) { _, _ ->
                    viewModel.setSplitTunnelPackages(currentSelected)
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}
