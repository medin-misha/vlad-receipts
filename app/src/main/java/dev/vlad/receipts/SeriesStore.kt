package dev.vlad.receipts

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.graphics.Bitmap
import androidx.core.database.sqlite.transaction
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID

data class SeriesItem(val id: String, val label: String, val receipt: Receipt)

data class ReceiptSeries(
    val id: String,
    val created: Long,
    val title: String,
    val auto: Boolean,
    val items: List<SeriesItem> = emptyList()
) {
    companion object {
        fun start(auto: Boolean, titleFormat: String): ReceiptSeries {
            val now = Instant.now()
            val title = now.atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("d MMM · HH:mm:ss", Locale.ENGLISH))
            return ReceiptSeries(UUID.randomUUID().toString(), now.toEpochMilli(), titleFormat.format(Locale.ENGLISH, title), auto)
        }
    }
}

/** Local membership only. The files stay in MediaStore. Run on the archive worker. */
class SeriesStore(context: Context, private val files: ReceiptStore) :
    SQLiteOpenHelper(context, "series.db", null, 1) {
    override fun onConfigure(db: SQLiteDatabase) {
        db.setForeignKeyConstraintsEnabled(true)
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("""CREATE TABLE series (
            id TEXT PRIMARY KEY NOT NULL, created INTEGER NOT NULL,
            title TEXT NOT NULL, auto INTEGER NOT NULL)""")
        db.execSQL("""CREATE TABLE entries (
            position INTEGER PRIMARY KEY AUTOINCREMENT, id TEXT UNIQUE NOT NULL,
            series_id TEXT NOT NULL REFERENCES series(id), media_id INTEGER UNIQUE NOT NULL,
            label TEXT NOT NULL DEFAULT '')""")
        db.execSQL("CREATE INDEX series_items ON entries(series_id, position)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) =
        error("Unsupported series database version $oldVersion")

    fun list(receipts: List<Receipt>): List<ReceiptSeries> {
        val byId = receipts.associateBy { it.uri.lastPathSegment }
        val groups = linkedMapOf<String, ReceiptSeries>()
        val items = mutableMapOf<String, MutableList<SeriesItem>>()
        readableDatabase.rawQuery("""
            SELECT s.id, s.created, s.title, s.auto, e.id, e.media_id, e.label
            FROM series s JOIN entries e ON s.id = e.series_id
            ORDER BY s.created DESC, e.position ASC
        """, null).use { rows ->
            while (rows.moveToNext()) {
                // A user may have deleted a file using the system file manager.
                val receipt = byId[rows.getString(5)] ?: continue
                val id = rows.getString(0)
                val group = items.getOrPut(id) { mutableListOf() }
                groups.getOrPut(id) {
                    ReceiptSeries(id, rows.getLong(1), rows.getString(2), rows.getInt(3) != 0, group)
                }
                group.add(SeriesItem(rows.getString(4), rows.getString(6), receipt))
            }
        }
        return groups.values.toList()
    }

    fun mode(id: String, auto: Boolean) {
        writableDatabase.update("series", ContentValues().apply { put("auto", auto) }, "id=?", arrayOf(id))
    }

    fun rename(series: ReceiptSeries, item: SeriesItem?, title: String) {
        require(title.isNotBlank())
        val table = if (item == null) "series" else "entries"
        val values = ContentValues().apply { put(if (item == null) "title" else "label", title) }
        check(writableDatabase.update(table, values, "id=?", arrayOf(item?.id ?: series.id)) == 1)
    }

    /** Commit the new file and its membership before attempting to remove the old file. */
    suspend fun save(
        image: Bitmap, series: ReceiptSeries, replace: SeriesItem?,
        expectedRotation: Int = 0, beforePublish: suspend () -> Int = { expectedRotation }
    ): Boolean {
        files.save(image, expectedRotation, beforePublish) { newUri ->
            writableDatabase.transaction {
                if (replace == null) {
                    execSQL("INSERT OR IGNORE INTO series(id,created,title,auto) VALUES(?,?,?,?)",
                        arrayOf<Any>(series.id, series.created, series.title, if (series.auto) 1 else 0))
                    mode(series.id, series.auto)
                    insertOrThrow("entries", null, ContentValues().apply {
                        put("id", UUID.randomUUID().toString())
                        put("series_id", series.id)
                        put("media_id", requireNotNull(newUri.lastPathSegment).toLong())
                    })
                } else {
                    val values = ContentValues().apply {
                        put("media_id", requireNotNull(newUri.lastPathSegment).toLong())
                    }
                    check(update("entries", values, "id=? AND series_id=? AND media_id=?",
                        arrayOf(replace.id, series.id, replace.receipt.uri.lastPathSegment)) == 1)
                }
            }
        }
        return replace == null || runCatching { files.delete(replace.receipt) }.isSuccess
    }

    fun delete(series: ReceiptSeries, item: SeriesItem) {
        writableDatabase.transaction {
            check(delete("entries", "id=? AND series_id=? AND media_id=?",
                arrayOf(item.id, series.id, item.receipt.uri.lastPathSegment)) == 1)
            delete("series", "id=? AND NOT EXISTS (SELECT 1 FROM entries WHERE series_id=?)",
                arrayOf(series.id, series.id))
            files.delete(item.receipt)
        }
    }
}
