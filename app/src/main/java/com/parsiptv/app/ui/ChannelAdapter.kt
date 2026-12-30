package com.parsiptv.app.ui

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import coil.dispose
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

    override fun onViewRecycled(holder: ChannelViewHolder) {
        super.onViewRecycled(holder)
        holder.clearLogo()
    }

    class ChannelViewHolder(
        private val binding: ItemChannelBinding,
        private val onChannelClick: (Channel) -> Unit
    ) : RecyclerView.ViewHolder(binding.root) {

        fun clearLogo() {
            binding.ivChannelLogo.dispose()
            binding.ivChannelLogo.tag = null
            binding.ivChannelLogo.setImageDrawable(null)
        }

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

            // Cancel any in-flight Coil load from a recycled ViewHolder before binding this channel
            binding.ivChannelLogo.dispose()
            val logoKey = "${channel.mediaSection}|${channel.number}|${channel.name}|${channel.logoUrl}"
            binding.ivChannelLogo.tag = logoKey

            val badge = LogoBadgeGenerator.getDrawable(binding.root.context, channel)
            binding.ivChannelLogo.setImageDrawable(badge)

            val url = channel.logoUrl.trim()
            if (url.isNotEmpty()) {
                binding.ivChannelLogo.load(url) {
                    crossfade(false)
                    placeholder(badge)
                    error(badge)
                    fallback(badge)
                    target(
                        onStart = { placeholderDrawable ->
                            if (binding.ivChannelLogo.tag == logoKey) {
                                binding.ivChannelLogo.setImageDrawable(placeholderDrawable ?: badge)
                            }
                        },
                        onSuccess = { result ->
                            if (binding.ivChannelLogo.tag == logoKey) {
                                binding.ivChannelLogo.setImageDrawable(result)
                            }
                        },
                        onError = { errorDrawable ->
                            if (binding.ivChannelLogo.tag == logoKey) {
                                binding.ivChannelLogo.setImageDrawable(errorDrawable ?: badge)
                            }
                        }
                    )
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
            return oldItem.mediaSection == newItem.mediaSection &&
                oldItem.number == newItem.number &&
                oldItem.streamUrl == newItem.streamUrl
        }

        override fun areContentsTheSame(oldItem: Channel, newItem: Channel): Boolean {
            return oldItem == newItem
        }
    }
}
