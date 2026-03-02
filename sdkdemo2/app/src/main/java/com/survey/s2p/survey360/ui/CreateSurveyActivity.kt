package com.survey.s2p.survey360.ui

import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.widget.FrameLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.survey.s2p.R
import com.survey.s2p.databinding.ActivityCreateSurveyBinding
import com.survey.s2p.survey360.core.SessionManager
import com.survey.s2p.survey360.data.Survey360Database
import com.survey.s2p.survey360.data.SurveyEntity
import kotlinx.coroutines.launch

class CreateSurveyActivity : AppCompatActivity() {
    private lateinit var binding: ActivityCreateSurveyBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityCreateSurveyBinding.inflate(layoutInflater)
        setContentView(binding.root)
        addPoweredByFooter()

        binding.btnBack.setOnClickListener { finish() }
        binding.btnSaveSurvey.setOnClickListener { saveSurvey() }
    }

    private fun saveSurvey() {
        val area = binding.etArea.text.toString().trim()
        val district = binding.etDistrict.text.toString().trim()
        val pin = binding.etPinCode.text.toString().trim()
        val state = binding.etState.text.toString().trim()
        if (area.isBlank() || district.isBlank() || pin.isBlank() || state.isBlank()) {
            binding.tvError.text = "Please fill all fields"
            return
        }

        lifecycleScope.launch {
            Survey360Database.get().surveyDao().insert(
                SurveyEntity(
                    areaName = area,
                    district = district,
                    pinCode = pin,
                    state = state,
                    surveyorName = SessionManager.userName(),
                    createdAtEpochMs = System.currentTimeMillis()
                )
            )
            setResult(RESULT_OK)
            finish()
        }
    }

    private fun addPoweredByFooter() {
        val contentView = findViewById<android.view.ViewGroup>(android.R.id.content)
        val footer = TextView(this).apply {
            text = getString(R.string.powered_by_footer)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setTextColor(0x99FFFFFF.toInt())
            gravity = Gravity.CENTER
            setPadding(0, dp(4), 0, dp(6))
        }
        val params = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM
        )
        contentView.addView(footer, params)
    }

    private fun dp(v: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()
}
