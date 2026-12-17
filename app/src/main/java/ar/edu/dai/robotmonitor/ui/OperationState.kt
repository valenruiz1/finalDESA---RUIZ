package ar.edu.dai.robotmonitor.ui

import ar.edu.dai.robotmonitor.remote.RobotDto

enum class OperationStatus { IN_FLIGHT, ACCEPTED, REJECTED, UNKNOWN, BLOCKED }

data class OperationState(val status: OperationStatus, val message: String)

fun operationBlockReason(robot: RobotDto?, operation: OperationState?, now: Long): String? = when {
    robot == null -> "Robot no disponible en la flota actual."
    operation?.status == OperationStatus.IN_FLIGHT -> "Solicitud en curso para este robot."
    robot.status != "IDLE" -> "Requiere estado IDLE (actual: ${robot.status})."
    robot.battery < 20 -> "Requiere batería de al menos 20%."
    now - robot.updatedAt > 30_000L -> "Telemetría vencida: supera los 30 segundos."
    else -> null
}
