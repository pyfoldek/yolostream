package org.pyfold.yolostream

import androidx.compose.runtime.Immutable
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.put
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** What everybody in a room is watching: a link and no more, nobody gets the token of the server. */
@Serializable
data class Media(val url: String, val headers: Map<String, String> = emptyMap(), val title: String = "", val line: String = "", val back: String? = null)

@Serializable
data class Said(val id: Int = 0, val me: String = "", val text: String = "")

@Serializable
data class RoomState(
    val v: Int = 0, val media: Media? = null, val n: Int = 0, val playing: Boolean = false, val at: Long = 0, val stamp: Long = 0,
    val by: String = "", val waiting: Boolean = false, val said: List<Said> = emptyList(), val now: Long = 0, val people: Int = 0,
) {
    /** Where the film is at this moment by the clock of the server. */
    fun position(server: Long): Long = at + if (playing && !waiting) (server - stamp).coerceAtLeast(0) else 0
}

/** The room as the player shows it. */
@Immutable
data class Party(val people: Int = 1, val waiting: Boolean = false, val host: Boolean = false, val link: String = "", val said: List<String> = emptyList())

class RoomGone(message: String) : IOException(message)

class Room(client: OkHttpClient, val code: String, private val key: String? = null) {
    private val http = client.newBuilder().cache(null).readTimeout(35, TimeUnit.SECONDS).build()
    val me: String = UUID.randomUUID().toString().take(12)
    val host: Boolean get() = key != null
    val link: String get() = "$SERVER/r/$code"
    /** The clock of the server minus ours. */
    @Volatile private var ahead = 0L

    fun serverNow(): Long = System.currentTimeMillis() + ahead

    suspend fun look(v: Int): RoomState {
        val sent = System.currentTimeMillis()
        val s = read(http, Request.Builder().url("$SERVER/rooms/$code?me=$me&v=$v").build())
        // a long wait says nothing about the clock
        if (System.currentTimeMillis() - sent < 1500) ahead = s.now - (sent + System.currentTimeMillis()) / 2
        return s
    }

    suspend fun send(what: JsonObjectBuilder.() -> Unit): RoomState {
        val body = buildJsonObject {
            put("me", me)
            key?.let { put("key", it) }
            what()
        }.toString().toRequestBody("application/json".toMediaType())
        val sent = System.currentTimeMillis()
        val s = read(http, Request.Builder().url("$SERVER/rooms/$code").post(body).build())
        if (s.now > 0 && System.currentTimeMillis() - sent < 1500) ahead = s.now - (sent + System.currentTimeMillis()) / 2
        return s
    }

    @Serializable
    private data class Made(val room: String, val key: String)

    companion object {
        /** The rooms of Yolo. Only what is done by hand goes there. */
        const val SERVER = "https://together.pyfold.org"
        private val shape = Regex("""[A-Za-z0-9_-]{8,32}""")

        /** The code out of yolostream://room/CODE, null for anything else. */
        fun code(link: String?): String? = link?.removePrefix("yolostream://room/")?.takeIf { it != link && shape.matches(it) }

        /** The server makes rooms only for whoever knows the token of Lampac. */
        suspend fun make(client: OkHttpClient, token: String, media: Media, at: Long, playing: Boolean): Room {
            val body = buildJsonObject {
                put("media", json.encodeToJsonElement(media))
                put("at", at)
                put("playing", playing)
            }.toString().toRequestBody("application/json".toMediaType())
            val made = json.decodeFromString<Made>(client.text(Request.Builder().url("$SERVER/rooms").header("X-Token", token).post(body).build()))
            return Room(client, made.room, made.key)
        }

        private suspend fun read(client: OkHttpClient, request: Request): RoomState = json.decodeFromString(client.text(request))

        private suspend fun OkHttpClient.text(request: Request): String = suspendCancellableCoroutine { go ->
            val call = newCall(request)
            go.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) = go.resumeWithException(e)
                override fun onResponse(call: Call, response: Response) {
                    try {
                        response.use {
                            val text = it.body.string()
                            when {
                                it.isSuccessful -> go.resume(text)
                                it.code == 404 -> go.resumeWithException(RoomGone("Комната закрыта"))
                                it.code == 403 -> go.resumeWithException(IOException("Сервер комнат не пустил"))
                                else -> go.resumeWithException(IOException("Сервер комнат не отвечает"))
                            }
                        }
                    } catch (e: IOException) {
                        go.resumeWithException(e)
                    }
                }
            })
        }
    }
}
