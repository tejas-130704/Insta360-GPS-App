package com.arashivision.sdk.demo.survey360.ui

import android.content.Intent
import android.os.Bundle
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import com.arashivision.sdk.demo.databinding.ActivitySurveyLoginBinding
import com.arashivision.sdk.demo.ext.connectivityManager
import com.arashivision.sdk.demo.survey360.core.SessionManager

class LoginActivity : AppCompatActivity() {
    private lateinit var binding: ActivitySurveyLoginBinding
    private val viewModel by viewModels<LoginViewModel>()
    private var isSignupMode = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySurveyLoginBinding.inflate(layoutInflater)
        setContentView(binding.root)
        // Safety reset: ensure app process is not pinned to stale camera network.
        connectivityManager.bindProcessToNetwork(null)

        updateModeUi()
        if (SessionManager.isLoggedIn()) {
            binding.tvError.text = "Session found. Tap Login to continue or Create account to switch user."
        }
        binding.btnModeToggle.setOnClickListener {
            isSignupMode = !isSignupMode
            updateModeUi()
        }
        binding.btnAuthAction.setOnClickListener { submit() }
    }

    private fun submit() {
        val name = binding.etName.text.toString().trim()
        val email = binding.etEmail.text.toString().trim()
        val password = binding.etPassword.text.toString().trim()
        if (email.isBlank() || password.isBlank() || (isSignupMode && name.isBlank())) {
            binding.tvError.text = "Please fill all required fields"
            return
        }
        binding.tvError.text = ""
        binding.btnAuthAction.isEnabled = false

        val callback: (Result<com.arashivision.sdk.demo.survey360.network.AuthResponse>) -> Unit = { result ->
            binding.btnAuthAction.isEnabled = true
            result.onSuccess {
                SessionManager.saveSession(it.userId, it.name, it.email, it.token)
                goToWelcome()
            }.onFailure { err ->
                binding.tvError.text = err.message ?: "Authentication failed"
            }
        }

        if (isSignupMode) {
            viewModel.signup(name, email, password, callback)
        } else {
            viewModel.login(email, password, callback)
        }
    }

    private fun updateModeUi() {
        binding.etName.visibility = if (isSignupMode) android.view.View.VISIBLE else android.view.View.GONE
        binding.btnAuthAction.text = if (isSignupMode) "Sign Up" else "Login"
        binding.btnModeToggle.text = if (isSignupMode) "Have an account? Login" else "Create account / switch user"
    }

    private fun goToWelcome() {
        startActivity(Intent(this, WelcomeConnectActivity::class.java))
        finish()
    }
}
