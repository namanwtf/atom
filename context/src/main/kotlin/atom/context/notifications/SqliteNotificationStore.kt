package atom.context.notifications

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import atom.core.io.AtRest

/**
 * Notification history on disk, in Atom's private storage. Excluded from backups by the app (allowBackup=false). Title,
 * text and conversation name are sealed with the at-rest key ([AtRest]); a text search therefore opens the rows of
 * the time window (at most 1000) and matches them here instead of in SQL.
 */
class SqliteNotificationStore(context: Context) :
    SQLiteOpenHelper(context.applicationContext, "atom4_notification_history.db", null, 1), NotificationStore {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE n (id INTEGER PRIMARY KEY AUTOINCREMENT, posted INTEGER NOT NULL, pkg TEXT NOT NULL, " +
                "app TEXT NOT NULL, nkey TEXT NOT NULL, title TEXT NOT NULL, body TEXT NOT NULL, convo TEXT, category TEXT)",
        )
        db.execSQL("CREATE INDEX n_posted ON n(posted)")
        db.execSQL("CREATE INDEX n_key ON n(nkey, id)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit

    private fun row(c: Cursor) = NotificationRecord(
        id = c.getLong(0), postedAt = c.getLong(1), packageName = c.getString(2), appLabel = c.getString(3), key = c.getString(4),
        title = unseal(c.getString(5)), text = unseal(c.getString(6)), conversation = c.getString(7)?.let(::unseal), category = c.getString(8),
    )

    private fun unseal(v: String): String = AtRest.openTextOr(v, "")

    private val cols = "id, posted, pkg, app, nkey, title, body, convo, category"

    override fun insert(r: NotificationRecord): Long = writableDatabase.insert(
        "n", null,
        ContentValues().apply {
            put("posted", r.postedAt); put("pkg", r.packageName); put("app", r.appLabel); put("nkey", r.key)
            put("title", AtRest.sealText(r.title)); put("body", AtRest.sealText(r.text))
            put("convo", r.conversation?.let(AtRest::sealText)); put("category", r.category)
        },
    )

    override fun lastForKey(key: String): NotificationRecord? =
        readableDatabase.rawQuery("SELECT $cols FROM n WHERE nkey = ? ORDER BY id DESC LIMIT 1", arrayOf(key)).use { c ->
            if (c.moveToFirst()) row(c) else null
        }

    override fun deleteOlderThan(cutoffMillis: Long): Int = writableDatabase.delete("n", "posted < ?", arrayOf(cutoffMillis.toString()))

    override fun trimTo(max: Int): Int =
        writableDatabase.delete("n", "id NOT IN (SELECT id FROM n ORDER BY posted DESC, id DESC LIMIT $max)", null)

    override fun count(): Int = readableDatabase.rawQuery("SELECT COUNT(*) FROM n", null).use { if (it.moveToFirst()) it.getInt(0) else 0 }

    override fun search(query: String?, packageName: String?, sinceMillis: Long?, offset: Int, limit: Int): Pair<List<NotificationRecord>, Int> {
        val where = mutableListOf<String>()
        val args = mutableListOf<String>()
        if (packageName != null) {
            where += "pkg = ?"
            args += packageName
        }
        if (sinceMillis != null) {
            where += "posted >= ?"
            args += sinceMillis.toString()
        }
        val clause = if (where.isEmpty()) "" else "WHERE " + where.joinToString(" AND ")
        val db = readableDatabase
        if (query == null) {
            val total = db.rawQuery("SELECT COUNT(*) FROM n $clause", args.toTypedArray()).use { if (it.moveToFirst()) it.getInt(0) else 0 }
            val page = db.rawQuery("SELECT $cols FROM n $clause ORDER BY posted DESC, id DESC LIMIT $limit OFFSET $offset", args.toTypedArray()).use { rows(it) }
            return page to total
        }
        val matches = db.rawQuery("SELECT $cols FROM n $clause ORDER BY posted DESC, id DESC", args.toTypedArray()).use { rows(it) }
            .filter { r -> listOfNotNull(r.title, r.text, r.appLabel, r.conversation).any { it.contains(query, ignoreCase = true) } }
        return matches.drop(offset).take(limit) to matches.size
    }

    private fun rows(c: Cursor): List<NotificationRecord> {
        val out = ArrayList<NotificationRecord>()
        while (c.moveToNext()) out += row(c)
        return out
    }

    /** Seals rows saved before encryption at rest; returns how many. */
    override fun sealOld(): Int {
        if (!AtRest.ready()) return 0
        val db = writableDatabase
        class Plain(val id: Long, val title: String, val body: String, val convo: String?)
        val plain = db.rawQuery("SELECT id, title, body, convo FROM n", null).use { c ->
            val out = ArrayList<Plain>()
            while (c.moveToNext()) {
                val p = Plain(c.getLong(0), c.getString(1).orEmpty(), c.getString(2).orEmpty(), c.getString(3))
                if (listOfNotNull(p.title, p.body, p.convo).any { it.isNotEmpty() && !AtRest.isSealedText(it) }) out += p
            }
            out
        }
        plain.forEach { p ->
            db.update(
                "n",
                ContentValues().apply {
                    put("title", seal(p.title)); put("body", seal(p.body)); put("convo", p.convo?.let(::seal))
                },
                "id = ?", arrayOf(p.id.toString()),
            )
        }
        return plain.size
    }

    private fun seal(v: String): String = if (AtRest.isSealedText(v)) v else AtRest.sealText(v)

    override fun byId(id: Long): NotificationRecord? =
        readableDatabase.rawQuery("SELECT $cols FROM n WHERE id = ?", arrayOf(id.toString())).use { if (it.moveToFirst()) row(it) else null }

    override fun clear() {
        writableDatabase.delete("n", null, null)
    }
}
