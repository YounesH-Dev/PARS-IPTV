package com.parsiptv.app.ui

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import coil.load
import com.parsiptv.app.databinding.ItemChannelBinding
import com.parsiptv.app.epg.ChannelEpg
import com.parsiptv.app.model.Channel

class ChannelAdapter(
    private val onChannelClick: (Channel) -> Unit
) : ListAdapter<Channel, ChannelAdapter.ChannelViewHolder>(DiffCallback) {

    private var epgMap: Map<String, ChannelEpg> = emptyMap()

    fun updateEpgMap(newMap: Map<String, ChannelEpg>) {
        epgMap = newMap
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ChannelViewHolder {
        val binding = ItemChannelBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false
        )
        return ChannelViewHolder(binding, onChannelClick)
    }

    override fun onBindViewHolder(holder: ChannelViewHolder, position: Int) {
        val channel = getItem(position)
        holder.bind(channel, if (channel.isRadio) null else epgMap[channel.tvgId])
    }

    class ChannelViewHolder(
        private val binding: ItemChannelBinding,
        private val onChannelClick: (Channel) -> Unit
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(channel: Channel, epg: ChannelEpg?) {
            binding.tvChannelName.text = channel.name
            binding.tvChannelGroup.text = channel.group
            binding.tvChannelNumber.text = toPersianDigits(channel.number.toString())

            val nowProgram = epg?.currentProgram()
            if (nowProgram != null) {
                binding.tvChannelEpgNow.visibility = View.VISIBLE
                binding.tvChannelEpgNow.text = "● ${nowProgram.title}"
            } else {
                binding.tvChannelEpgNow.visibility = View.GONE
            }

            val badge = LogoBadgeGenerator.getDrawable(binding.root.context, channel)
            if (channel.logoUrl.isBlank()) {
                binding.ivChannelLogo.setImageDrawable(badge)
            } else {
                binding.ivChannelLogo.load(channel.logoUrl) {
                    placeholder(badge)
                    error(badge)
                    fallback(badge)
                }
            }

            binding.root.setOnClickListener {
                onChannelClick(channel)
            }
        }

        private fun toPersianDigits(input: String): String {
            val persianDigits = charArrayOf('۰', '۱', '۲', '۳', '۴', '۵', '۶', '۷', '۸', '۹')
            return buildString(input.length) {
                for (ch in input) {
                    if (ch in '0'..'9') append(persianDigits[ch - '0']) else append(ch)
                }
            }
        }
    }

    private object DiffCallback : DiffUtil.ItemCallback<Channel>() {
        override fun areItemsTheSame(oldItem: Channel, newItem: Channel): Boolean {
            return oldItem.isRadio == newItem.isRadio &&
                oldItem.number == newItem.number &&
                oldItem.streamUrl == newItem.streamUrl
        }

        override fun areContentsTheSame(oldItem: Channel, newItem: Channel): Boolean {
            return oldItem == newItem
        }
    }
}
