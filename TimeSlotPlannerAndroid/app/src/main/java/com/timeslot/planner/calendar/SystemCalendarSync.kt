package com.timeslot.planner.calendar

import android.Manifest
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.provider.CalendarContract
import androidx.core.content.ContextCompat
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.*

object SystemCalendarSync {

    fun queryEventsJson(context: Context, dateStr: String): String {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CALENDAR) != PackageManager.PERMISSION_GRANTED) {
            return "[]"
        }
        val sdf = SimpleDateFormat("yyyy-MM-dd", Locale.getDefault())
        val baseDate = sdf.parse(dateStr) ?: return "[]"
        val cal = Calendar.getInstance().apply {
            time = baseDate
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
        }
        val startMillis = cal.timeInMillis
        val endMillis = startMillis + 24 * 60 * 60 * 1000L

        val uri = CalendarContract.Instances.CONTENT_URI.buildUpon()
            .appendPath(startMillis.toString())
            .appendPath(endMillis.toString())
            .build()

        val projection = arrayOf(
            CalendarContract.Instances.EVENT_ID,
            CalendarContract.Instances.TITLE,
            CalendarContract.Instances.BEGIN,
            CalendarContract.Instances.END,
            CalendarContract.Instances.EVENT_LOCATION
        )

        val arr = JSONArray()
        context.contentResolver.query(uri, projection, null, null, "${CalendarContract.Instances.BEGIN} ASC")?.use { cursor ->
            while (cursor.moveToNext()) {
                val id = cursor.getLong(0).toString()
                val title = cursor.getString(1) ?: continue
                val begin = cursor.getLong(2)
                val end = cursor.getLong(3)
                val loc = cursor.getString(4) ?: ""

                val cStart = Calendar.getInstance().apply { timeInMillis = begin }
                val cEnd = Calendar.getInstance().apply { timeInMillis = end }
                val sMin = cStart.get(Calendar.HOUR_OF_DAY) * 60 + cStart.get(Calendar.MINUTE)
                val eMin = cEnd.get(Calendar.HOUR_OF_DAY) * 60 + cEnd.get(Calendar.MINUTE)
                if (eMin > sMin) {
                    val obj = JSONObject()
                    obj.put("id", "sys-$id-$sMin")
                    obj.put("date", dateStr)
                    obj.put("title", title)
                    obj.put("startMin", sMin)
                    obj.put("endMin", eMin)
                    obj.put("location", loc)
                    obj.put("source", "system")
                    arr.put(obj)
                }
            }
        }
        return arr.toString()
    }

    fun insertEvent(
        context: Context,
        dateStr: String,
        startMin: Int,
        endMin: Int,
        title: String,
        description: String,
        location: String
    ): Boolean {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_CALENDAR) != PackageManager.PERMISSION_GRANTED) {
            return false
        }
        val calId = getPrimaryCalendarId(context) ?: return false
        val sdf = SimpleDateFormat("yyyy-MM-dd", Locale.getDefault())
        val baseDate = sdf.parse(dateStr) ?: return false

        val startCal = Calendar.getInstance().apply {
            time = baseDate
            set(Calendar.HOUR_OF_DAY, startMin / 60)
            set(Calendar.MINUTE, startMin % 60)
            set(Calendar.SECOND, 0)
        }
        val endCal = Calendar.getInstance().apply {
            time = baseDate
            set(Calendar.HOUR_OF_DAY, endMin / 60)
            set(Calendar.MINUTE, endMin % 60)
            set(Calendar.SECOND, 0)
        }

        val values = ContentValues().apply {
            put(CalendarContract.Events.DTSTART, startCal.timeInMillis)
            put(CalendarContract.Events.DTEND, endCal.timeInMillis)
            put(CalendarContract.Events.TITLE, title)
            put(CalendarContract.Events.DESCRIPTION, description)
            put(CalendarContract.Events.EVENT_LOCATION, location)
            put(CalendarContract.Events.CALENDAR_ID, calId)
            put(CalendarContract.Events.EVENT_TIMEZONE, TimeZone.getDefault().id)
        }
        val uri = context.contentResolver.insert(CalendarContract.Events.CONTENT_URI, values) ?: return false
        val eventId = uri.lastPathSegment?.toLongOrNull() ?: return true
        val rem = ContentValues().apply {
            put(CalendarContract.Reminders.MINUTES, 15)
            put(CalendarContract.Reminders.EVENT_ID, eventId)
            put(CalendarContract.Reminders.METHOD, CalendarContract.Reminders.METHOD_ALERT)
        }
        context.contentResolver.insert(CalendarContract.Reminders.CONTENT_URI, rem)
        return true
    }

    private fun getPrimaryCalendarId(context: Context): Long? {
        val projection = arrayOf(CalendarContract.Calendars._ID, CalendarContract.Calendars.IS_PRIMARY)
        context.contentResolver.query(CalendarContract.Calendars.CONTENT_URI, projection, null, null, null)?.use { c ->
            var fallback: Long? = null
            while (c.moveToNext()) {
                val id = c.getLong(0)
                if (fallback == null) fallback = id
                if (c.getInt(1) == 1) return id
            }
            return fallback
        }
        return null
    }
}
