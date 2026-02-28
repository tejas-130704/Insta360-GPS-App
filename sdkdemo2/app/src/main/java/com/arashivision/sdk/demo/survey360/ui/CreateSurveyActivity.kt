package com.arashivision.sdk.demo.survey360.ui

import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.arashivision.sdk.demo.databinding.ActivityCreateSurveyBinding
import com.arashivision.sdk.demo.survey360.core.SessionManager
import com.arashivision.sdk.demo.survey360.data.Survey360Database
import com.arashivision.sdk.demo.survey360.data.SurveyEntity
import kotlinx.coroutines.launch

class CreateSurveyActivity : AppCompatActivity() {
    private lateinit var binding: ActivityCreateSurveyBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityCreateSurveyBinding.inflate(layoutInflater)
        setContentView(binding.root)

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
}
