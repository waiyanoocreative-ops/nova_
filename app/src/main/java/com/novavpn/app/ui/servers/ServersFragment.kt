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
    private var currentFilter: ProtocolFilter = ProtocolFilter.ALL

    private enum class ProtocolFilter { ALL, UDP, TCP }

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
            viewModel.selectServer(server)
            Toast.makeText(
                requireContext(),
                getString(R.string.servers_selected_toast, server.name),
                Toast.LENGTH_SHORT
            ).show()
            (activity as? MainActivity)?.openHomeTab()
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

        binding.chipGroupProtocol.setOnCheckedStateChangeListener { _, checkedIds ->
            currentFilter = when (checkedIds.firstOrNull()) {
                R.id.chipUdp -> ProtocolFilter.UDP
                R.id.chipTcp -> ProtocolFilter.TCP
                else -> ProtocolFilter.ALL
            }
            applyFilterAndRender(viewModel.uiState.value)
        }

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.uiState.collect { state ->
                    applyFilterAndRender(state)
                    state.lastRefreshMessage?.let { msg ->
                        Toast.makeText(requireContext(), msg, Toast.LENGTH_SHORT).show()
                        viewModel.clearRefreshMessage()
                    }
                }
            }
        }
    }

    private fun applyFilterAndRender(state: MainUiState) {
        binding.swipeRefresh.isRefreshing = state.isRefreshing
        binding.btnRefresh.isEnabled = !state.isRefreshing && !state.isPinging
        binding.btnPing.isEnabled = !state.isPinging && !state.isRefreshing && state.servers.isNotEmpty()
        binding.btnPing.text = getString(
            if (state.isPinging) R.string.pinging_servers else R.string.ping_servers
        )

        val subtitleRes = when (state.serverSource) {
            ServerSource.REMOTE -> R.string.servers_subtitle_remote
            ServerSource.CACHE -> R.string.servers_subtitle_cache
            ServerSource.SEED -> R.string.servers_subtitle_seed
        }
        binding.tvServersSubtitle.text = getString(subtitleRes, state.servers.size)

        val filtered = when (currentFilter) {
            ProtocolFilter.ALL -> state.servers
            ProtocolFilter.UDP -> state.servers.filter { it.isUdp }
            ProtocolFilter.TCP -> state.servers.filter { !it.isUdp }
        }

        adapter.setSelectedServerId(state.selectedServer?.id)
        adapter.submitList(filtered)
        binding.tvEmpty.visibility = if (filtered.isEmpty()) View.VISIBLE else View.GONE
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}
