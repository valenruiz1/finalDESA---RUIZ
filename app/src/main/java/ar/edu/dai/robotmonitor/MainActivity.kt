package ar.edu.dai.robotmonitor

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import ar.edu.dai.robotmonitor.mock.MockSettings
import ar.edu.dai.robotmonitor.remote.ApiClient
import ar.edu.dai.robotmonitor.remote.RobotDto
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import ar.edu.dai.robotmonitor.data.RemoteRobotRepository
import ar.edu.dai.robotmonitor.local.RobotDatabase
import ar.edu.dai.robotmonitor.ui.RobotUiState
import ar.edu.dai.robotmonitor.ui.RobotViewModel
import ar.edu.dai.robotmonitor.ui.OperationState
import ar.edu.dai.robotmonitor.ui.operationBlockReason
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay

class MainActivity : ComponentActivity() {
    private val viewModel: RobotViewModel by viewModels {
        viewModelFactory {
            initializer {
                val settings = MockSettings(applicationContext)
                RobotViewModel(RemoteRobotRepository(ApiClient(settings), RobotDatabase.get(applicationContext)))
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(colorScheme = lightColorScheme(primary = Color(0xFF174C72))) {
                val state by viewModel.state.collectAsStateWithLifecycle()
                RobotScreen(
                    state = state,
                    onSearch = viewModel::buscar,
                    onCriticalFilter = viewModel::filtrarCriticos,
                    onRefresh = viewModel::actualizar,
                    onOperatorQuery = viewModel::consultarOperador,
                    onOperation = viewModel::solicitar
                )
            }
        }
    }
}

@Composable
fun RobotScreen(
    state: RobotUiState,
    onSearch: (String) -> Unit,
    onCriticalFilter: (Boolean) -> Unit,
    onRefresh: () -> Unit,
    onOperatorQuery: () -> Unit,
    onOperation: (String) -> Unit
) {

    val lifecycleOwner = LocalLifecycleOwner.current
    val now by produceState(System.currentTimeMillis(), lifecycleOwner) {
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                value = System.currentTimeMillis()
                delay(250)
            }
        }
    }
    Scaffold { innerPadding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(innerPadding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            item {
                Text("Robot Operations Monitor", style = MaterialTheme.typography.headlineSmall)
                Text("DAI · Proyecto base", style = MaterialTheme.typography.labelMedium)
            }
            item {
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        Text("Operador", style = MaterialTheme.typography.titleSmall)
                        OutlinedButton(onClick = onOperatorQuery,
                            enabled = !state.operatorLoading) { Text("Consultar operador") }
                        if (state.operatorLoading) LinearProgressIndicator(Modifier.fillMaxWidth())
                        Text(state.operatorMessage, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
            item {
                OutlinedTextField(value = state.search, onValueChange = onSearch,
                    label = { Text("Buscar por nombre o ID") }, singleLine = true,
                    modifier = Modifier.fillMaxWidth())
            }
            item {
                FilterChip(
                    selected = state.onlyCritical,
                    onClick = { onCriticalFilter(!state.onlyCritical) },
                    label = { Text("Solo críticos") }
                )
            }
            item {
                Button(onClick = onRefresh, enabled = !state.loading,
                    modifier = Modifier.fillMaxWidth()) { Text("Actualizar") }
                if (state.loading) LinearProgressIndicator(Modifier.fillMaxWidth())
                Text(state.message, style = MaterialTheme.typography.bodyMedium)
            }
            val visible = state.visibleRobots
            item { Text("Robots: ${visible.size}", style = MaterialTheme.typography.titleMedium) }
            items(visible, key = { it.id }) { robot ->
                RobotCard(robot, state.operations[robot.id], now, onOperation = { onOperation(robot.id) })
            }
        }
    }
}

@Composable
private fun RobotCard(robot: RobotDto, operation: OperationState?, now: Long, onOperation: () -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Text("${robot.id} · ${robot.name}", style = MaterialTheme.typography.titleMedium)
            Text("Sector: ${robot.sector}")
            Text("Batería: ${robot.battery}% · Estado: ${robot.status}")
            LinearProgressIndicator(progress = (robot.battery / 100f).coerceIn(0f, 1f),
                modifier = Modifier.fillMaxWidth())
            val seconds = ((now - robot.updatedAt) / 1000L).coerceAtLeast(0)
            Text("Antigüedad: ${seconds}s", style = MaterialTheme.typography.bodySmall)
            val reason = operationBlockReason(robot, operation, now)
            Text(reason ?: "Disponible para solicitar", style = MaterialTheme.typography.bodySmall)
            Button(onClick = onOperation, enabled = reason == null, modifier = Modifier.fillMaxWidth()) {
                Text("Solicitar operación")
            }
            Text(operation?.message ?: "Sin solicitudes", style = MaterialTheme.typography.bodySmall)
        }
    }
}
