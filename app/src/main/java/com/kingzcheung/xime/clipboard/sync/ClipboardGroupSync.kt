package com.kingzcheung.xime.clipboard.sync

import android.content.Context
import android.util.Log
import com.kingzcheung.xime.clipboard.ClipboardGroupStore
import com.kingzcheung.xime.clipboard.ClipboardManager
import com.kingzcheung.xime.clipboard.ImportedClip
import com.kingzcheung.xime.plugin.core.api.ClipboardProfile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap

/**
 * Bidirectional clipboard group synchronization over the existing v2 TLS-pinned channel (`/api/groups`).
 *
 * Syncs custom clipboard groups and their non-sensitive text items with a paired desktop peer (e.g. Mac + EcoPaste).
 * Merge strategy is additive (union by group name + item text) so neither side accidentally loses local records.
 */
object ClipboardGroupSync {
    private const val TAG = "ClipboardGroupSync"
    const val PATH = "/api/groups"
    const val MAX_BODY_BYTES = 1024 * 1024
    private const val MAX_GROUP_NAME_CODEPOINTS = 10

    private lateinit var appContext: Context
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val syncMutex = Mutex()
    private val remoteEtags = ConcurrentHashMap<String, String>()
    @Volatile private var lastPushedHash: String? = null
    @Volatile private var suppressLocalPushUntilMs: Long = 0L
    private var watcher: Job? = null
    private var pushDebounce: Job? = null

    fun start(context: Context) {
        if (::appContext.isInitialized) return
        appContext = context.applicationContext
        watcher = scope.launch {
            ClipboardGroupStore.getInstance(appContext).state
                .drop(1)
                .collect {
                    if (System.currentTimeMillis() < suppressLocalPushUntilMs) return@collect
                    schedulePush()
                }
        }
    }

    private fun schedulePush() {
        pushDebounce?.cancel()
        pushDebounce = scope.launch {
            delay(1_500)
            val peer = WindowsDevices.paired.value ?: return@launch
            pushLocal(peer)
        }
    }

    /** Trigger a full bidirectional group sync with [peer] (pull remote, merge, push if local differs). */
    fun syncNow(peer: WindowsPeer) {
        if (!::appContext.isInitialized) return
        scope.launch {
            syncMutex.withLock {
                runCatching { syncPeerLocked(peer) }
                    .onFailure { if (it is CancellationException) throw it else Log.w(TAG, "group sync failed (${it.javaClass.simpleName})") }
            }
        }
    }

    private suspend fun pushLocal(peer: WindowsPeer) {
        syncMutex.withLock {
            runCatching {
                val snap = snapshot(appContext)
                val hash = snap.getString("hash")
                if (hash == lastPushedHash) return@runCatching
                val (code, body) = WindowsSecureTransport.request(peer, PATH, snap, token = true)
                if (code == 200) {
                    lastPushedHash = hash
                    body?.optString("hash")?.takeIf { it.isNotEmpty() }?.let { remoteEtags[peer.id] = it }
                }
            }.onFailure { if (it is CancellationException) throw it else Log.w(TAG, "group push failed (${it.javaClass.simpleName})") }
        }
    }

    private suspend fun syncPeerLocked(peer: WindowsPeer) {
        val etag = remoteEtags[peer.id]
        val (code, remoteBody) = WindowsSecureTransport.request(peer, PATH, null, token = true, etag = etag)
        if (code == 404) return // Peer does not support /api/groups (e.g. older Windows CyIME)
        if (code == 200 && remoteBody != null) {
            merge(appContext, remoteBody)
            remoteBody.optString("hash").takeIf { it.isNotEmpty() }?.let { remoteEtags[peer.id] = it }
        } else if (code != 304) {
            return
        }

        val local = snapshot(appContext)
        val localHash = local.getString("hash")
        val knownRemote = remoteEtags[peer.id]
        if (localHash != knownRemote && localHash != lastPushedHash) {
            val (putCode, putBody) = WindowsSecureTransport.request(peer, PATH, local, token = true)
            if (putCode == 200) {
                lastPushedHash = localHash
                putBody?.optString("hash")?.takeIf { it.isNotEmpty() }?.let { remoteEtags[peer.id] = it }
            }
        }
    }

