package com.novavpn.app.ui.servers

import android.graphics.drawable.GradientDrawable
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.novavpn.app.R
import com.novavpn.app.data.CountryFlags
import com.novavpn.app.data.VpnServer
import com.novavpn.app.databinding.ItemServerBinding

class ServerAdapter(
    private val onServerClick: (VpnServer) -> Unit
) : ListAdapter<VpnServer, ServerAdapter.ServerViewHolder>(DiffCallback) {

    private var selectedId: String? = null

    fun setSelectedServerId(id: String?) {
        if (selectedId == id) return
        selectedId = id
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ServerViewHolder {
        val binding = ItemServerBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false
        )
        return ServerViewHolder(binding)
    }

    override fun onBindViewHolder(holder: ServerViewHolder, position: Int) {
        val server = getItem(position)
        holder.bind(server, server.id == selectedId, onServerClick)
    }

    class ServerViewHolder(
        private val binding: ItemServerBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(
            server: VpnServer,
            isSelected: Boolean,
            onServerClick: (VpnServer) -> Unit
        ) {
            val ctx = binding.root.context
            binding.tvCountryCode.text = CountryFlags.toEmoji(server.countryShort)
            binding.tvCountryName.text = server.countryLong
            binding.tvPinnedBadge.visibility = if (server.pinned) View.VISIBLE else View.GONE

            binding.tvProtocolBadge.text = server.protocolLabel
            val badgeBg = ContextCompat.getColor(
                ctx,
                if (server.isUdp) R.color.nova_udp_badge_bg else R.color.nova_tcp_badge_bg
            )
            val badgeText = ContextCompat.getColor(
                ctx,
                if (server.isUdp) R.color.nova_udp_badge_text else R.color.nova_tcp_badge_text
            )
            (binding.tvProtocolBadge.background.mutate() as? GradientDrawable)?.setColor(badgeBg)
            binding.tvProtocolBadge.setTextColor(badgeText)

            val pingStr = server.pingMs?.let { ctx.getString(R.string.ping_ms_format, it) }
                ?: ctx.getString(R.string.value_dash)
            val speedStr = ctx.getString(R.string.speed_mbps_format, server.speedMbps)
            binding.tvMetrics.text = "$pingStr · $speedStr"

            binding.ivSelected.visibility = if (isSelected) View.VISIBLE else View.INVISIBLE
            binding.cardServer.strokeColor = ContextCompat.getColor(
                ctx,
                if (isSelected) R.color.nova_primary else R.color.nova_outline
            )

            binding.root.setOnClickListener { onServerClick(server) }
        }
    }

    private object DiffCallback : DiffUtil.ItemCallback<VpnServer>() {
        override fun areItemsTheSame(oldItem: VpnServer, newItem: VpnServer): Boolean =
            oldItem.id == newItem.id

        override fun areContentsTheSame(oldItem: VpnServer, newItem: VpnServer): Boolean =
            oldItem == newItem
    }
}
