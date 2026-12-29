package com.novavpn.app.ui.servers

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.fragment.app.Fragment
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import com.novavpn.app.MainActivity
import com.novavpn.app.MainUiState
import com.novavpn.app.MainViewModel
import com.novavpn.app.R
import com.novavpn.app.data.ServerSource
import com.novavpn.app.databinding.FragmentServersBinding
import kotlinx.coroutines.launch

class ServersFragment : Fragment() {

    private var _binding: FragmentServersBinding? = null
    private val binding get() = _binding!!
    private val viewModel: MainViewModel by activityViewModels()
    private lateinit var adapter: ServerAdapter

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentServersBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        adapter = ServerAdapter { server ->
            val state = viewModel.uiState.value
            val isActive = state.vpnStatus.state == com.novavpn.app.vpn.VpnState.CONNECTED ||
                state.vpnStatus.state == com.novavpn.app.vpn.VpnState.CONNECTING
            val isDifferent = state.vpnStatus.activeServer?.id != server.id
            val doSelect = {
                val switching = viewModel.selectServer(server, autoSwitchIfActive = true)
                if (isAdded) {
                    val toastRes = if (switching) R.string.servers_switching_toast else R.string.servers_selected_toast
                    Toast.makeText(
                        requireContext(),
                        getString(toastRes, server.displayCountryName),
                        Toast.LENGTH_SHORT
                    ).show()
                    (activity as? MainActivity)?.openHomeTab()
                }
            }
            if (isActive && isDifferent) {
                val act = activity ?: return@ServerAdapter
                viewModel.adManager.showConnectInterstitialIfReady(act) { doSelect() }
            } else {
                doSelect()
            }
        }

        binding.rvServers.layoutManager = LinearLayoutManager(requireContext())
        binding.rvServers.adapter = adapter

        binding.swipeRefresh.setColorSchemeResources(R.color.nova_primary)
        binding.swipeRefresh.setProgressBackgroundColorSchemeResource(R.color.nova_surface_elevated)
        binding.swipeRefresh.setOnRefreshListener {
            viewModel.refreshServers(silent = false)
        }

        binding.btnRefresh.setOnClickListener {
            viewModel.refreshServers(silent = false)
        }

        binding.btnPing.setOnClickListener {
            viewModel.pingAllServers()
        }

        binding.cardAutoFastest.setOnClickListener {
            val state = viewModel.uiState.value
            val fastest = state.servers.firstOrNull() ?: return@setOnClickListener
            val isActive = state.vpnStatus.state == com.novavpn.app.vpn.VpnState.CONNECTED ||
                state.vpnStatus.state == com.novavpn.app.vpn.VpnState.CONNECTING
            val isDifferent = state.vpnStatus.activeServer?.id != fastest.id
            val doSelect = {
                val switching = viewModel.selectServer(fastest, autoSwitchIfActive = true)
                if (isAdded) {
                    val toastRes = if (switching) R.string.servers_switching_toast else R.string.servers_selected_toast
                    Toast.makeText(
                        requireContext(),
                        getString(toastRes, "${fastest.displayCountryName} (Auto Fastest)"),
                        Toast.LENGTH_SHORT
                    ).show()
                    (activity as? MainActivity)?.openHomeTab()
                }
            }
            if (isActive && isDifferent) {
                val act = activity ?: return@setOnClickListener
                viewModel.adManager.showConnectInterstitialIfReady(act) { doSelect() }
            } else {
                doSelect()
            }
        }

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.uiState.collect { state ->
                    renderState(state)
                    state.lastRefreshMessage?.let { msg ->
                        Toast.makeText(requireContext(), msg, Toast.LENGTH_SHORT).show()
                        viewModel.clearRefreshMessage()
                    }
                }
            }
        }
    }

    private fun renderState(state: MainUiState) {
        binding.swipeRefresh.isRefreshing = state.isRefreshing
        binding.btnRefresh.isEnabled = !state.isRefreshing && !state.isPinging
        binding.btnPing.isEnabled = !state.isPinging && !state.isRefreshing && state.servers.isNotEmpty()
        binding.btnPing.text = getString(
            if (state.isPinging) R.string.pinging_servers else R.string.ping_servers
        )

        // Show exactly ONE clean row per country (the fastest server for each country)
        // Backup servers for the same country stay in memory for automatic failover.
        val uniqueCountries = state.servers
            .groupBy { it.countryShort }
            .values
            .map { it.first() }
            .sortedWith(
                compareByDescending<com.novavpn.app.data.VpnServer> { it.pinned }
                    .thenBy { it.quality.sortOrder }
                    .thenByDescending { it.speedMbps }
            )

        val subtitleRes = when (state.serverSource) {
            ServerSource.REMOTE -> R.string.servers_subtitle_remote
            ServerSource.CACHE -> R.string.servers_subtitle_cache
            ServerSource.SEED -> R.string.servers_subtitle_seed
        }
        binding.tvServersSubtitle.text = getString(subtitleRes, uniqueCountries.size)

        // Highlight the country row matching the currently selected server
        val selectedCountryId = state.selectedServer?.let { sel ->
            uniqueCountries.firstOrNull { it.countryShort == sel.countryShort }?.id ?: sel.id
        }
        adapter.setSelectedServerId(selectedCountryId)
        adapter.submitList(uniqueCountries)
        binding.tvEmpty.visibility = if (uniqueCountries.isEmpty()) View.VISIBLE else View.GONE
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}