    /** Build canonical JSON snapshot of all custom groups and their grouped text items. */
    suspend fun snapshot(context: Context): JSONObject {
        val groupState = ClipboardGroupStore.getInstance(context).state.value
        val allItems = ClipboardManager.getInstance(context).exportItems()

        val groupNames = groupState.groups.map { it.name }
        val groupedEntries = mutableListOf<Triple<String, String, Pair<Boolean, Long>>>()
        for (item in allItems) {
            if (item.isQuickSend || item.text.isBlank()) continue
            val group = groupState.groupOf("text:${item.id}") ?: continue
            groupedEntries += Triple(group.name, item.text, item.isPinned to item.timestamp)
        }
        groupedEntries.sortWith(compareBy<Triple<String, String, Pair<Boolean, Long>>> { it.first }.thenBy { it.second })

        val groupsArray = JSONArray()
        groupNames.forEach { groupsArray.put(it) }

        val itemsArray = JSONArray()
        val hashBuilder = StringBuilder()
        hashBuilder.append("g:")
        groupNames.sorted().forEach { hashBuilder.append(it).append('\u0000') }
        hashBuilder.append("i:")
        for ((groupName, text, meta) in groupedEntries) {
            val (pinned, ts) = meta
            itemsArray.put(
                JSONObject()
                    .put("text", text)
                    .put("group", groupName)
                    .put("pinned", pinned)
                    .put("timestamp", ts)
            )
            hashBuilder.append(groupName).append('\u0001').append(text).append('\u0000')
        }
        val hash = ClipboardProfile.sha256Hex(hashBuilder.toString().toByteArray(Charsets.UTF_8))
        return JSONObject()
            .put("v", 2)
            .put("hash", hash)
            .put("groups", groupsArray)
            .put("items", itemsArray)
    }

    /** Merge incoming remote groups & items into local CyIME without deleting existing local data. */
    suspend fun merge(context: Context, payload: JSONObject): JSONObject {
        require(payload.optInt("v") == 2) { "unsupported groups version" }
        suppressLocalPushUntilMs = System.currentTimeMillis() + 3_000L

        val store = ClipboardGroupStore.getInstance(context)
        val rawGroups = payload.optJSONArray("groups")
        if (rawGroups != null) {
            for (i in 0 until rawGroups.length()) {
                val name = normalizeGroupName(rawGroups.optString(i)) ?: continue
                store.idForName(name)
            }
        }

        val rawItems = payload.optJSONArray("items")
        if (rawItems != null && rawItems.length() > 0) {
            val clips = mutableListOf<ImportedClip>()
            for (i in 0 until rawItems.length()) {
                val obj = rawItems.optJSONObject(i) ?: continue
                val text = obj.optString("text", "")
                if (text.isBlank() || text.contains('\u0000')) continue
                val group = normalizeGroupName(obj.optString("group", "")) ?: continue
                clips += ImportedClip(
                    text = text,
                    pinned = obj.optBoolean("pinned", false),
                    code = "",
                    timestamp = obj.optLong("timestamp", 0L).coerceAtLeast(0L),
                    group = group,
                )
            }
            if (clips.isNotEmpty()) {
                ClipboardManager.getInstance(context).importItems(clips)
            }
        }

        val merged = snapshot(context)
        lastPushedHash = merged.getString("hash")
        suppressLocalPushUntilMs = System.currentTimeMillis() + 2_000L
        return merged
    }

    internal fun normalizeGroupName(raw: String?): String? {
        val clean = raw.orEmpty().filterNot { it.isISOControl() }.trim()
        if (clean.isEmpty()) return null
        val cpCount = clean.codePointCount(0, clean.length)
        if (cpCount <= MAX_GROUP_NAME_CODEPOINTS) return clean
        val endIndex = clean.offsetByCodePoints(0, MAX_GROUP_NAME_CODEPOINTS)
        return clean.substring(0, endIndex).trim().takeIf { it.isNotEmpty() }
    }
}
