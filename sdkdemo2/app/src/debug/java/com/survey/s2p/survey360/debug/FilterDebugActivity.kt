package com.survey.s2p.survey360.debug

import android.os.Bundle
import android.widget.Button
import android.widget.Switch
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.survey.s2p.R
import com.survey.s2p.survey360.core.FilterDebugSettings
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class FilterDebugActivity : AppCompatActivity() {
    private lateinit var gpsSwitch: Switch
    private lateinit var imuSwitch: Switch
    private lateinit var statsText: TextView
    private lateinit var verdictText: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_filter_debug)

        gpsSwitch = findViewById(R.id.switch_gps_filter)
        imuSwitch = findViewById(R.id.switch_imu_filter)
        statsText = findViewById(R.id.tv_stats)
        verdictText = findViewById(R.id.tv_verdict)
        val acceptButton: Button = findViewById(R.id.btn_accept)
        val rejectButton: Button = findViewById(R.id.btn_reject)
        val refreshButton: Button = findViewById(R.id.btn_refresh)

        gpsSwitch.isChecked = FilterDebugSettings.gpsFilterEnabled
        imuSwitch.isChecked = FilterDebugSettings.imuFilterEnabled
        gpsSwitch.setOnCheckedChangeListener { _, isChecked ->
            FilterDebugSettings.gpsFilterEnabled = isChecked
        }
        imuSwitch.setOnCheckedChangeListener { _, isChecked ->
            FilterDebugSettings.imuFilterEnabled = isChecked
        }

        acceptButton.setOnClickListener {
            FilterDebugSettings.lastVerdict = "ACCEPTED @ ${nowString()}"
            refresh()
        }
        rejectButton.setOnClickListener {
            FilterDebugSettings.lastVerdict = "REJECTED @ ${nowString()}"
            refresh()
        }
        refreshButton.setOnClickListener {
            refresh()
        }

        refresh()
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    private fun refresh() {
        val stats = FilterDebugSettings.snapshot()
        statsText.text = buildString {
            append("GPS accepted: ${stats["gpsAccepted"] ?: 0}\n")
            append("GPS rejected: ${stats["gpsRejected"] ?: 0}\n")
            append("IMU accepted: ${stats["imuAccepted"] ?: 0}\n")
            append("IMU rejected: ${stats["imuRejected"] ?: 0}")
        }
        verdictText.text = "Verdict: ${FilterDebugSettings.lastVerdict}"
    }

    private fun nowString(): String {
        return SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
    }
}
