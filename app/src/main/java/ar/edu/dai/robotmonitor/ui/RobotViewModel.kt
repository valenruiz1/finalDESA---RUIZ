package ar.edu.dai.robotmonitor.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import ar.edu.dai.robotmonitor.data.RobotRepository
import ar.edu.dai.robotmonitor.remote.RobotDto
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class FleetStatus { INITIAL_LOADING, READY, EMPTY, ERROR_WITHOUT_DATA, ERROR_WITH_DATA }

data class RobotUiState(
    val robots: List<RobotDto> = emptyList(),
    val cacheResolved: Boolean = false,
    val initialized: Boolean = false,
    val refreshing: Boolean = false,
    val fleetError: Boolean = false,
    val operations: Map<String, OperationState> = emptyMap(),
    val search: String = "",
    val onlyCritical: Boolean = false,
    val operatorLoading: Boolean = false,
    val operatorMessage: String = "Sin consulta"
) {
    val loading: Boolean get() = refreshing || !cacheResolved
    val fleetStatus: FleetStatus get() = when {
        !cacheResolved -> FleetStatus.INITIAL_LOADING
        fleetError -> if (initialized) FleetStatus.ERROR_WITH_DATA else FleetStatus.ERROR_WITHOUT_DATA
        !initialized -> FleetStatus.INITIAL_LOADING
        robots.isEmpty() -> FleetStatus.EMPTY
        else -> FleetStatus.READY
    }
    val message: String get() = when (fleetStatus) {
        FleetStatus.INITIAL_LOADING -> "Cargando flota..."
        FleetStatus.READY -> "Consulta finalizada"
        FleetStatus.EMPTY -> "Flota vacía confirmada"
        FleetStatus.ERROR_WITHOUT_DATA -> "No se pudo cargar la flota. Sin información almacenada."
        FleetStatus.ERROR_WITH_DATA -> "No se pudo actualizar la flota. Se conserva la última información almacenada."
    }

    val visibleRobots: List<RobotDto>
        get() = robots.filter {
            (it.name.contains(search, ignoreCase = true) || it.id.contains(search, ignoreCase = true)) &&
                (!onlyCritical || it.status == "ERROR" || it.battery < 20)
        }
}

class RobotViewModel(
    private val repository: RobotRepository,
    private val now: () -> Long = System::currentTimeMillis
) : ViewModel() {
    private val _state = MutableStateFlow(RobotUiState())
    val state: StateFlow<RobotUiState> = _state.asStateFlow()

    private var observation: Job? = null

    init {
        observar()
        actualizar()
    }

    private fun observar() {
        if (observation?.isActive == true) return
        observation = viewModelScope.launch {
            try {
                repository.observarFlota().collect { snapshot ->
                    _state.update {
                        it.copy(robots = snapshot.robots, initialized = snapshot.initialized, cacheResolved = true)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(cacheResolved = true, fleetError = true) }
            }
        }
    }

    fun buscar(search: String) {
        _state.update { it.copy(search = search) }
    }

    fun filtrarCriticos(onlyCritical: Boolean) {
        _state.update { it.copy(onlyCritical = onlyCritical) }
    }

    fun actualizar() {
        if (_state.value.refreshing) return
        observar()
        _state.update { it.copy(refreshing = true, fleetError = false) }
        viewModelScope.launch {
            try {
                repository.actualizarFlota()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(fleetError = true) }
            } finally {
                _state.update { it.copy(refreshing = false) }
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
        val snapshot = _state.value
        if (snapshot.operations[id]?.status == OperationStatus.IN_FLIGHT) return
        val reason = operationBlockReason(snapshot.robots.find { it.id == id }, snapshot.operations[id], now())
        if (reason != null) {
            registrarOperacion(id, OperationState(OperationStatus.BLOCKED, reason))
            return
        }
        registrarOperacion(id, OperationState(OperationStatus.IN_FLIGHT, "Solicitud en curso..."))
        viewModelScope.launch {
            try {
                val reply = repository.solicitarOperacion(id)
                registrarOperacion(id, if (reply.accepted) {
                    OperationState(OperationStatus.ACCEPTED, "Solicitud aceptada; no confirma ejecución física.")
                } else {
                    OperationState(OperationStatus.REJECTED, "Solicitud rechazada explícitamente.")
                })
            } catch (e: CancellationException) {
                registrarOperacion(id, OperationState(OperationStatus.UNKNOWN, "Resultado desconocido: espera cancelada."))
                throw e
            } catch (e: Exception) {
                registrarOperacion(id, OperationState(OperationStatus.UNKNOWN, "Resultado desconocido por falla de comunicación."))
            }
        }
    }

    private fun registrarOperacion(id: String, operation: OperationState) {
        _state.update { it.copy(operations = it.operations + (id to operation)) }
    }
}
