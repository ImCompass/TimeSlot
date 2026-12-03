package com.timeslot.planner.db

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import org.json.JSONArray
import org.json.JSONObject

class TimeSlotDbHelper(context: Context) : SQLiteOpenHelper(context, DB_NAME, null, DB_VERSION) {

    companion object {
        const val DB_NAME = "timeslot_planner.db"
        const val DB_VERSION = 2
    }

    override fun onConfigure(db: SQLiteDatabase) {
        super.onConfigure(db)
        db.setForeignKeyConstraintsEnabled(true)
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("""
            CREATE TABLE IF NOT EXISTS tasks (
                id TEXT PRIMARY KEY,
                title TEXT NOT NULL,
                category TEXT NOT NULL,
                scope TEXT NOT NULL DEFAULT 'short',
                due_date TEXT DEFAULT '',
                duration INTEGER DEFAULT 60,
                note TEXT DEFAULT '',
                completed INTEGER DEFAULT 0,
                study_status TEXT DEFAULT '',
                expanded INTEGER DEFAULT 0,
                sched_date TEXT,
                sched_start_min INTEGER,
                sched_end_min INTEGER,
                sort_order INTEGER DEFAULT 0,
                updated_at INTEGER DEFAULT 0
            )
        """.trimIndent())

        db.execSQL("""
            CREATE TABLE IF NOT EXISTS sub_items (
                id TEXT PRIMARY KEY,
                task_id TEXT NOT NULL,
                text TEXT NOT NULL,
                done INTEGER DEFAULT 0,
                sort_order INTEGER DEFAULT 0,
                FOREIGN KEY (task_id) REFERENCES tasks(id) ON DELETE CASCADE
            )
        """.trimIndent())

        db.execSQL("""
            CREATE TABLE IF NOT EXISTS calendar_events (
                id TEXT PRIMARY KEY,
                date TEXT NOT NULL,
                title TEXT NOT NULL,
                start_min INTEGER NOT NULL,
                end_min INTEGER NOT NULL,
                location TEXT DEFAULT '',
                source TEXT DEFAULT 'manual',
                note TEXT DEFAULT '',
                sub_items_json TEXT DEFAULT '[]'
            )
        """.trimIndent())

        db.execSQL("""
            CREATE TABLE IF NOT EXISTS app_settings (
                key TEXT PRIMARY KEY,
                value TEXT NOT NULL
            )
        """.trimIndent())
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            try { db.execSQL("ALTER TABLE calendar_events ADD COLUMN note TEXT DEFAULT ''") } catch (_: Exception) {}
            try { db.execSQL("ALTER TABLE calendar_events ADD COLUMN sub_items_json TEXT DEFAULT '[]'") } catch (_: Exception) {}
        }
    }

    fun hasAnyTasks(): Boolean {
        readableDatabase.rawQuery("SELECT COUNT(*) FROM tasks", null).use { c ->
            return c.moveToFirst() && c.getInt(0) > 0
        }
    }

    fun hasAnyData(): Boolean {
        val db = readableDatabase
        val tables = listOf("tasks", "calendar_events", "app_settings")
        for (tbl in tables) {
            db.rawQuery("SELECT COUNT(*) FROM $tbl", null).use { c ->
                if (c.moveToFirst() && c.getInt(0) > 0) return true
            }
        }
        return false
    }

    fun saveFullStateJson(jsonStr: String) {
        val root = JSONObject(jsonStr)
        val db = writableDatabase
        db.beginTransaction()
        try {
            // 1. Save tasks & sub_items
            val tasksArr = root.optJSONArray("tasks") ?: JSONArray()
            db.delete("sub_items", null, null)
            db.delete("tasks", null, null)
            val now = System.currentTimeMillis()
            for (i in 0 until tasksArr.length()) {
                val t = tasksArr.getJSONObject(i)
                val sched = t.optJSONObject("scheduled")
                val cv = ContentValues().apply {
                    put("id", t.getString("id"))
                    put("title", t.optString("title", ""))
                    put("category", t.optString("category", "homework"))
                    put("scope", t.optString("scope", "short"))
                    put("due_date", t.optString("dueDate", ""))
                    put("duration", t.optInt("duration", 60))
                    put("note", t.optString("note", ""))
                    put("completed", if (t.optBoolean("completed", false)) 1 else 0)
                    put("study_status", t.optString("studyStatus", ""))
                    put("expanded", if (t.optBoolean("expanded", false)) 1 else 0)
                    if (sched != null) {
                        put("sched_date", sched.optString("date", ""))
                        put("sched_start_min", sched.optInt("startMin", 0))
                        put("sched_end_min", sched.optInt("endMin", 0))
                    } else {
                        putNull("sched_date")
                        putNull("sched_start_min")
                        putNull("sched_end_min")
                    }
                    put("sort_order", i)
                    put("updated_at", now)
                }
                db.insertWithOnConflict("tasks", null, cv, SQLiteDatabase.CONFLICT_REPLACE)

                val subs = t.optJSONArray("subItems") ?: JSONArray()
                for (j in 0 until subs.length()) {
                    val s = subs.getJSONObject(j)
                    val scv = ContentValues().apply {
                        put("id", s.optString("id", "s-${i}-${j}"))
                        put("task_id", t.getString("id"))
                        put("text", s.optString("text", ""))
                        put("done", if (s.optBoolean("done", false)) 1 else 0)
                        put("sort_order", j)
                    }
                    db.insertWithOnConflict("sub_items", null, scv, SQLiteDatabase.CONFLICT_REPLACE)
                }
            }

            // 2. Save calendar events (with per-event note & subItems)
            val evArr = root.optJSONArray("calendarEvents") ?: JSONArray()
            db.delete("calendar_events", null, null)
            for (i in 0 until evArr.length()) {
                val e = evArr.getJSONObject(i)
                val evSubs = e.optJSONArray("subItems") ?: JSONArray()
                val ecv = ContentValues().apply {
                    put("id", e.optString("id", "ev-$i"))
                    put("date", e.optString("date", ""))
                    put("title", e.optString("title", ""))
                    put("start_min", e.optInt("startMin", 0))
                    put("end_min", e.optInt("endMin", 0))
                    put("location", e.optString("location", ""))
                    put("source", e.optString("source", "manual"))
                    put("note", e.optString("note", ""))
                    put("sub_items_json", evSubs.toString())
                }
                db.insertWithOnConflict("calendar_events", null, ecv, SQLiteDatabase.CONFLICT_REPLACE)
            }

            // 3. Save settings & app preferences
            val settingsObj = root.optJSONObject("settings")
            if (settingsObj != null) {
                val setCv = ContentValues().apply {
                    put("key", "reminder_settings")
                    put("value", settingsObj.toString())
                }
                db.insertWithOnConflict("app_settings", null, setCv, SQLiteDatabase.CONFLICT_REPLACE)
            }

            val prefsObj = JSONObject().apply {
                if (root.has("themeMode")) put("themeMode", root.optString("themeMode", "system"))
                if (root.has("showCompleted")) put("showCompleted", root.optBoolean("showCompleted", false))
                if (root.has("activeCategory")) put("activeCategory", root.optString("activeCategory", "all"))
                if (root.has("homeworkScope")) put("homeworkScope", root.optString("homeworkScope", "all"))
                val cats = root.optJSONArray("categories")
                if (cats != null) put("categories", cats)
                val rests = root.optJSONArray("restBlocks")
                if (rests != null) put("restBlocks", rests)
                val whitelist = root.optJSONArray("focusWhitelist")
                if (whitelist != null) put("focusWhitelist", whitelist)
            }
            val prefCv = ContentValues().apply {
                put("key", "app_preferences")
                put("value", prefsObj.toString())
            }
            db.insertWithOnConflict("app_settings", null, prefCv, SQLiteDatabase.CONFLICT_REPLACE)

            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun loadFullStateJson(): String {
        val db = readableDatabase
        val root = JSONObject()

        // Load tasks + sub_items
        val subMap = mutableMapOf<String, JSONArray>()
        db.rawQuery("SELECT id, task_id, text, done FROM sub_items ORDER BY sort_order ASC", null).use { c ->
            while (c.moveToNext()) {
                val taskId = c.getString(1)
                val arr = subMap.getOrPut(taskId) { JSONArray() }
                arr.put(JSONObject().apply {
                    put("id", c.getString(0))
                    put("text", c.getString(2))
                    put("done", c.getInt(3) == 1)
                })
            }
        }

        val tasksArr = JSONArray()
        db.rawQuery(
            "SELECT id, title, category, scope, due_date, duration, note, completed, study_status, expanded, sched_date, sched_start_min, sched_end_min FROM tasks ORDER BY sort_order ASC",
            null
        ).use { c ->
            while (c.moveToNext()) {
                val id = c.getString(0)
                val tObj = JSONObject().apply {
                    put("id", id)
                    put("title", c.getString(1))
                    put("category", c.getString(2))
                    put("scope", c.getString(3))
                    put("dueDate", c.getString(4))
                    put("duration", c.getInt(5))
                    put("note", c.getString(6))
                    put("completed", c.getInt(7) == 1)
                    val ss = c.getString(8)
                    if (!ss.isNullOrEmpty()) put("studyStatus", ss)
                    put("expanded", c.getInt(9) == 1)
                    val sDate = c.getString(10)
                    if (!sDate.isNullOrEmpty()) {
                        put("scheduled", JSONObject().apply {
                            put("date", sDate)
                            put("startMin", c.getInt(11))
                            put("endMin", c.getInt(12))
                        })
                    } else {
                        put("scheduled", JSONObject.NULL)
                    }
                    put("subItems", subMap[id] ?: JSONArray())
                }
                tasksArr.put(tObj)
            }
        }
        root.put("tasks", tasksArr)

        // Load calendar events
        val evArr = JSONArray()
        db.rawQuery("SELECT id, date, title, start_min, end_min, location, source, note, sub_items_json FROM calendar_events", null).use { c ->
            while (c.moveToNext()) {
                val subsJson = try { JSONArray(c.getString(8) ?: "[]") } catch (_: Exception) { JSONArray() }
                evArr.put(JSONObject().apply {
                    put("id", c.getString(0))
                    put("date", c.getString(1))
                    put("title", c.getString(2))
                    put("startMin", c.getInt(3))
                    put("endMin", c.getInt(4))
                    put("location", c.getString(5))
                    put("source", c.getString(6))
                    put("note", c.getString(7) ?: "")
                    put("subItems", subsJson)
                })
            }
        }
        root.put("calendarEvents", evArr)

        // Load settings & app preferences
        db.rawQuery("SELECT value FROM app_settings WHERE key = 'reminder_settings'", null).use { c ->
            if (c.moveToFirst()) {
                try {
                    root.put("settings", JSONObject(c.getString(0)))
                } catch (_: Exception) {}
            }
        }
        db.rawQuery("SELECT value FROM app_settings WHERE key = 'app_preferences'", null).use { c ->
            if (c.moveToFirst()) {
                try {
                    val prefs = JSONObject(c.getString(0))
                    val keys = prefs.keys()
                    while (keys.hasNext()) {
                        val k = keys.next()
                        root.put(k, prefs.get(k))
                    }
                } catch (_: Exception) {}
            }
        }

        return root.toString()
    }
}
