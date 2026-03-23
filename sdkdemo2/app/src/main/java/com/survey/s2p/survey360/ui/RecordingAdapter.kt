package com.survey.s2p.survey360.ui

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.survey.s2p.databinding.ItemRecordingBinding
import com.survey.s2p.survey360.data.RecordingEntity
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class RecordingAdapter(
    private val onUploadClicked: (RecordingEntity) -> Unit,
    private val onDeleteClicked: (RecordingEntity) -> Unit
) : RecyclerView.Adapter<RecordingAdapter.RecordingVH>() {
    private val data = mutableListOf<RecordingEntity>()
    private val uploadingIds = mutableSetOf<Long>()
    private val dateFormat = SimpleDateFormat("dd MMM yyyy, HH:mm:ss", Locale.getDefault())

    fun submit(list: List<RecordingEntity>, uploading: Set<Long> = emptySet()) {
        data.clear()
        data.addAll(list)
        uploadingIds.clear()
        uploadingIds.addAll(uploading)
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
            val cameraFileName = item.cameraPath?.substringAfterLast('/')
            binding.tvFileName.text = if (cameraFileName.isNullOrBlank()) {
                item.fileName
            } else {
                "${item.fileName}  (${cameraFileName})"
            }
            val gpsText = if (item.latitude != null && item.longitude != null) {
                "GPS: ${item.latitude}, ${item.longitude}"
            } else {
                "GPS: unavailable"
            }
            binding.tvCaptureTime.text = "${dateFormat.format(Date(item.capturedAtEpochMs))}\n$gpsText"
            val isUploading = uploadingIds.contains(item.id)
            binding.tvUploadStatus.text = when {
                isUploading -> "Uploading..."
                item.uploaded -> "Uploaded"
                else -> "Pending"
            }
            binding.pbUpload.visibility = if (isUploading) View.VISIBLE else View.GONE
            binding.btnUpload.isEnabled = !item.uploaded && !isUploading
            binding.btnDelete.isEnabled = !isUploading
            binding.btnUpload.setOnClickListener { onUploadClicked(item) }
            binding.btnDelete.setOnClickListener { onDeleteClicked(item) }
        }
    }
}
