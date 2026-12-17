package ar.edu.dai.robotmonitor.local

import android.content.Context
import androidx.room.Embedded
import androidx.room.Transaction
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

@Entity(tableName = "robots")
data class RobotEntity(
    @PrimaryKey val id: String,
    val name: String,
    val sector: String,
    val battery: Int,
    val status: String,
    val updatedAt: Long
)

@Entity(tableName = "fleet_metadata")
data class FleetMetadata(@PrimaryKey val id: Int = 1, val initialized: Boolean = true)

data class FleetRow(@Embedded val robot: RobotEntity?, val initialized: Boolean)
data class FleetSnapshot(val robots: List<RobotEntity>, val initialized: Boolean)

@Dao
abstract class RobotDao {
    @Query("SELECT robots.*, COALESCE((SELECT initialized FROM fleet_metadata WHERE id = 1), 0) AS initialized FROM (SELECT 1) LEFT JOIN robots ON 1 = 1 ORDER BY robots.id")
    abstract fun observarTodos(): Flow<List<FleetRow>>

    fun observarFlota(): Flow<FleetSnapshot> = observarTodos().map { rows ->
        FleetSnapshot(rows.mapNotNull { it.robot }, rows.first().initialized)
    }

    @Query("DELETE FROM robots")
    abstract suspend fun eliminarTodos()

    @Insert(onConflict = OnConflictStrategy.ABORT)
    abstract suspend fun insertarTodos(robots: List<RobotEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun guardarMetadata(metadata: FleetMetadata)

    @Transaction
    open suspend fun reemplazar(robots: List<RobotEntity>) {
        eliminarTodos()
        insertarTodos(robots)
        guardarMetadata(FleetMetadata())
    }
}

@Database(entities = [RobotEntity::class, FleetMetadata::class], version = 2, exportSchema = false)
abstract class RobotDatabase : RoomDatabase() {
    abstract fun robotDao(): RobotDao

    companion object {
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS fleet_metadata (id INTEGER NOT NULL, initialized INTEGER NOT NULL, PRIMARY KEY(id))")
                db.execSQL("INSERT INTO fleet_metadata (id, initialized) SELECT 1, CASE WHEN EXISTS (SELECT 1 FROM robots) THEN 1 ELSE 0 END")
            }
        }

        @Volatile private var instance: RobotDatabase? = null
        fun get(context: Context): RobotDatabase = instance ?: synchronized(this) {
            instance ?: Room.databaseBuilder(context.applicationContext,
                RobotDatabase::class.java, "robots.db").addMigrations(MIGRATION_1_2).build().also { instance = it }
        }
    }
}
