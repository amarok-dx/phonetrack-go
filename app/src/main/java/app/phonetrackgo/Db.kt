package app.phonetrackgo

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

class Db private constructor(c: Context) : SQLiteOpenHelper(c, "track.db", null, 1) {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE p(id INTEGER PRIMARY KEY, ts INTEGER, lat REAL, lon REAL, acc REAL, alt REAL, speed REAL, bearing REAL, bat INTEGER, sent INTEGER DEFAULT 0)")
        db.execSQL("CREATE INDEX p_ts ON p(ts)")
    }
    override fun onUpgrade(db: SQLiteDatabase, a: Int, b: Int) {}

    fun add(f: Fix) {
        writableDatabase.insert("p", null, ContentValues().apply {
            put("ts", f.ts); put("lat", f.lat); put("lon", f.lon); put("acc", f.acc); put("alt", f.alt)
            put("speed", f.speed); put("bearing", f.bearing); put("bat", f.bat)
        })
    }

    private fun read(c: Cursor): List<Pair<Long, Fix>> = c.use {
        val out = ArrayList<Pair<Long, Fix>>()
        while (c.moveToNext()) out.add(c.getLong(0) to Fix(
            c.getLong(1), c.getDouble(2), c.getDouble(3), c.getFloat(4),
            if (c.isNull(5)) null else c.getDouble(5),
            if (c.isNull(6)) null else c.getFloat(6),
            if (c.isNull(7)) null else c.getFloat(7),
            if (c.isNull(8)) null else c.getInt(8)))
        out
    }

    private val cols = "id,ts,lat,lon,acc,alt,speed,bearing,bat"
    fun between(from: Long, to: Long) =
        read(readableDatabase.rawQuery("SELECT $cols FROM p WHERE ts>=? AND ts<? ORDER BY ts", arrayOf("$from", "$to"))).map { it.second }
    fun unsent(limit: Int = 500) = read(readableDatabase.rawQuery("SELECT $cols FROM p WHERE sent=0 ORDER BY id LIMIT $limit", null))
    fun markSent(upToId: Long) { writableDatabase.execSQL("UPDATE p SET sent=1 WHERE sent=0 AND id<=?", arrayOf<Any>(upToId)) }
    fun pending(): Int = readableDatabase.rawQuery("SELECT COUNT(*) FROM p WHERE sent=0", null).use { it.moveToFirst(); it.getInt(0) }

    companion object {
        @Volatile private var inst: Db? = null
        fun get(c: Context) = inst ?: synchronized(this) { inst ?: Db(c.applicationContext).also { inst = it } }
    }
}
