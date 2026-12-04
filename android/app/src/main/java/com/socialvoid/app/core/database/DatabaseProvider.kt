package com.socialvoid.app.core.database

import android.content.Context
import androidx.room.Room
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * One Room database per Social Void account, so cached private data of one account is never
 * readable while another account is active (PRD §4.7, §5.5).
 */
@Singleton
class DatabaseProvider @Inject constructor(@ApplicationContext private val context: Context) {
    private val open = mutableMapOf<String, AccountDatabase>()

    private fun name(userId: String) = "sv_account_${userId.replace(Regex("[^A-Za-z0-9-]"), "")}.db"

    @Synchronized
    fun get(userId: String): AccountDatabase = open.getOrPut(userId) {
        Room.databaseBuilder(context, AccountDatabase::class.java, name(userId))
            .fallbackToDestructiveMigration()
            .build()
    }

    @Synchronized
    fun close(userId: String) {
        open.remove(userId)?.close()
    }

    /** Removes every locally cached byte of an account (used on sign-out / account removal). */
    @Synchronized
    fun delete(userId: String) {
        close(userId)
        context.deleteDatabase(name(userId))
    }
}
