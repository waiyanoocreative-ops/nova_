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
            viewModel.selectServer(server)
            Toast.makeText(
                requireContext(),
                getString(R.string.servers_selected_toast, server.countryLong),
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

        binding.cardAutoFastest.setOnClickListener {
            val fastest = viewModel.uiState.value.servers.firstOrNull() ?: return@setOnClickListener
            viewModel.selectServer(fastest)
            Toast.makeText(
                requireContext(),
                getString(R.string.servers_selected_toast, "${fastest.countryLong} (Auto Fastest)"),
                Toast.LENGTH_SHORT
            ).show()
            (activity as? MainActivity)?.openHomeTab()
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

        val subtitleRes = when (state.serverSource) {
            ServerSource.REMOTE -> R.string.servers_subtitle_remote
            ServerSource.CACHE -> R.string.servers_subtitle_cache
            ServerSource.SEED -> R.string.servers_subtitle_seed
        }
        binding.tvServersSubtitle.text = getString(subtitleRes, state.servers.size)

        adapter.setSelectedServerId(state.selectedServer?.id)
        adapter.submitList(state.servers)
        binding.tvEmpty.visibility = if (state.servers.isEmpty()) View.VISIBLE else View.GONE
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}
