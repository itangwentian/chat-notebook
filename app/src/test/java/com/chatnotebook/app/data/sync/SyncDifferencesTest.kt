package com.chatnotebook.app.data.sync

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SyncDifferencesTest {
    @Test fun firstSyncPreservesIndependentNotesAndDoesNotSendIdenticalBodies() {
        val sharedA = entry("shared", "same", "a")
        val sharedB = entry("shared", "same", "b")
        val a = manifest(entry("from-a", "first", "a"), sharedA)
        val b = manifest(entry("from-b", "second", "b"), sharedB)

        assertEquals(listOf("from-b"), requested(a, b))
        assertEquals(listOf("from-a"), requested(b, a))
        assertEquals(Difference.MergeVersions, differences(a, b).last().decision)
        assertEquals(mapOf("a" to 1L, "b" to 1L), mergeVersions(sharedA.versions, sharedB.versions))
    }

    @Test fun oneChangedConversationOnlyTravelsToTheOlderPeer() {
        val first = entry("first", "first", "a")
        val second = entry("second", "second", "b")
        val updated = localRevision(first, first.id, hash("new text"), "b")
        val unchanged = manifest(first, second)
        val changed = manifest(updated, second)

        assertEquals(listOf("first"), requested(unchanged, changed))
        assertTrue(requested(changed, unchanged).isEmpty())
        assertTrue(requested(changed, changed).isEmpty())
        assertEquals(updated, localRevision(updated, updated.id, updated.digest, "a"))
        assertEquals(mapOf("a" to 1L, "b" to 1L), updated.versions)
    }

    @Test fun deletionTravelsAsManifestEntryWithoutBodyAndAbsenceIsNotDeletion() {
        val note = entry("note", "text", "a")
        val deleted = localRevision(note, note.id, null, "b")

        val fromRemote = differences(manifest(note), manifest(deleted)).single()
        assertEquals(Difference.Accept, fromRemote.decision)
        assertTrue(!fromRemote.needsRemoteConversation)
        assertEquals(Difference.Keep, differences(manifest(note), manifest()).single().decision)
        assertEquals(Difference.Keep, differences(manifest(deleted), manifest(note)).single().decision)
    }

    @Test fun equalVersionsWithDifferentDigestIsReconciledByMerge() {
        // 版本向量完全一致但内容摘要不同（例如服务端投影视图与本地完整内容的版本号重合），
        // 不能抛异常中断整次同步，应交给并集合并收口。
        val first = entry("note", "甲的内容", "a")
        val second = entry("note", "乙的内容", "a")
        assertTrue(first.digest != second.digest)
        assertEquals(first.versions, second.versions)

        val difference = differences(manifest(first), manifest(second)).single()
        assertEquals(Difference.ResolveConflict, difference.decision)
        assertTrue(difference.needsRemoteConversation)
    }

    private fun requested(local: SyncManifest, remote: SyncManifest) =
        differences(local, remote).filter { it.needsRemoteConversation }.map { it.id }

    private fun manifest(vararg entries: SyncManifestEntry) = SyncManifest(conversations = entries.toList())

    private fun entry(id: String, text: String, device: String) = localRevision(null, id, hash(text), device)

    private fun hash(text: String) = sha256(text.toByteArray())
}
