package com.example

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

@Database(
    entities = [
        LocalFolderEntity::class,
        LocalMediaEntity::class,
        LocalSyncStateEntity::class
    ],
    version = 1,
    exportSchema = false
)
abstract class LocalMediaDatabase : RoomDatabase() {
    abstract fun localMediaDao(): LocalMediaDao

    companion object {
        private const val DB_NAME = "wdmedia_local_index.db"

        @Volatile
        private var INSTANCE: LocalMediaDatabase? = null

        fun getInstance(context: Context): LocalMediaDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    LocalMediaDatabase::class.java,
                    DB_NAME
                )
                    .setJournalMode(JournalMode.WRITE_AHEAD_LOGGING)
                    .fallbackToDestructiveMigration(true)
                    .build()
                    .also { INSTANCE = it }
            }
        }
    }
}
