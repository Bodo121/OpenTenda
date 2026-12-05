package dev.bodo121.opentenda.data

import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.RoomDatabase
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "nodes")
data class NodeEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val host: String,
    val port: Int = 23,
    val username: String = "root",
    /** Encrypted with Android Keystore-backed encryption before being placed here. */
    val encryptedPassword: String,
    val isMainOverride: Boolean? = null,
    val createdAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "backups", indices = [Index("nodeId"), Index("createdAt")])
data class BackupEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val nodeId: Long,
    val createdAt: Long = System.currentTimeMillis(),
    /** Full config is encrypted; it may contain every router credential. */
    val encryptedConfig: String,
    val label: String = "Automatic backup"
)

@Entity(tableName = "boot_profiles", indices = [Index("nodeId")])
data class BootProfileEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val nodeId: Long,
    val command: String,
    val enabled: Boolean = false,
    val createdAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "key_annotations", primaryKeys = ["nodeId", "key"])
data class KeyAnnotationEntity(
    val nodeId: Long,
    val key: String,
    val risk: String,
    val note: String = ""
)

@Dao
interface NodeDao {
    @Query("SELECT * FROM nodes ORDER BY CASE WHEN isMainOverride = 1 THEN 0 ELSE 1 END, name")
    fun observeNodes(): Flow<List<NodeEntity>>

    @Query("SELECT * FROM nodes WHERE id = :id LIMIT 1")
    suspend fun getNode(id: Long): NodeEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(node: NodeEntity): Long

    @Query("DELETE FROM nodes WHERE id = :id")
    suspend fun delete(id: Long)

    @Query("UPDATE nodes SET isMainOverride = CASE WHEN id = :id THEN 1 ELSE 0 END")
    suspend fun setMainNode(id: Long)
}

@Dao
interface BackupDao {
    @Query("SELECT * FROM backups WHERE nodeId = :nodeId ORDER BY createdAt DESC")
    fun observeBackups(nodeId: Long): Flow<List<BackupEntity>>

    @Insert
    suspend fun insert(backup: BackupEntity): Long

    @Query("SELECT * FROM backups WHERE id = :id LIMIT 1")
    suspend fun get(id: Long): BackupEntity?
}

@Dao
interface BootProfileDao {
    @Query("SELECT * FROM boot_profiles WHERE nodeId = :nodeId ORDER BY id")
    fun observeProfiles(nodeId: Long): Flow<List<BootProfileEntity>>

    @Insert
    suspend fun insert(profile: BootProfileEntity): Long

    @Query("UPDATE boot_profiles SET enabled = :enabled WHERE id = :id")
    suspend fun setEnabled(id: Long, enabled: Boolean)
}

@Dao
interface KeyAnnotationDao {
    @Query("SELECT * FROM key_annotations WHERE nodeId = :nodeId")
    fun observeAnnotations(nodeId: Long): Flow<List<KeyAnnotationEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun save(annotation: KeyAnnotationEntity)
}

@Database(
    entities = [NodeEntity::class, BackupEntity::class, BootProfileEntity::class, KeyAnnotationEntity::class],
    version = 1,
    exportSchema = true
)
abstract class NodeDatabase : RoomDatabase() {
    abstract fun nodes(): NodeDao
    abstract fun backups(): BackupDao
    abstract fun bootProfiles(): BootProfileDao
    abstract fun annotations(): KeyAnnotationDao
}
