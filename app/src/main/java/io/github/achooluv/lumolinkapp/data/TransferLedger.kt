package io.github.achooluv.lumolinkapp.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import org.json.JSONObject

internal class TransferLedger(context: Context) : SQLiteOpenHelper(context, "transfers.db", null, 1) {
    private val legacy = context.getSharedPreferences("file_transfer_records", Context.MODE_PRIVATE)

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("""CREATE TABLE records (
            profile TEXT NOT NULL, incoming INTEGER NOT NULL, id TEXT NOT NULL,
            batch TEXT NOT NULL, created INTEGER NOT NULL, acknowledged INTEGER NOT NULL,
            hidden INTEGER NOT NULL, kind TEXT NOT NULL, name TEXT NOT NULL,
            size INTEGER NOT NULL, batch_count INTEGER NOT NULL, saved TEXT,
            PRIMARY KEY (profile, incoming, id)
        ) WITHOUT ROWID""")
        db.execSQL("CREATE INDEX sending ON records(profile, created) WHERE incoming = 0 AND acknowledged = 0")
        db.execSQL("CREATE INDEX history ON records(profile, acknowledged, created DESC) WHERE hidden = 0")
        db.execSQL("CREATE INDEX batches ON records(profile, incoming, batch, acknowledged)")
        // SQLiteOpenHelper commits the schema and the legacy import together.
        for (value in legacy.all.values) {
            val record = (value as? String)?.let {
                runCatching { JSONObject(it).let { json -> TransferItem.fromJson(json) to json.optBoolean("historyHidden") } }.getOrNull()
            } ?: continue
            write(db, record.first, record.second)
        }
    }

    override fun onOpen(db: SQLiteDatabase) {
        if (legacy.all.isNotEmpty()) legacy.edit().clear().apply()
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) =
        error("不支持的传输数据库升级：$oldVersion → $newVersion")

    private fun write(db: SQLiteDatabase, item: TransferItem, hidden: Boolean = false) {
        db.replaceOrThrow("records", null, ContentValues().apply {
            put("profile", item.profile)
            put("incoming", item.incoming)
            put("id", item.id)
            put("batch", item.batch)
            put("created", item.created)
            put("acknowledged", item.acknowledged)
            put("hidden", hidden)
            put("kind", item.kind)
            put("name", item.name)
            put("size", item.size)
            put("batch_count", item.count)
            put("saved", item.saved)
        })
    }

    fun save(item: TransferItem) = write(writableDatabase, item)

    fun stage(items: List<TransferItem>) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            items.forEach { write(db, it) }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun clear(profile: String) = writableDatabase.execSQL(
        "UPDATE records SET hidden = 1 WHERE profile = ? AND acknowledged = 1 AND hidden = 0", arrayOf(profile),
    )

    private fun rows(clause: String, vararg args: String): List<TransferItem> =
        readableDatabase.rawQuery(
            "SELECT id, profile, batch, kind, name, size, batch_count, incoming, created, saved, acknowledged FROM records WHERE $clause", args,
        ).use { cursor ->
            buildList {
                while (cursor.moveToNext()) add(TransferItem(
                    cursor.getString(0), cursor.getString(1), cursor.getString(2), cursor.getString(3), cursor.getString(4),
                    cursor.getLong(5), cursor.getInt(6), cursor.getInt(7) == 1, cursor.getLong(8), cursor.getString(9), cursor.getInt(10) == 1,
                ))
            }
        }

    fun visible(profile: String) =
        rows("profile = ? AND hidden = 0 AND acknowledged = 0 ORDER BY created DESC", profile) +
        rows("profile = ? AND hidden = 0 AND acknowledged = 1 ORDER BY created DESC LIMIT 250", profile)

    fun next(profile: String) = rows(
        "profile = ? AND incoming = 0 AND acknowledged = 0 ORDER BY created LIMIT 1", profile,
    ).firstOrNull()

    fun read(item: TransferItem) = rows(
        "profile = ? AND incoming = ? AND id = ?", item.profile, item.direction, item.id,
    ).firstOrNull()

    fun isAcknowledged(item: TransferItem) = readableDatabase.rawQuery(
        "SELECT acknowledged FROM records WHERE profile = ? AND incoming = ? AND id = ?",
        arrayOf(item.profile, item.direction, item.id),
    ).use { it.moveToFirst() && it.getInt(0) == 1 }

    fun cancelBatch(item: TransferItem): List<TransferItem> {
        val db = writableDatabase
        db.beginTransaction()
        try {
            val args = arrayOf(item.profile, item.batch)
            val pending = "profile = ? AND incoming = 0 AND batch = ? AND acknowledged = 0"
            val cancelled = rows(pending, *args)
            db.delete("records", pending, args)
            db.setTransactionSuccessful()
            return cancelled
        } finally {
            db.endTransaction()
        }
    }

    fun batchComplete(item: TransferItem) = readableDatabase.rawQuery(
        "SELECT COUNT(*), SUM(acknowledged) FROM records WHERE profile = ? AND incoming = ? AND batch = ?",
        arrayOf(item.profile, item.direction, item.batch),
    ).use { it.moveToFirst(); it.getInt(0) == item.count && it.getInt(1) == item.count }

    private val TransferItem.direction get() = if (incoming) "1" else "0"
}
