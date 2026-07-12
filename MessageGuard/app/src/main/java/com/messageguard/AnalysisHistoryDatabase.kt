package com.messageguard

import android.content.Context
import androidx.room.*

@Database(entities = [AnalysisResult::class], version = 2, exportSchema = false)
@TypeConverters(StringListConverter::class, VerdictConverter::class)
abstract class AnalysisHistoryDatabase : RoomDatabase() {
    abstract fun dao(): AnalysisHistoryDao

    companion object {
        @Volatile private var INSTANCE: AnalysisHistoryDatabase? = null
        fun getInstance(context: Context): AnalysisHistoryDatabase =
            INSTANCE ?: synchronized(this) {
                Room.databaseBuilder(
                    context.applicationContext,
                    AnalysisHistoryDatabase::class.java,
                    "messageguard_db"
                )
                .fallbackToDestructiveMigration()
                .build().also { INSTANCE = it }
            }
    }
}
