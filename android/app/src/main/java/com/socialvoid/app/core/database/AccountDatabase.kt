package com.socialvoid.app.core.database

import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.RoomDatabase
import androidx.room.Transaction
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

/** Generic JSON cache of server responses (feeds, profiles, conversation list, notifications). */
@Entity(tableName = "cache_entries")
data class CacheEntry(
    @PrimaryKey val key: String,
    val json: String,
    val updatedAt: Long = System.currentTimeMillis(),
)

/** Local editor drafts (post composer, chat composers). */
@Entity(tableName = "drafts")
data class DraftEntity(
    @PrimaryKey val key: String,
    val json: String,
    val updatedAt: Long = System.currentTimeMillis(),
)

/**
 * A chat message in the local store. Server-confirmed and locally pending messages share the table;
 * `clientMessageId` is the stable identity so the optimistic copy is replaced by the server copy.
 * Local transport state is kept separate from server-side receipts (PRD §7.6).
 */
@Entity(
    tableName = "messages",
    indices = [Index(value = ["conversationId", "sortKey"]), Index(value = ["serverId"], unique = true)],
)
data class MessageEntity(
    @PrimaryKey val clientMessageId: String,
    val serverId: String?,
    val conversationId: String,
    val senderId: String,
    val sequence: Long?,
    /** sequence for confirmed messages; Long.MAX_VALUE - (creation order) for pending ones. */
    val sortKey: Long,
    val messageType: String,
    val content: String,
    val gifUrl: String?,
    val attachmentsJson: String,
    val replyJson: String?,
    val replyToMessageId: String?,
    val isDeleted: Boolean,
    val createdAt: String?,
    val editedAt: String?,
    /** SENT | PENDING | UPLOADING | SENDING | FAILED */
    val localState: String,
    val failure: String? = null,
    /** JSON list of local content URIs still to upload, for pending media messages. */
    val pendingUploadsJson: String? = null,
)

/** Pending-action queue (PRD §18.3). */
@Entity(tableName = "pending_actions", indices = [Index("nextRetryAt")])
data class PendingActionEntity(
    @PrimaryKey val opId: String,
    val accountId: String,
    val type: String,
    val payload: String,
    val createdAt: Long = System.currentTimeMillis(),
    val retryCount: Int = 0,
    val lastFailure: String? = null,
    val nextRetryAt: Long = 0,
)

@Dao
interface CacheDao {
    @Query("SELECT * FROM cache_entries WHERE `key` = :key") suspend fun get(key: String): CacheEntry?
    @Query("SELECT * FROM cache_entries WHERE `key` = :key") fun observe(key: String): Flow<CacheEntry?>
    @Upsert suspend fun put(entry: CacheEntry)
    @Query("DELETE FROM cache_entries WHERE `key` = :key") suspend fun delete(key: String)
    @Query("DELETE FROM cache_entries WHERE `key` LIKE :prefix || '%'") suspend fun deletePrefix(prefix: String)
    @Query("DELETE FROM cache_entries WHERE updatedAt < :before") suspend fun deleteOlderThan(before: Long)
}

@Dao
interface DraftDao {
    @Query("SELECT * FROM drafts WHERE `key` = :key") suspend fun get(key: String): DraftEntity?
    @Upsert suspend fun put(entry: DraftEntity)
    @Query("DELETE FROM drafts WHERE `key` = :key") suspend fun delete(key: String)
}

@Dao
abstract class MessageDao {
    @Query("SELECT * FROM messages WHERE conversationId = :conversationId ORDER BY sortKey DESC LIMIT :limit")
    abstract fun observeLatest(conversationId: String, limit: Int): Flow<List<MessageEntity>>

    @Query("SELECT * FROM messages WHERE clientMessageId = :id") abstract suspend fun byClientId(id: String): MessageEntity?
    @Query("SELECT * FROM messages WHERE serverId = :id") abstract suspend fun byServerId(id: String): MessageEntity?
    @Query("SELECT MAX(sequence) FROM messages WHERE conversationId = :conversationId AND sequence IS NOT NULL")
    abstract suspend fun maxSequence(conversationId: String): Long?
    @Query("SELECT MIN(sequence) FROM messages WHERE conversationId = :conversationId AND sequence IS NOT NULL")
    abstract suspend fun minSequence(conversationId: String): Long?
    @Query("SELECT * FROM messages WHERE localState IN ('PENDING','FAILED','SENDING','UPLOADING') ORDER BY sortKey ASC")
    abstract suspend fun unsent(): List<MessageEntity>
    @Query("SELECT COUNT(*) FROM messages WHERE conversationId = :conversationId") abstract suspend fun count(conversationId: String): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE) abstract suspend fun insert(entity: MessageEntity)
    @Insert(onConflict = OnConflictStrategy.REPLACE) abstract suspend fun insertAll(entities: List<MessageEntity>)
    @Query("UPDATE messages SET localState = :state, failure = :failure WHERE clientMessageId = :id")
    abstract suspend fun setState(id: String, state: String, failure: String?)
    @Query("DELETE FROM messages WHERE clientMessageId = :id") abstract suspend fun delete(id: String)
    @Query("DELETE FROM messages WHERE conversationId = :conversationId") abstract suspend fun deleteConversation(conversationId: String)
    @Query("DELETE FROM messages WHERE conversationId = :conversationId AND sequence IS NOT NULL AND sequence <= :upTo")
    abstract suspend fun deleteUpTo(conversationId: String, upTo: Long)

    /** Inserts server messages, replacing optimistic copies with the same client id or server id. */
    @Transaction
    open suspend fun upsertServer(entities: List<MessageEntity>) {
        for (e in entities) {
            val byServer = e.serverId?.let { byServerId(it) }
            if (byServer != null && byServer.clientMessageId != e.clientMessageId) delete(byServer.clientMessageId)
            insert(e)
        }
    }
}

@Dao
interface PendingActionDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun enqueue(action: PendingActionEntity)
    @Query("SELECT * FROM pending_actions WHERE nextRetryAt <= :now ORDER BY createdAt ASC LIMIT 50")
    suspend fun due(now: Long): List<PendingActionEntity>
    @Query("SELECT * FROM pending_actions ORDER BY createdAt ASC") fun observeAll(): Flow<List<PendingActionEntity>>
    @Query("SELECT COUNT(*) FROM pending_actions") suspend fun count(): Int
    @Query("SELECT MIN(nextRetryAt) FROM pending_actions") suspend fun nextDue(): Long?
    @Query("DELETE FROM pending_actions WHERE opId = :opId") suspend fun remove(opId: String)
    @Query("UPDATE pending_actions SET retryCount = retryCount + 1, lastFailure = :failure, nextRetryAt = :nextRetryAt WHERE opId = :opId")
    suspend fun reschedule(opId: String, failure: String, nextRetryAt: Long)
}

@Database(
    entities = [CacheEntry::class, DraftEntity::class, MessageEntity::class, PendingActionEntity::class],
    version = 1,
    exportSchema = true,
)
abstract class AccountDatabase : RoomDatabase() {
    abstract fun cache(): CacheDao
    abstract fun drafts(): DraftDao
    abstract fun messages(): MessageDao
    abstract fun pendingActions(): PendingActionDao
}
