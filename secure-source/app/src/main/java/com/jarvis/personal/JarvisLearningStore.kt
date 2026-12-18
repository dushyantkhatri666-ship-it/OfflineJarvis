package com.jarvis.personal

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import java.util.Locale

/**
 * Explicit, user-approved corrections for speech recognition.
 * Stores text only; it never records microphone audio or passwords.
 */
class JarvisLearningStore(context: Context) :
    SQLiteOpenHelper(context.applicationContext, "jarvis-learning.db", null, 1) {

    data class Correction(
        val heardText: String,
        val correctedText: String,
        val appPackage: String?,
        val updatedAt: Long,
        val lastSucceeded: Boolean?
    )

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE corrections (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                normalized_heard TEXT NOT NULL UNIQUE,
                heard_text TEXT NOT NULL,
                corrected_text TEXT NOT NULL,
                app_package TEXT,
                updated_at INTEGER NOT NULL,
                last_seen_at INTEGER NOT NULL,
                last_succeeded INTEGER
            )""".trimIndent()
        )
        db.execSQL("CREATE INDEX corrections_updated_at ON corrections(updated_at DESC)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        // Future schema changes must be additive and preserve the user's local learning data.
    }

    fun saveCorrection(heard: String, corrected: String, appPackage: String? = null): Boolean {
        val heardValue = heard.trim().take(500)
        val correctedValue = corrected.trim().take(500)
        val key = normalize(heardValue)
        if (key.isBlank() || normalize(correctedValue).isBlank() || key == normalize(correctedValue)) return false

        val now = System.currentTimeMillis()
        val values = ContentValues().apply {
            put("normalized_heard", key)
            put("heard_text", heardValue)
            put("corrected_text", correctedValue)
            if (appPackage.isNullOrBlank()) putNull("app_package") else put("app_package", appPackage.take(180))
            put("updated_at", now)
            put("last_seen_at", now)
            putNull("last_succeeded")
        }
        return writableDatabase.insertWithOnConflict(
            "corrections", null, values, SQLiteDatabase.CONFLICT_REPLACE
        ) != -1L
    }

    fun correctedCommand(heard: String): String? {
        val key = normalize(heard)
        if (key.isBlank()) return null
        readableDatabase.query(
            "corrections",
            arrayOf("corrected_text"),
            "normalized_heard = ?",
            arrayOf(key),
            null, null, null, "1"
        ).use { cursor ->
            if (!cursor.moveToFirst()) return null
            val corrected = cursor.getString(0)
            writableDatabase.execSQL(
                "UPDATE corrections SET last_seen_at = ? WHERE normalized_heard = ?",
                arrayOf(System.currentTimeMillis(), key)
            )
            return corrected
        }
    }

    fun recordOutcome(command: String, succeeded: Boolean) {
        val key = normalize(command)
        if (key.isBlank()) return
        writableDatabase.execSQL(
            "UPDATE corrections SET last_succeeded = ?, last_seen_at = ? WHERE normalized_heard = ?",
            arrayOf(if (succeeded) 1 else 0, System.currentTimeMillis(), key)
        )
    }

    fun recentCorrections(limit: Int = 30): List<Correction> {
        val result = mutableListOf<Correction>()
        readableDatabase.query(
            "corrections",
            arrayOf("heard_text", "corrected_text", "app_package", "updated_at", "last_succeeded"),
            null, null, null, null, "updated_at DESC", limit.coerceIn(1, 100).toString()
        ).use { cursor ->
            while (cursor.moveToNext()) {
                result.add(
                    Correction(
                        heardText = cursor.getString(0),
                        correctedText = cursor.getString(1),
                        appPackage = if (cursor.isNull(2)) null else cursor.getString(2),
                        updatedAt = cursor.getLong(3),
                        lastSucceeded = if (cursor.isNull(4)) null else cursor.getInt(4) == 1
                    )
                )
            }
        }
        return result
    }

    fun deleteCorrection(heard: String): Boolean {
        val key = normalize(heard)
        if (key.isBlank()) return false
        return writableDatabase.delete("corrections", "normalized_heard = ?", arrayOf(key)) > 0
    }

    private fun normalize(value: String): String =
        value.lowercase(Locale.ROOT)
            .replace(Regex("[^\\p{L}\\p{N}\\s]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
}
