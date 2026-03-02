package com.survey.s2p.ui.capture.adapter

import com.survey.s2p.base.BaseAdapter
import com.survey.s2p.databinding.ItemCaptureModeBinding

class CaptureModeAdapter : BaseAdapter<ItemCaptureModeBinding, String>() {

    override fun bind(binding: ItemCaptureModeBinding, data: String, position: Int) {
        binding.tvName.text = data
    }
}
