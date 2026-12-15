package com.example.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import com.example.core.common.AppConstants

@Database(
    entities = [ProjectDraftEntity::class],
    version = 1,
    exportSchema = true
)
abstract class PixelEdgeDatabase : RoomDatabase() {
    abstract fun projectDraftDao(): ProjectDraftDao

    companion object {
        fun build(context: Context): PixelEdgeDatabase =
            Room.databaseBuilder(
                context.applicationContext,
                PixelEdgeDatabase::class.java,
                AppConstants.DATABASE_NAME
            ).build()
    }
}
