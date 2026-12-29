package io.github.achooluv.lumolinkapp.data

import android.content.ContextWrapper
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

class TransferLedgerTest {
    private fun isolatedLedger(test: (ContextWrapper, TransferLedger) -> Unit) {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val prefix = "ledger-test-${UUID.randomUUID()}-"
        val context = object : ContextWrapper(target) {
            override fun getDatabasePath(name: String) = target.getDatabasePath(prefix + name)
            override fun getSharedPreferences(name: String, mode: Int) = target.getSharedPreferences(prefix + name, mode)
        }
        try {
            TransferLedger(context).use { test(context, it) }
        } finally {
            target.deleteDatabase(prefix + "transfers.db")
            target.deleteSharedPreferences(prefix + "file_transfer_records")
        }
    }

    private fun item(created: Long = 1, profile: String = "computer", incoming: Boolean = false) = TransferItem(
        UUID.randomUUID().toString(), profile, UUID.randomUUID().toString(), "file", "test.jpg", 10L, 1, incoming, created,
    )

    @Test fun migratesPendingFilesAndHiddenReceipts() = isolatedLedger { context, ledger ->
        val pending = item()
        val receipt = item(incoming = true).copy(acknowledged = true, saved = "content://downloads/test")
        fun legacy(item: TransferItem, hidden: Boolean) = JSONObject().apply {
            put("id", item.id).put("profile", item.profile).put("batch", item.batch).put("kind", item.kind)
            put("name", item.name).put("size", item.size).put("count", item.count).put("incoming", item.incoming)
            put("created", item.created).put("saved", item.saved).put("acknowledged", item.acknowledged).put("historyHidden", hidden)
        }.toString()
        val prefs = context.getSharedPreferences("file_transfer_records", 0)
        assertTrue(prefs.edit().putString(pending.id, legacy(pending, false)).putString(receipt.id, legacy(receipt, true)).commit())
        assertEquals(pending, ledger.next(pending.profile))
        assertEquals(listOf(pending), ledger.visible(receipt.profile))
        assertEquals(receipt, ledger.read(receipt))
        assertTrue(ledger.isAcknowledged(receipt))
        assertTrue(prefs.all.isEmpty())
        ledger.close()
        assertEquals(pending, ledger.next(pending.profile))
        assertEquals(receipt, ledger.read(receipt))
    }

    @Test fun limitsVisibleHistoryWithoutDroppingQueueOrReceipts() = isolatedLedger { _, ledger ->
        val finished = (1L..260L).map { item(it).copy(acknowledged = true) }
        val pending = item(created = 300)
        val otherProfile = item(profile = "another computer")
        val incoming = item(incoming = true)
        ledger.stage(finished + listOf(pending, otherProfile, incoming))
        assertEquals(listOf(pending, incoming) + finished.takeLast(250).reversed(), ledger.visible(pending.profile))
        ledger.clear(pending.profile)
        ledger.close()
        assertEquals(listOf(pending, incoming), ledger.visible(pending.profile))
        assertEquals(pending, ledger.next(pending.profile))
        assertEquals(otherProfile, ledger.next(otherProfile.profile))
        assertTrue(ledger.isAcknowledged(finished.first()))
        assertTrue(ledger.batchComplete(finished.first()))
    }

    @Test fun onlyCancelsPendingOutgoingItemsAndRequiresWholeBatchForCompletion() = isolatedLedger { _, ledger ->
        val first = item().copy(count = 2, acknowledged = true)
        val second = item().copy(batch = first.batch, count = first.count)
        val extra = item().copy(batch = first.batch, count = first.count)
        val incoming = second.copy(incoming = true)
        ledger.stage(listOf(first, second, incoming))
        assertFalse(ledger.batchComplete(first))
        ledger.save(second.copy(acknowledged = true))
        assertTrue(ledger.batchComplete(first))
        ledger.save(extra)
        assertFalse(ledger.batchComplete(first))
        assertEquals(listOf(extra), ledger.cancelBatch(extra))
        assertNull(ledger.next(first.profile))
        assertEquals(incoming, ledger.read(incoming))
        assertTrue(ledger.batchComplete(first))
    }
}
