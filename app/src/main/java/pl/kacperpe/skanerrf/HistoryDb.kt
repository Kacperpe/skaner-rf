package pl.kacperpe.skanerrf

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

class HistoryDb private constructor(ctx: Context) : SQLiteOpenHelper(ctx, "historia.db", null, 1) {

    companion object {
        @Volatile private var inst: HistoryDb? = null
        fun get(ctx: Context): HistoryDb = inst ?: synchronized(this) {
            inst ?: HistoryDb(ctx.applicationContext).also { inst = it }
        }
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("""CREATE TABLE devices(
            key TEXT PRIMARY KEY, type TEXT, mac TEXT, name TEXT, vendor TEXT, tracker TEXT, extra TEXT,
            first_seen INTEGER, last_seen INTEGER, times INTEGER, sessions INTEGER, last_session INTEGER,
            best_rssi INTEGER, lat REAL, lon REAL, freq INTEGER, security TEXT)""")
        db.execSQL("CREATE INDEX idx_last ON devices(last_seen)")
        db.execSQL("""CREATE TABLE sessions(
            id INTEGER PRIMARY KEY AUTOINCREMENT, start INTEGER, end_time INTEGER, devices INTEGER, new_devices INTEGER)""")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldV: Int, newV: Int) {}

    fun loadKnownKeys(): Set<String> {
        val s = HashSet<String>()
        readableDatabase.rawQuery("SELECT key FROM devices", null).use { c -> while (c.moveToNext()) s += c.getString(0) }
        return s
    }

    fun startSession(): Long = writableDatabase.insert("sessions", null, ContentValues().apply {
        put("start", System.currentTimeMillis()); put("end_time", System.currentTimeMillis())
        put("devices", 0); put("new_devices", 0)
    })

    fun updateSession(id: Long) {
        val all = Store.devices.values
        writableDatabase.update("sessions", ContentValues().apply {
            put("end_time", System.currentTimeMillis())
            put("devices", all.size)
            put("new_devices", all.count { it.isNew })
        }, "id=?", arrayOf(id.toString()))
    }

    /** Zapisuje zmienione urządzenia z bieżącej sesji. */
    fun flush(sessionId: Long) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            for (d in Store.devices.values) {
                if (!d.dirty) continue
                synchronized(d) {
                    d.dirty = false
                    val c = db.rawQuery("SELECT times, sessions, last_session, best_rssi, first_seen FROM devices WHERE key=?", arrayOf(d.key))
                    val exists = c.moveToFirst()
                    val prevTimes = if (exists) c.getInt(0) else 0
                    val prevSessions = if (exists) c.getInt(1) else 0
                    val lastSession = if (exists) c.getLong(2) else -1L
                    val prevBest = if (exists) c.getInt(3) else -127
                    val first = if (exists) c.getLong(4) else d.firstSeen
                    c.close()
                    val cv = ContentValues().apply {
                        put("key", d.key); put("type", d.type); put("mac", d.mac); put("name", d.name)
                        put("vendor", d.vendor); put("tracker", d.tracker); put("extra", d.extra)
                        put("first_seen", first); put("last_seen", d.lastSeen)
                        put("times", if (lastSession == sessionId) prevTimes else prevTimes + 1)
                        put("sessions", if (lastSession == sessionId) prevSessions else prevSessions + 1)
                        put("last_session", sessionId)
                        put("freq", d.freq); put("security", d.security)
                        if (d.bestRssi >= prevBest || !exists) {
                            put("best_rssi", d.bestRssi)
                            if (d.lat != null) { put("lat", d.lat); put("lon", d.lon) }
                        }
                    }
                    if (exists) db.update("devices", cv, "key=?", arrayOf(d.key))
                    else db.insert("devices", null, cv)
                }
            }
            updateSession(sessionId)
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    data class Row(
        val key: String, val type: String, val mac: String, val name: String, val vendor: String,
        val tracker: String?, val firstSeen: Long, val lastSeen: Long, val sessions: Int,
        val bestRssi: Int, val lat: Double?, val lon: Double?,
    )

    fun devices(query: String, limit: Int = 500, onlyWithPosition: Boolean = false): List<Row> {
        val where = StringBuilder("1=1")
        val args = mutableListOf<String>()
        if (query.isNotBlank()) {
            where.append(" AND (mac LIKE ? OR name LIKE ? OR vendor LIKE ?)")
            repeat(3) { args += "%$query%" }
        }
        if (onlyWithPosition) where.append(" AND lat IS NOT NULL")
        val out = ArrayList<Row>()
        readableDatabase.rawQuery(
            "SELECT key,type,mac,name,vendor,tracker,first_seen,last_seen,sessions,best_rssi,lat,lon FROM devices WHERE $where ORDER BY last_seen DESC LIMIT $limit",
            args.toTypedArray()
        ).use { c ->
            while (c.moveToNext()) out += Row(
                c.getString(0), c.getString(1), c.getString(2), c.getString(3) ?: "", c.getString(4) ?: "",
                c.getString(5), c.getLong(6), c.getLong(7), c.getInt(8), c.getInt(9),
                if (c.isNull(10)) null else c.getDouble(10), if (c.isNull(11)) null else c.getDouble(11),
            )
        }
        return out
    }

    data class Session(val id: Long, val start: Long, val end: Long, val devices: Int, val newDevices: Int)

    fun sessions(limit: Int = 30): List<Session> {
        val out = ArrayList<Session>()
        readableDatabase.rawQuery("SELECT id,start,end_time,devices,new_devices FROM sessions ORDER BY id DESC LIMIT $limit", null).use { c ->
            while (c.moveToNext()) out += Session(c.getLong(0), c.getLong(1), c.getLong(2), c.getInt(3), c.getInt(4))
        }
        return out
    }

    fun totalDevices(): Int = readableDatabase.rawQuery("SELECT COUNT(*) FROM devices", null).use { it.moveToFirst(); it.getInt(0) }

    fun clearAll() {
        writableDatabase.execSQL("DELETE FROM devices")
        writableDatabase.execSQL("DELETE FROM sessions")
    }
}
