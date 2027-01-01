package ru.namaztime.tv.data.local

import java.security.MessageDigest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import ru.namaztime.tv.data.snapshot.MAX_SNAPSHOT_BYTES
import ru.namaztime.tv.data.snapshot.SnapshotDecoder
import ru.namaztime.tv.data.snapshot.SnapshotPayload
import ru.namaztime.tv.data.snapshot.SnapshotSelectionTrust
import ru.namaztime.tv.data.snapshot.canonicalPayload

private const val DOCUMENT_CHUNK_CHARACTERS = 32 * 1024
private const val MAX_DOCUMENT_CHUNKS = MAX_SNAPSHOT_BYTES / DOCUMENT_CHUNK_CHARACTERS + 1

internal fun snapshotDocumentChunks(snapshotId: String, json: String): List<SnapshotDocumentChunkEntity> {
    require(json.isNotEmpty() && json.encodeToByteArray().size <= MAX_SNAPSHOT_BYTES)
    // Split by Unicode code point: splitting a surrogate pair would corrupt
    // the original UTF-8 when Room stores the two strings independently.
    return buildList {
        var start = 0
        while (start < json.length) {
            var end = minOf(start + DOCUMENT_CHUNK_CHARACTERS, json.length)
            if (end < json.length && json[end - 1].isHighSurrogate()) end--
            add(SnapshotDocumentChunkEntity(snapshotId, size, json.substring(start, end)))
            start = end
        }
    }
}

internal fun SnapshotMaterialization.retainedDocument(): String {
    val manifest = requireNotNull(documentManifests.singleOrNull())
    require(manifest.snapshotId == snapshot.snapshotId && manifest.chunkCount in 1..MAX_DOCUMENT_CHUNKS)
    require(documentChunks.size == manifest.chunkCount)
    val chunks = documentChunks.sortedBy { it.chunkIndex }
    require(chunks.withIndex().all { (index, chunk) ->
        chunk.snapshotId == snapshot.snapshotId && chunk.chunkIndex == index &&
            chunk.content.isNotEmpty() && chunk.content.length <= DOCUMENT_CHUNK_CHARACTERS
    })
    val json = chunks.joinToString("") { it.content }
    require(json.encodeToByteArray().size <= MAX_SNAPSHOT_BYTES)
    return json
}

internal fun SnapshotMaterialization.isLegacyWithoutDocument(): Boolean =
    documentChunks.isEmpty() && documentManifests.singleOrNull()?.let {
        it.snapshotId == snapshot.snapshotId && it.chunkCount == 0
    } == true

// Both production selection and repository projection require trust. The
// importer's idempotency check may omit it only after comparing all stored
// fields to an independently authenticated incoming payload.
internal fun SnapshotMaterialization.checkedRetainedPayload(
    productionTrust: SnapshotSelectionTrust? = null,
): SnapshotPayload {
    val json = retainedDocument()
    val bytes = json.encodeToByteArray()
    val payload = if (snapshot.dataClassification == "production" && productionTrust != null) {
        productionTrust.verifyRetained(json)
    } else {
        SnapshotDecoder.decode(bytes).also { decoded ->
            if (decoded.dataClassification == "production") {
                val canonical = canonicalPayload(Json.parseToJsonElement(json).jsonObject)
                val hash = MessageDigest.getInstance("SHA-256").digest(canonical)
                    .joinToString("") { "%02x".format(it.toInt() and 0xff) }
                require(hash == decoded.integrity.canonicalSha256)
            }
        }
    }
    require(matchesPayload(payload)) { "snapshot_materialization_mismatch" }
    return payload
}
