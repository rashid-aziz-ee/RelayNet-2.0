package com.example.relaynet.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface MessageDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun insert(message: Message)

    @Query("SELECT * FROM messages ORDER BY originTimestamp ASC")
    fun getAllMessages(): Flow<List<Message>>

    @Query("SELECT EXISTS(SELECT 1 FROM messages WHERE messageId = :messageId)")
    fun existsById(messageId: String): Boolean

    @Query("SELECT messageId FROM messages")
    fun getAllMessageIds(): List<String>

    @Query("UPDATE messages SET deliveryStatus = :status, ttl = :ttl WHERE messageId = :messageId AND isMine = 1")
    fun updateOutgoingStatus(messageId: String, status: String, ttl: Int)

    @Query("SELECT * FROM messages WHERE messageId = :messageId LIMIT 1")
    fun getMessageById(messageId: String): Message?

    // Delete a single message by its ID
    @Query("DELETE FROM messages WHERE messageId = :messageId")
    fun deleteById(messageId: String)

    // Delete public group messages
    @Query("DELETE FROM messages WHERE isBroadcast = 1 OR recipientId = '' OR recipientId IS NULL")
    fun deleteGroupMessages()

    // Delete private 1-on-1 messages with a specific peer
    @Query("DELETE FROM messages WHERE isBroadcast = 0 AND (recipientId = :peerId OR senderId = :peerId)")
    fun deleteConversationWithPeer(peerId: String)

    // Wipe the whole local chat history
    @Query("DELETE FROM messages")
    fun deleteAll()
}