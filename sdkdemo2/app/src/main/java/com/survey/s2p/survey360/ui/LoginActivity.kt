package com.survey.s2p.survey360.ui

import android.content.Intent
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.widget.FrameLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import com.survey.s2p.R
import com.survey.s2p.databinding.ActivitySurveyLoginBinding
import com.survey.s2p.ext.connectivityManager
import com.survey.s2p.survey360.core.ConnectivityUtils
import com.survey.s2p.survey360.core.SessionManager

class LoginActivity : AppCompatActivity() {
    private lateinit var binding: ActivitySurveyLoginBinding
    private val viewModel by viewModels<LoginViewModel>()
    private var isSignupMode = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySurveyLoginBinding.inflate(layoutInflater)
        setContentView(binding.root)
        addPoweredByFooter()
        connectivityManager.bindProcessToNetwork(null)

        // If we already have a valid session, skip login UI entirely.
        if (SessionManager.isLoggedIn()) {
            if (ConnectivityUtils.isInternetAvailable()) {
                SessionManager.markOnlineNow()
            } else if (SessionManager.shouldAutoLogoutDueToOffline(offlineHours = 48)) {
                SessionManager.clearSession()
                // Continue to login screen.
            } else {
                goToHome()
                finish()
                return
            }
            goToHome()
            finish()
            return
        }

        updateModeUi()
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

        val callback: (Result<com.survey.s2p.survey360.network.AuthResponse>) -> Unit = { result ->
            binding.btnAuthAction.isEnabled = true
            result.onSuccess {
                SessionManager.saveSession(it.userId, it.name, it.email, it.token)
                goToHome()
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

    private fun goToHome() {
        startActivity(Intent(this, SurveyListActivity::class.java))
        finish()
    }

    private fun addPoweredByFooter() {
        val contentView = findViewById<android.view.ViewGroup>(android.R.id.content)
        val footer = TextView(this).apply {
            text = getString(R.string.powered_by_footer)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            val tv = TypedValue()
            val resolved = theme.resolveAttribute(android.R.attr.textColorSecondary, tv, true)
            val color = if (resolved && tv.resourceId != 0) {
                ContextCompat.getColor(this@LoginActivity, tv.resourceId)
            } else {
                0x99000000.toInt()
            }
            setTextColor(color)
            gravity = Gravity.CENTER
            setPadding(0, dp(4), 0, dp(6))
        }
        val params = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM
        )
        contentView.addView(footer, params)
        footer.post {
            val extra = footer.height
            contentView.setPadding(
                contentView.paddingLeft,
                contentView.paddingTop,
                contentView.paddingRight,
                contentView.paddingBottom + extra
            )
        }
    }

    private fun dp(v: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()
}
