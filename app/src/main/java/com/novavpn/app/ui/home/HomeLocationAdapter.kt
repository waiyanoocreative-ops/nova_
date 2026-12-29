package com.novavpn.app.ui.home

import android.content.res.ColorStateList
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.RecyclerView
import com.novavpn.app.R
import com.novavpn.app.data.CountryFlags
import com.novavpn.app.data.VpnServer
import com.novavpn.app.databinding.ItemHomeLocationBinding

sealed class HomeLocationItem {
    data object More : HomeLocationItem()
    data class Country(val server: VpnServer, val isSelected: Boolean, val isConnected: Boolean) : HomeLocationItem()
}

class HomeLocationAdapter(
    private val onServerClick: (VpnServer) -> Unit,
    private val onMoreClick: () -> Unit
) : RecyclerView.Adapter<HomeLocationAdapter.ViewHolder>() {

    private val items = mutableListOf<HomeLocationItem>()

    fun submitItems(newItems: List<HomeLocationItem>) {
        items.clear()
        items.addAll(newItems)
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val binding = ItemHomeLocationBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false
        )
        return ViewHolder(binding)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        holder.bind(items[position], onServerClick, onMoreClick)
    }

    override fun getItemCount(): Int = items.size

    class ViewHolder(
        private val binding: ItemHomeLocationBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(
            item: HomeLocationItem,
            onServerClick: (VpnServer) -> Unit,
            onMoreClick: () -> Unit
        ) {
            val ctx = binding.root.context
            when (item) {
                HomeLocationItem.More -> {
                    val lp = binding.cardHomeLocation.layoutParams
                    lp.width = (86 * ctx.resources.displayMetrics.density).toInt()
                    binding.cardHomeLocation.layoutParams = lp
                    binding.layoutMore.visibility = View.VISIBLE
                    binding.layoutCountry.visibility = View.GONE
                    binding.cardHomeLocation.setCardBackgroundColor(
                        ContextCompat.getColor(ctx, R.color.nova_surface)
                    )
                    binding.cardHomeLocation.strokeColor = ContextCompat.getColor(ctx, R.color.nova_outline)
                    binding.cardHomeLocation.strokeWidth = (1 * ctx.resources.displayMetrics.density).toInt()
                    binding.root.setOnClickListener { onMoreClick() }
                }

                is HomeLocationItem.Country -> {
                    val lp = binding.cardHomeLocation.layoutParams
                    lp.width = (148 * ctx.resources.displayMetrics.density).toInt()
                    binding.cardHomeLocation.layoutParams = lp
                    binding.layoutMore.visibility = View.GONE
                    binding.layoutCountry.visibility = View.VISIBLE

                    binding.tvCardFlag.text = CountryFlags.toEmoji(item.server.countryShort)
                    binding.tvCardCountry.text = item.server.displayCountryName

                    if (item.isSelected) {
                        binding.cardHomeLocation.setCardBackgroundColor(
                            ContextCompat.getColor(ctx, R.color.nova_primary)
                        )
                        binding.cardHomeLocation.strokeWidth = 0
                        binding.tvCardLabel.setTextColor(
                            ContextCompat.getColor(ctx, R.color.nova_lime_card_subtext)
                        )
                        binding.tvCardCountry.setTextColor(
                            ContextCompat.getColor(ctx, R.color.nova_lime_card_text)
                        )
                        binding.tvCardBadge.visibility = View.VISIBLE
                        binding.tvCardBadge.text = if (item.isConnected) "• Connected" else "• Selected"
                        binding.tvCardFlag.backgroundTintList = ColorStateList.valueOf(
                            ContextCompat.getColor(ctx, R.color.nova_lime_card_badge_bg)
                        )
                    } else {
                        binding.cardHomeLocation.setCardBackgroundColor(
                            ContextCompat.getColor(ctx, R.color.nova_surface)
                        )
                        binding.cardHomeLocation.strokeColor = ContextCompat.getColor(ctx, R.color.nova_outline)
                        binding.cardHomeLocation.strokeWidth = (1 * ctx.resources.displayMetrics.density).toInt()
                        binding.tvCardLabel.setTextColor(
                            ContextCompat.getColor(ctx, R.color.nova_text_secondary)
                        )
                        binding.tvCardCountry.setTextColor(
                            ContextCompat.getColor(ctx, R.color.nova_text_primary)
                        )
                        binding.tvCardBadge.visibility = View.GONE
                        binding.tvCardFlag.backgroundTintList = null
                    }

                    binding.root.setOnClickListener { onServerClick(item.server) }
                }
            }
        }
    }
}
