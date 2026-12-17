package ar.edu.dai.robotmonitor.local

import android.content.Context
import android.content.ContextWrapper
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import ar.edu.dai.robotmonitor.data.RemoteRobotRepository
import ar.edu.dai.robotmonitor.mock.MockSettings
import ar.edu.dai.robotmonitor.remote.ApiClient
import java.io.File
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RobotDatabaseTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val databases = mutableListOf<RobotDatabase>()
    private val names = mutableListOf<String>()
    private val directories = mutableListOf<File>()
    private val robot = RobotEntity("R01", "Atlas", "Recepción", 65, "IDLE", 123L)

    private fun open(name: String? = null): RobotDatabase {
        val builder = if (name == null) Room.inMemoryDatabaseBuilder(context, RobotDatabase::class.java)
        else Room.databaseBuilder(context, RobotDatabase::class.java, name)
        return builder.addMigrations(RobotDatabase.MIGRATION_1_2).build().also { databases += it }
    }

    private fun name() = "test-${UUID.randomUUID()}.db".also { names += it }
    private suspend fun RobotDatabase.snapshot() = withTimeout(5_000) { robotDao().observarFlota().first() }

    @After fun teardown() {
        databases.forEach { it.close() }
        names.forEach { context.deleteDatabase(it) }
        directories.forEach { it.deleteRecursively() }
    }

    @Test fun fullAndEmptyReplacementsEmitOnlyAtomicSnapshots() = runBlocking {
        val db = open()
        val dao = db.robotDao()
        val emissions = Channel<FleetSnapshot>(Channel.UNLIMITED)
        val job = launch(start = CoroutineStart.UNDISPATCHED) { dao.observarFlota().collect { emissions.send(it) } }
        try {
            assertEquals(FleetSnapshot(emptyList(), false), withTimeout(5_000) { emissions.receive() })
            dao.reemplazar(listOf(robot, robot.copy(id = "R02")))
            val full = withTimeout(5_000) { emissions.receive() }
            assertEquals(FleetSnapshot(listOf(robot, robot.copy(id = "R02")), true), full)
            dao.reemplazar(listOf(robot.copy(battery = 10)))
            assertEquals(FleetSnapshot(listOf(robot.copy(battery = 10)), true), withTimeout(5_000) { emissions.receive() })
            dao.reemplazar(emptyList())
            assertEquals(FleetSnapshot(emptyList(), true), withTimeout(5_000) { emissions.receive() })
        } finally { job.cancelAndJoin(); emissions.close() }
    }

    @Test fun failedInsertRollsBackRowsAndInitialization() = runBlocking {
        val db = open()
        suspend fun rejected() {
            try {
                db.robotDao().reemplazar(listOf(robot, robot))
                fail("duplicate ID must fail")
            } catch (_: android.database.sqlite.SQLiteConstraintException) { }
        }
        rejected()
        assertEquals(FleetSnapshot(emptyList(), false), db.snapshot())
        db.robotDao().reemplazar(listOf(robot))
        rejected()
        assertEquals(FleetSnapshot(listOf(robot), true), db.snapshot())
        db.robotDao().reemplazar(emptyList())
        rejected()
        assertEquals(FleetSnapshot(emptyList(), true), db.snapshot())
    }

    @Test fun confirmedEmptyAndFullFleetPersistAcrossReopen() = runBlocking {
        val name = name()
        val first = open(name)
        first.robotDao().reemplazar(listOf(robot))
        first.close()
        val second = open(name)
        assertEquals(FleetSnapshot(listOf(robot), true), second.snapshot())
        second.robotDao().reemplazar(emptyList())
        second.close()
        assertEquals(FleetSnapshot(emptyList(), true), open(name).snapshot())
    }

    @Test fun migrationPreservesExistingRowsAndDoesNotInventEmptyConfirmation() = runBlocking {
        for (populated in listOf(false, true)) {
            val name = name()
            context.openOrCreateDatabase(name, Context.MODE_PRIVATE, null).use { old ->
                old.execSQL("CREATE TABLE robots (id TEXT NOT NULL PRIMARY KEY, name TEXT NOT NULL, sector TEXT NOT NULL, battery INTEGER NOT NULL, status TEXT NOT NULL, updatedAt INTEGER NOT NULL)")
                if (populated) old.execSQL("INSERT INTO robots VALUES ('R01', 'Atlas', 'Recepción', 65, 'IDLE', 123)")
                old.version = 1
            }
            assertEquals(FleetSnapshot(if (populated) listOf(robot) else emptyList(), populated), open(name).snapshot())
        }
    }

    @Test fun repositoryFailuresPreserveRoomSnapshotIncludingReopenedEmpty() = runBlocking {
        val directory = File(context.cacheDir, "robot-test-${UUID.randomUUID()}").also { it.mkdirs(); directories += it }
        val isolated = object : ContextWrapper(context) {
            override fun getApplicationContext(): Context = this
            override fun getFilesDir(): File = directory
        }
        val config = File(directory, "mock_config.json")
        fun mode(value: String) {
            config.writeText("""{"fetchMode":"$value","operationMode":"ACCEPTED","operatorSource":"MOCK"}""")
        }
        val name = name()
        var db = open(name)
        var repo = RemoteRobotRepository(ApiClient(MockSettings(isolated)), db)
        mode("HTTP_ERROR")
        suspend fun fails() {
            try { repo.actualizarFlota(); fail("refresh must fail") } catch (_: retrofit2.HttpException) { }
        }
        fails()
        assertFalse(repo.observarFlota().first().initialized)
        mode("NORMAL")
        repo.actualizarFlota()
        val full = repo.observarFlota().first()
        assertEquals(3, full.robots.size)
        assertTrue(full.initialized)
        mode("HTTP_ERROR")
        fails()
        assertEquals(full, repo.observarFlota().first())
        mode("EMPTY")
        repo.actualizarFlota()
        db.close()
        db = open(name)
        repo = RemoteRobotRepository(ApiClient(MockSettings(isolated)), db)
        mode("HTTP_ERROR")
        fails()
        val empty = repo.observarFlota().first()
        assertTrue(empty.initialized)
        assertTrue(empty.robots.isEmpty())
        config.writeText("invalid json")
        try { repo.actualizarFlota(); fail("parse must fail") } catch (_: java.io.IOException) { }
        assertEquals(empty, repo.observarFlota().first())
    }
}
