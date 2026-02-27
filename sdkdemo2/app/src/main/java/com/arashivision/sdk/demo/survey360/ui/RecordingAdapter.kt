package com.arashivision.sdk.demo.survey360.ui

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.arashivision.sdk.demo.databinding.ItemRecordingBinding
import com.arashivision.sdk.demo.survey360.data.RecordingEntity
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class RecordingAdapter(
    private val onUploadClicked: (RecordingEntity) -> Unit,
    private val onDeleteClicked: (RecordingEntity) -> Unit
) : RecyclerView.Adapter<RecordingAdapter.RecordingVH>() {
    private val data = mutableListOf<RecordingEntity>()
    private val dateFormat = SimpleDateFormat("dd MMM yyyy, HH:mm:ss", Locale.getDefault())

    fun submit(list: List<RecordingEntity>) {
        data.clear()
        data.addAll(list)
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecordingVH {
        val inflater = LayoutInflater.from(parent.context)
        return RecordingVH(ItemRecordingBinding.inflate(inflater, parent, false))
    }

    override fun getItemCount(): Int = data.size

    override fun onBindViewHolder(holder: RecordingVH, position: Int) = holder.bind(data[position])

    inner class RecordingVH(private val binding: ItemRecordingBinding) : RecyclerView.ViewHolder(binding.root) {
        fun bind(item: RecordingEntity) {
            binding.tvFileName.text = item.fileName
            binding.tvCaptureTime.text = dateFormat.format(Date(item.capturedAtEpochMs))
            binding.tvUploadStatus.text = if (item.uploaded) "Uploaded" else "Pending"
            binding.btnUpload.isEnabled = !item.uploaded
            binding.btnUpload.setOnClickListener { onUploadClicked(item) }
            binding.btnDelete.setOnClickListener { onDeleteClicked(item) }
        }
    }
}
