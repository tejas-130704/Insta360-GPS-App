package com.arashivision.sdk.demo.survey360.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.arashivision.sdk.demo.survey360.network.AuthRequest
import com.arashivision.sdk.demo.survey360.network.AuthResponse
import com.arashivision.sdk.demo.survey360.network.NetworkModule
import kotlinx.coroutines.launch

class LoginViewModel : ViewModel() {
    fun login(email: String, password: String, onResult: (Result<AuthResponse>) -> Unit) {
        viewModelScope.launch {
            kotlin.runCatching {
                NetworkModule.api.login(AuthRequest(email = email, password = password))
            }.onSuccess {
                onResult(Result.success(it))
            }.onFailure {
                onResult(Result.failure(Exception(NetworkModule.errorMessage(it))))
            }
        }
    }

    fun signup(name: String, email: String, password: String, onResult: (Result<AuthResponse>) -> Unit) {
        viewModelScope.launch {
            kotlin.runCatching {
                NetworkModule.api.signup(AuthRequest(name = name, email = email, password = password))
            }.onSuccess {
                onResult(Result.success(it))
            }.onFailure {
                onResult(Result.failure(Exception(NetworkModule.errorMessage(it))))
            }
        }
    }
}
