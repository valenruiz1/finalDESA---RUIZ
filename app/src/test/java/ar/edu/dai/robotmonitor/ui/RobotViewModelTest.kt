package ar.edu.dai.robotmonitor.ui

import ar.edu.dai.robotmonitor.data.*
import ar.edu.dai.robotmonitor.remote.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.test.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class RobotViewModelTest {
    private val dispatcher = StandardTestDispatcher()
    private val robot = RobotDto("R01", "Atlas", "Recepción", 65, "IDLE", 123L)
    @Before fun setup() { Dispatchers.setMain(dispatcher) }
    @After fun teardown() { Dispatchers.resetMain() }

    private class Fake : RobotRepository {
        val snapshots = MutableSharedFlow<Flota>(replay = 1)
        var refresh: suspend () -> Unit = {}
        var operator: suspend () -> OperadorConOrigen = {
            OperadorConOrigen(OperatorDto(1, "Demo", "demo"), "Mock local")
        }
        var calls = 0
        var operatorCalls = 0
        var requested = ""
        var reply = OperationReply(true, "ok")
        var observationFails = false
        override fun observarFlota(): Flow<Flota> = flow {
            if (observationFails) error("database unavailable")
            emitAll(snapshots)
        }
        override suspend fun actualizarFlota() { calls++; refresh() }
        val posts = mutableListOf<String>()
        var operation: suspend () -> OperationReply = { reply }
        override suspend fun solicitarOperacion(id: String): OperationReply {
            requested = id
            posts.add(id)
            return operation()
        }
        override suspend fun consultarOperador(): OperadorConOrigen { operatorCalls++; return operator() }
    }

    @Test fun invalidActionsNeverPost() = runTest(dispatcher) {
        for ((invalid, reason) in listOf(
            robot.copy(status = "WORKING") to "Requiere estado IDLE (actual: WORKING).",
            robot.copy(status = "ERROR") to "Requiere estado IDLE (actual: ERROR).",
            robot.copy(battery = 19) to "Requiere batería de al menos 20%.",
            robot.copy(updatedAt = 122L) to "Telemetría vencida: supera los 30 segundos."
        )) {
            val repo = Fake()
            repo.snapshots.emit(Flota(listOf(invalid), true))
            val vm = RobotViewModel(repo) { 30_123L }
            runCurrent()
            vm.solicitar(invalid.id)
            runCurrent()
            assertTrue(repo.posts.isEmpty())
            assertEquals(OperationState(OperationStatus.BLOCKED, reason), vm.state.value.operations[invalid.id])
            assertEquals(listOf(invalid), vm.state.value.robots)
            assertEquals(1, repo.calls)
        }
        val repo = Fake()
        val vm = RobotViewModel(repo) { 30_123L }
        runCurrent()
        vm.solicitar("removed")
        runCurrent()
        assertTrue(repo.posts.isEmpty())
        assertEquals("Robot no disponible en la flota actual.", vm.state.value.operations["removed"]?.message)
    }

    @Test fun boundaryAndStaleCapturedEligibilityAreRevalidated() = runTest(dispatcher) {
        val repo = Fake()
        val eligible = robot.copy(battery = 20)
        repo.snapshots.emit(Flota(listOf(eligible), true))
        var now = 30_123L
        val vm = RobotViewModel(repo) { now }
        runCurrent()
        assertNull(operationBlockReason(eligible, null, now))
        vm.solicitar(robot.id)
        runCurrent()
        assertEquals(listOf(robot.id), repo.posts)
        assertEquals(OperationStatus.ACCEPTED, vm.state.value.operations[robot.id]?.status)
        now++
        vm.solicitar(robot.id)
        runCurrent()
        assertEquals(1, repo.posts.size)
        now--
        repo.snapshots.emit(Flota(listOf(eligible.copy(status = "WORKING")), true))
        runCurrent()
        vm.solicitar(robot.id)
        runCurrent()
        assertEquals(1, repo.posts.size)
        repo.snapshots.emit(Flota(emptyList(), true))
        runCurrent()
        vm.solicitar(robot.id)
        runCurrent()
        assertEquals(1, repo.posts.size)
        assertEquals("Robot no disponible en la flota actual.", vm.state.value.operations[robot.id]?.message)
    }

    @Test fun immediateAndSuspendedDuplicatesKeepPerRobotLock() = runTest(dispatcher) {
        val repo = Fake()
        val gate = CompletableDeferred<OperationReply>()
        repo.operation = { gate.await() }
        repo.snapshots.emit(Flota(listOf(robot, robot.copy(id = "R02")), true))
        val vm = RobotViewModel(repo) { 123L }
        runCurrent()
        vm.solicitar("R01")
        val inFlight = vm.state.value.operations["R01"]
        assertEquals(OperationStatus.IN_FLIGHT, inFlight?.status)
        vm.solicitar("R01")
        assertEquals(inFlight, vm.state.value.operations["R01"])
        assertTrue(repo.posts.isEmpty())
        vm.solicitar("R02")
        runCurrent()
        vm.solicitar("R01")
        runCurrent()
        assertEquals(inFlight, vm.state.value.operations["R01"])
        assertEquals(listOf("R01", "R02"), repo.posts)
        gate.complete(OperationReply(true, "ok"))
        runCurrent()
        assertTrue(vm.state.value.operations.values.all { it.status == OperationStatus.ACCEPTED })
    }

    @Test fun outcomesSurviveQueriesAndRecoveryWithoutAutomaticPosts() = runTest(dispatcher) {
        val repo = Fake()
        repo.snapshots.emit(Flota(listOf(robot), true))
        val vm = RobotViewModel(repo) { 123L }
        runCurrent()
        assertTrue(repo.posts.isEmpty())
        for ((reply, expected) in listOf(
            OperationReply(true, "ok") to OperationState(OperationStatus.ACCEPTED, "Solicitud aceptada; no confirma ejecución física."),
            OperationReply(false, "no") to OperationState(OperationStatus.REJECTED, "Solicitud rechazada explícitamente."),
            null to OperationState(OperationStatus.UNKNOWN, "Resultado desconocido por falla de comunicación.")
        )) {
            repo.operation = { reply ?: throw java.io.IOException("offline") }
            vm.solicitar(robot.id)
            runCurrent()
            assertEquals(expected, vm.state.value.operations[robot.id])
            val posts = repo.posts.toList()
            vm.filtrarCriticos(true)
            vm.buscar("missing")
            repo.refresh = { throw java.io.IOException("offline") }
            vm.actualizar()
            runCurrent()
            repo.refresh = { repo.snapshots.emit(Flota(listOf(robot.copy(name = "Nuevo")), true)) }
            vm.actualizar()
            runCurrent()
            vm.filtrarCriticos(false)
            vm.buscar("")
            assertEquals(expected, vm.state.value.operations[robot.id])
            assertEquals(posts, repo.posts)
        }
        val posts = repo.posts.toList()
        val reconstructed = RobotViewModel(repo) { 123L }
        runCurrent()
        assertEquals(posts, repo.posts)
        assertTrue(reconstructed.state.value.operations.isEmpty())
    }

    @Test fun cancellationDoesNotBecomeExplicitRejection() = runTest(dispatcher) {
        val repo = Fake()
        repo.snapshots.emit(Flota(listOf(robot), true))
        val cancellation = CancellationException("cancelled")
        repo.operation = { throw cancellation }
        val vm = RobotViewModel(repo) { 123L }
        runCurrent()
        vm.solicitar(robot.id)
        runCurrent()
        assertEquals(listOf(robot.id), repo.posts)
        assertEquals(OperationStatus.UNKNOWN, vm.state.value.operations[robot.id]?.status)
        assertEquals("Resultado desconocido: espera cancelada.", vm.state.value.operations[robot.id]?.message)
    }

    @Test fun criticalFilterUsesStrictBatteryOrErrorAndTogglesLocally() = runTest(dispatcher) {
        val fleet = listOf(
            robot.copy(id = "R01", battery = 19),
            robot.copy(id = "R02", battery = 20),
            robot.copy(id = "R03", battery = 80, status = "ERROR")
        )
        val repo = Fake()
        repo.snapshots.emit(Flota(fleet, true))
        val vm = RobotViewModel(repo)
        runCurrent()
        assertFalse(vm.state.value.onlyCritical)
        assertEquals(listOf("R01", "R02", "R03"), vm.state.value.visibleRobots.map { it.id })
        vm.filtrarCriticos(true)
        runCurrent()
        assertTrue(vm.state.value.onlyCritical)
        assertEquals(listOf("R01", "R03"), vm.state.value.visibleRobots.map { it.id })
        assertEquals(2, vm.state.value.visibleRobots.size)
        assertEquals(fleet, vm.state.value.robots)
        vm.filtrarCriticos(false)
        runCurrent()
        assertFalse(vm.state.value.onlyCritical)
        assertEquals(listOf("R01", "R02", "R03"), vm.state.value.visibleRobots.map { it.id })
        assertEquals(3, vm.state.value.visibleRobots.size)
        assertEquals(fleet, vm.state.value.robots)
        assertEquals(1, repo.calls)
        assertEquals(0, repo.operatorCalls)
        assertEquals("", repo.requested)
    }

    @Test fun criticalFilterCombinesSearchAndReactsToFleetUpdates() = runTest(dispatcher) {
        val fleet = listOf(robot, robot.copy(id = "R02", name = "Nexo", battery = 19))
        val repo = Fake()
        repo.snapshots.emit(Flota(fleet, true))
        val vm = RobotViewModel(repo)
        runCurrent()
        for (critical in listOf(false, true)) {
            vm.filtrarCriticos(critical)
            for ((search, ids) in listOf(
                "aTlAs" to if (critical) emptyList() else listOf("R01"),
                "r01" to if (critical) emptyList() else listOf("R01"),
                "nExO" to listOf("R02"),
                "r02" to listOf("R02"),
                "missing" to emptyList()
            )) {
                vm.buscar(search)
                assertEquals(ids, vm.state.value.visibleRobots.map { it.id })
                assertEquals(ids.size, vm.state.value.visibleRobots.size)
                assertEquals(fleet, vm.state.value.robots)
            }
        }
        vm.buscar("aTlAs")
        val updated = listOf(robot.copy(battery = 10), fleet[1].copy(battery = 20))
        repo.snapshots.emit(Flota(updated, true))
        runCurrent()
        assertTrue(vm.state.value.onlyCritical)
        assertEquals("aTlAs", vm.state.value.search)
        assertEquals(listOf("R01"), vm.state.value.visibleRobots.map { it.id })
        vm.buscar("")
        assertEquals(listOf("R01"), vm.state.value.visibleRobots.map { it.id })
        assertEquals(1, vm.state.value.visibleRobots.size)
        assertEquals(updated, vm.state.value.robots)
        repo.snapshots.emit(Flota(emptyList(), true))
        runCurrent()
        assertTrue(vm.state.value.onlyCritical)
        assertTrue(vm.state.value.visibleRobots.isEmpty())
        assertTrue(vm.state.value.robots.isEmpty())
        assertEquals(1, repo.calls)
        assertEquals(0, repo.operatorCalls)
        assertEquals("", repo.requested)
    }

    @Test fun failedRefreshKeepsLastFleet() = runTest(dispatcher) {
        val repo = Fake()
        repo.snapshots.emit(Flota(listOf(robot), true))
        val vm = RobotViewModel(repo)
        runCurrent()
        repo.refresh = { error("offline") }
        vm.actualizar()
        runCurrent()
        assertEquals(listOf(robot), vm.state.value.robots)
        assertEquals(FleetStatus.ERROR_WITH_DATA, vm.state.value.fleetStatus)
        assertFalse(vm.state.value.loading)
        assertEquals(2, repo.calls)
    }

    @Test fun confirmedEmptySurvivesNewViewModelAndFailedRefresh() = runTest(dispatcher) {
        val repo = Fake()
        repo.snapshots.emit(Flota(emptyList(), true))
        repo.refresh = { error("offline") }
        val vm = RobotViewModel(repo)
        runCurrent()
        assertTrue(vm.state.value.robots.isEmpty())
        assertTrue(vm.state.value.initialized)
        assertEquals(FleetStatus.ERROR_WITH_DATA, vm.state.value.fleetStatus)
        repo.refresh = { repo.snapshots.emit(Flota(emptyList(), true)) }
        vm.actualizar()
        runCurrent()
        assertEquals(FleetStatus.EMPTY, vm.state.value.fleetStatus)
    }

    @Test fun firstFailureWaitsForUnresolvedCache() = runTest(dispatcher) {
        val repo = Fake()
        repo.refresh = { error("offline") }
        val vm = RobotViewModel(repo)
        assertEquals(FleetStatus.INITIAL_LOADING, vm.state.value.fleetStatus)
        runCurrent()
        assertTrue(vm.state.value.loading)
        assertEquals(FleetStatus.INITIAL_LOADING, vm.state.value.fleetStatus)
        repo.snapshots.emit(Flota(emptyList(), false))
        runCurrent()
        assertFalse(vm.state.value.loading)
        assertEquals(FleetStatus.ERROR_WITHOUT_DATA, vm.state.value.fleetStatus)
    }

    @Test fun refreshDoesNotSupplyFleetAndDuplicateRefreshIsIgnored() = runTest(dispatcher) {
        val repo = Fake()
        val gate = CompletableDeferred<Unit>()
        repo.refresh = { gate.await() }
        val vm = RobotViewModel(repo)
        vm.actualizar()
        runCurrent()
        assertEquals(1, repo.calls)
        repo.snapshots.emit(Flota(listOf(robot), true))
        runCurrent()
        assertEquals(listOf(robot), vm.state.value.robots)
        assertTrue(vm.state.value.loading)
        vm.buscar("aTlAs")
        assertEquals(listOf(robot), vm.state.value.visibleRobots)
        vm.buscar("r01")
        assertEquals(listOf(robot), vm.state.value.visibleRobots)
        vm.buscar("missing")
        assertTrue(vm.state.value.visibleRobots.isEmpty())
        gate.complete(Unit)
        runCurrent()
        assertFalse(vm.state.value.loading)
        vm.actualizar()
        runCurrent()
        assertEquals(2, repo.calls)
    }

    @Test fun observationFailureIsHandledAndManualRetryRestartsIt() = runTest(dispatcher) {
        val repo = Fake()
        repo.observationFails = true
        val vm = RobotViewModel(repo)
        runCurrent()
        assertEquals(FleetStatus.ERROR_WITHOUT_DATA, vm.state.value.fleetStatus)
        repo.observationFails = false
        repo.snapshots.emit(Flota(listOf(robot), true))
        vm.actualizar()
        runCurrent()
        assertEquals(FleetStatus.READY, vm.state.value.fleetStatus)
        assertEquals(listOf(robot), vm.state.value.robots)
    }

    @Test fun operatorGuardOriginAndErrorsArePreserved() = runTest(dispatcher) {
        val repo = Fake()
        val gate = CompletableDeferred<Unit>()
        repo.operator = { gate.await(); OperadorConOrigen(OperatorDto(1, "Demo", "demo"), "HTTPS público") }
        val vm = RobotViewModel(repo)
        vm.consultarOperador()
        vm.consultarOperador()
        runCurrent()
        assertEquals(1, repo.operatorCalls)
        assertTrue(vm.state.value.operatorLoading)
        gate.complete(Unit)
        runCurrent()
        assertEquals("HTTPS público: Demo (demo)", vm.state.value.operatorMessage)
        assertFalse(vm.state.value.operatorLoading)
        repo.operator = { error("offline") }
        vm.consultarOperador()
        runCurrent()
        assertEquals("No se pudo consultar el operador.", vm.state.value.operatorMessage)
        repo.operator = { OperadorConOrigen(OperatorDto(1, "Demo", "demo"), "Mock local") }
        vm.consultarOperador()
        runCurrent()
        assertEquals("Mock local: Demo (demo)", vm.state.value.operatorMessage)
    }
}
