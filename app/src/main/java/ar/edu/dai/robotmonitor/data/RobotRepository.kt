package ar.edu.dai.robotmonitor.data

import ar.edu.dai.robotmonitor.local.RobotDatabase
import ar.edu.dai.robotmonitor.local.RobotEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import ar.edu.dai.robotmonitor.mock.OperatorSource
import ar.edu.dai.robotmonitor.remote.ApiClient
import ar.edu.dai.robotmonitor.remote.OperationReply
import ar.edu.dai.robotmonitor.remote.OperatorDto
import ar.edu.dai.robotmonitor.remote.RobotDto

interface RobotRepository {
    fun observarFlota(): Flow<Flota>
    suspend fun actualizarFlota()
    suspend fun solicitarOperacion(id: String): OperationReply
    suspend fun consultarOperador(): OperadorConOrigen
}

data class Flota(val robots: List<RobotDto>, val initialized: Boolean)

data class OperadorConOrigen(val ficha: OperatorDto, val origen: String)

class RemoteRobotRepository(
    private val client: ApiClient,
    private val database: RobotDatabase
) : RobotRepository {
    override fun observarFlota(): Flow<Flota> = database.robotDao().observarFlota().map { snapshot ->
        Flota(snapshot.robots.map {
            RobotDto(it.id, it.name, it.sector, it.battery, it.status, it.updatedAt)
        }, snapshot.initialized)
    }.flowOn(Dispatchers.IO)

    override suspend fun actualizarFlota() = withContext(Dispatchers.IO) {
        val robots = client.api.obtenerRobots().map {
            RobotEntity(it.id, it.name, it.sector, it.battery, it.status, it.updatedAt)
        }
        database.robotDao().reemplazar(robots)
    }

    override suspend fun solicitarOperacion(id: String) = client.api.solicitarOperacion(id)

    override suspend fun consultarOperador(): OperadorConOrigen {
        val publico = client.operatorSource() == OperatorSource.PUBLIC
        val origen = if (publico) "HTTPS público" else "Mock local"
        val api = if (publico) client.publicOperator else client.mockOperator
        return OperadorConOrigen(api.consultarOperador(), origen)
    }
}
