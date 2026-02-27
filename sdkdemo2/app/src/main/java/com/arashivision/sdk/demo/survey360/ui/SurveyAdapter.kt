package com.arashivision.sdk.demo.survey360.ui

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.arashivision.sdk.demo.databinding.ItemSurveyBinding
import com.arashivision.sdk.demo.survey360.data.SurveyEntity
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class SurveyAdapter(
    private val onSurveySelected: (SurveyEntity) -> Unit
) : RecyclerView.Adapter<SurveyAdapter.SurveyVH>() {
    private val data = mutableListOf<SurveyEntity>()
    private val dateFormat = SimpleDateFormat("dd MMM yyyy, HH:mm", Locale.getDefault())

    fun submit(list: List<SurveyEntity>) {
        data.clear()
        data.addAll(list)
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): SurveyVH {
        val inflater = LayoutInflater.from(parent.context)
        return SurveyVH(ItemSurveyBinding.inflate(inflater, parent, false))
    }

    override fun getItemCount(): Int = data.size

    override fun onBindViewHolder(holder: SurveyVH, position: Int) = holder.bind(data[position])

    inner class SurveyVH(private val binding: ItemSurveyBinding) : RecyclerView.ViewHolder(binding.root) {
        fun bind(item: SurveyEntity) {
            binding.tvArea.text = item.areaName
            binding.tvMeta.text = "${item.district}, ${item.state} - ${item.pinCode}"
            binding.tvSurveyDate.text = dateFormat.format(Date(item.createdAtEpochMs))
            binding.root.setOnClickListener { onSurveySelected(item) }
        }
    }
}
