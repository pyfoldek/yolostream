package com.stremio.core

import com.stremio.core.runtime.EnvError
import com.stremio.core.runtime.RuntimeEvent
import com.stremio.core.runtime.msg.Action
import com.stremio.core.runtime.msg.RuntimeAction

interface Storage {
    sealed class Result<T> {
        class Ok<T>(val value: T) : Result<T>()
        class Err<T>(val message: String) : Result<T>()
    }

    fun get(key: String): Result<String?>
    fun set(key: String, value: String?): Result<Unit>
}

/** The way out to the network. Called on threads of the core, may block. */
fun interface Fetcher {
    fun fetch(method: String, url: String, body: ByteArray): ByteArray
}

/** The door to the core in Rust. */
object Core {
    init {
        System.loadLibrary("stremio_core_kotlin")
    }

    @Volatile private var fetcher: Fetcher? = null
    @Volatile private var listener: ((RuntimeEvent) -> Unit)? = null

    private external fun initializeNative(storage: Storage): ByteArray?
    private external fun dispatchNative(action: ByteArray)
    private external fun getStateNative(field: Int): ByteArray

    /** Null when all is well. */
    fun start(storage: Storage, fetcher: Fetcher, listener: (RuntimeEvent) -> Unit): EnvError? {
        this.fetcher = fetcher
        this.listener = listener
        return initializeNative(storage)?.let(EnvError::parseFrom)
    }

    fun dispatch(action: Action, field: Field? = null) {
        val a = RuntimeAction.newBuilder().setAction(action)
        if (field != null) a.setField(field)
        dispatchNative(a.build().toByteArray())
    }

    fun state(field: Field): ByteArray = getStateNative(field.number)

    /** The first byte is 0 before an answer and 1 before the text of an error. */
    @JvmStatic
    private fun fetch(method: String, url: String, body: ByteArray): ByteArray = try {
        byteArrayOf(0) + fetcher!!.fetch(method, url, body)
    } catch (e: Throwable) {
        byteArrayOf(1) + (e.message ?: e.javaClass.simpleName).toByteArray()
    }

    @JvmStatic
    private fun onRuntimeEvent(event: ByteArray) {
        runCatching { listener?.invoke(RuntimeEvent.parseFrom(event)) }
    }
}
