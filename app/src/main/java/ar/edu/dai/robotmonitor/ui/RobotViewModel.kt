package ar.edu.dai.robotmonitor.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import ar.edu.dai.robotmonitor.data.RobotRepository
import ar.edu.dai.robotmonitor.remote.RobotDto
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class RobotUiState(
    val robots: List<RobotDto> = emptyList(),
    val loading: Boolean = false,
    val message: String = "Sin información",
    val result: String = "Sin solicitudes",
    val search: String = "",
    val operatorLoading: Boolean = false,
    val operatorMessage: String = "Sin consulta"
) {
    val visibleRobots: List<RobotDto>
        get() = robots.filter {
            it.name.contains(search, ignoreCase = true) || it.id.contains(search, ignoreCase = true)
        }
}

class RobotViewModel(private val repository: RobotRepository) : ViewModel() {
    private val _state = MutableStateFlow(RobotUiState())
    val state: StateFlow<RobotUiState> = _state.asStateFlow()

    init {
        actualizar()
    }

    fun buscar(search: String) {
        _state.update { it.copy(search = search) }
    }

    fun actualizar() {
        if (_state.value.loading) return
        _state.update { it.copy(loading = true) }
        viewModelScope.launch {
            try {
                val robots = repository.obtenerRobots()
                _state.update { it.copy(robots = robots, message = "Consulta finalizada") }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(robots = emptyList(), message = "Sin robots") }
            } finally {
                _state.update { it.copy(loading = false) }
            }
        }
    }

    fun consultarOperador() {
        if (_state.value.operatorLoading) return
        _state.update { it.copy(operatorLoading = true, operatorMessage = "Consultando operador...") }
        viewModelScope.launch {
            try {
                val (ficha, origen) = repository.consultarOperador()
                _state.update { it.copy(operatorMessage = "$origen: ${ficha.name} (${ficha.username})") }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(operatorMessage = "No se pudo consultar el operador.") }
            } finally {
                _state.update { it.copy(operatorLoading = false) }
            }
        }
    }

    fun solicitar(id: String) {
        viewModelScope.launch {
            _state.update { it.copy(result = "Enviando solicitud...") }
            try {
                val reply = repository.solicitarOperacion(id)
                _state.update {
                    it.copy(result = if (reply.accepted) "Operación completada" else "Solicitud rechazada")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(result = "Solicitud rechazada") }
            }
        }
    }
}
