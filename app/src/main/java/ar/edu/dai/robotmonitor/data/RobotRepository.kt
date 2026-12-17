package ar.edu.dai.robotmonitor.data

import ar.edu.dai.robotmonitor.mock.OperatorSource
import ar.edu.dai.robotmonitor.remote.ApiClient
import ar.edu.dai.robotmonitor.remote.OperationReply
import ar.edu.dai.robotmonitor.remote.OperatorDto
import ar.edu.dai.robotmonitor.remote.RobotDto

interface RobotRepository {
    suspend fun obtenerRobots(): List<RobotDto>
    suspend fun solicitarOperacion(id: String): OperationReply
    suspend fun consultarOperador(): OperadorConOrigen
}

data class OperadorConOrigen(val ficha: OperatorDto, val origen: String)

class RemoteRobotRepository(private val client: ApiClient) : RobotRepository {
    override suspend fun obtenerRobots() = client.api.obtenerRobots()

    override suspend fun solicitarOperacion(id: String) = client.api.solicitarOperacion(id)

    override suspend fun consultarOperador(): OperadorConOrigen {
        val publico = client.operatorSource() == OperatorSource.PUBLIC
        val origen = if (publico) "HTTPS público" else "Mock local"
        val api = if (publico) client.publicOperator else client.mockOperator
        return OperadorConOrigen(api.consultarOperador(), origen)
    }
}
