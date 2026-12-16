package com.horchestra.hods.presentation

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.horchestra.hods.application.PairHodsAgentUseCase
import com.horchestra.hods.data.DevelopmentAgentEntity
import com.horchestra.hods.data.dao.DevelopmentAgentDao
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

data class HodsAgentPairingState(
    val baseUrl: String = "",
    val pairingCode: String = "",
    val certificatePin: String = "",
    val isPairing: Boolean = false,
    val error: String? = null,
    val pairedAgent: DevelopmentAgentEntity? = null
)

@HiltViewModel
class HodsAgentViewModel @Inject constructor(
    private val pairAgent: PairHodsAgentUseCase,
    agentDao: DevelopmentAgentDao
) : ViewModel() {
    private val _state = MutableStateFlow(HodsAgentPairingState())
    val state: StateFlow<HodsAgentPairingState> = _state.asStateFlow()

    val agents: StateFlow<List<DevelopmentAgentEntity>> = agentDao.observeAll()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    fun onBaseUrl(value: String) { _state.value = _state.value.copy(baseUrl = value, error = null) }
    fun onPairingCode(value: String) { _state.value = _state.value.copy(pairingCode = value, error = null) }
    fun onCertificatePin(value: String) { _state.value = _state.value.copy(certificatePin = value, error = null) }

    fun pair() {
        val current = _state.value
        if (!current.baseUrl.startsWith("https://", true) ||
            current.pairingCode.isBlank() || current.certificatePin.isBlank()) {
            _state.value = current.copy(error = "Укажите HTTPS-адрес, одноразовый код и TLS pin")
            return
        }
        _state.value = current.copy(isPairing = true, error = null, pairedAgent = null)
        viewModelScope.launch {
            try {
                val agent = pairAgent(
                    baseUrl = current.baseUrl.trim(),
                    oneTimePairingCode = current.pairingCode.trim(),
                    certificatePin = current.certificatePin.trim()
                )
                _state.value = current.copy(
                    pairingCode = "",
                    isPairing = false,
                    pairedAgent = agent
                )
            } catch (error: Exception) {
                _state.value = current.copy(
                    isPairing = false,
                    error = error.message?.take(256) ?: "Не удалось выполнить сопряжение"
                )
            }
        }
    }
}
