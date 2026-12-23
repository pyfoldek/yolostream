package org.pyfold.yolostream

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSpec
import org.libtorrent4j.Priority
import org.libtorrent4j.SessionManager
import org.libtorrent4j.SessionParams
import org.libtorrent4j.SettingsPack
import org.libtorrent4j.Sha1Hash
import org.libtorrent4j.TorrentHandle
import org.libtorrent4j.TorrentInfo
import org.libtorrent4j.swig.settings_pack
import org.libtorrent4j.swig.torrent_flags_t
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.io.RandomAccessFile
import java.net.InetSocketAddress
import java.net.Proxy

/** Plays a torrent while it comes. One at a time, and nothing of it stays on the phone. */
class Torrents(cacheDir: File, private val privacy: () -> Privacy) {
    private val dir = File(cacheDir, "torrent")
    private var session: SessionManager? = null
    @Volatile private var now: Film? = null

    data class State(val peers: Int, val speed: Int, val ready: Float)

    inner class Film(val info: TorrentInfo, val handle: TorrentHandle, val index: Int) {
        val size: Long = info.files().fileSize(index)
        private val start = info.files().fileOffset(index)
        private val piece = info.pieceLength().toLong()
        private val last = ((start + size - 1) / piece).toInt()
        val file = File(dir, info.files().filePath(index))
        private var hurried = -1

        /** Waits for the piece at this place. Gives how many bytes may be read from here. */
        fun await(at: Long, stopped: () -> Boolean): Long {
            val n = ((start + at) / piece).toInt()
            if (n != hurried) {
                hurried = n
                // the next ones in a row, the nearest first
                val ahead = (24L * 1024 * 1024 / piece).toInt().coerceIn(4, 40)
                for (i in 0..ahead) if (n + i <= last && !handle.havePiece(n + i)) handle.setPieceDeadline(n + i, i * 250)
            }
            while (!handle.havePiece(n)) {
                if (stopped() || now !== this) throw InterruptedIOException()
                Thread.sleep(40)
            }
            return minOf((n + 1) * piece - start, size) - at
        }

        /** Forgets the hurry after a jump. */
        fun jump() {
            handle.clearPieceDeadlines()
            hurried = -1
        }
    }

    private fun settings(): SettingsPack {
        val s = SettingsPack()
        fun on(k: settings_pack.bool_types, v: Boolean) = s.setBoolean(k.swigValue(), v)
        fun number(k: settings_pack.int_types, v: Int) = s.setInteger(k.swigValue(), v)
        on(settings_pack.bool_types.anonymous_mode, true)
        on(settings_pack.bool_types.enable_lsd, false)
        on(settings_pack.bool_types.enable_upnp, false)
        on(settings_pack.bool_types.enable_natpmp, false)
        number(settings_pack.int_types.connections_limit, 120)
        val text = privacy().proxy
        if (text.isNotBlank()) {
            // a torrent past the proxy would give away what the proxy hides
            val p = Net.proxyOf(text) ?: throw IOException("Прокси записан неверно")
            if (p.type() != Proxy.Type.SOCKS) throw IOException("Торрентам нужен прокси SOCKS5")
            val a = p.address() as InetSocketAddress
            number(settings_pack.int_types.proxy_type, settings_pack.proxy_type_t.socks5.swigValue())
            s.setString(settings_pack.string_types.proxy_hostname.swigValue(), a.hostString)
            number(settings_pack.int_types.proxy_port, a.port)
            on(settings_pack.bool_types.proxy_hostnames, true)
            on(settings_pack.bool_types.proxy_peer_connections, true)
            on(settings_pack.bool_types.proxy_tracker_connections, true)
        }
        return s
    }

    /** Blocks until the list of files is known. */
    @Synchronized
    fun open(s: Source): Film {
        close()
        val hash = s.hash ?: throw IOException("Нет торрента")
        val m = SessionManager().also {
            session = it
            it.start(SessionParams(settings()))
        }
        dir.mkdirs()
        val trackers = s.trackers.filter { it.startsWith("tracker:") }.joinToString("") { "&tr=" + Uri.encode(it.removePrefix("tracker:")) }
        val data = m.fetchMagnet("magnet:?xt=urn:btih:$hash$trackers", 45, dir) ?: throw IOException("Никто не раздаёт этот торрент")
        val info = TorrentInfo(data)
        val files = info.files()
        val index = if (s.file in 0 until files.numFiles()) s.file else (0 until files.numFiles()).maxBy(files::fileSize)
        val wanted = Array(files.numFiles()) { if (it == index) Priority.DEFAULT else Priority.IGNORE }
        m.download(info, dir, null, wanted, null, torrent_flags_t())
        val hashOf: Sha1Hash = info.infoHash()
        repeat(100) {
            m.find(hashOf)?.let { h -> return Film(info, h, index).also { now = it } }
            Thread.sleep(50)
        }
        throw IOException("Торрент не открылся")
    }

    fun state(): State? {
        val f = now ?: return null
        val s = runCatching { f.handle.status() }.getOrNull() ?: return null
        return State(s.numPeers(), s.downloadPayloadRate(), s.progress())
    }

    @Synchronized
    fun close() {
        now = null
        session?.let { runCatching { it.stop() } }
        session = null
        dir.deleteRecursively()
    }

    fun source() = Reader()

    inner class Reader : BaseDataSource(true) {
        private var film: Film? = null
        private var file: RandomAccessFile? = null
        private var at = 0L
        private var left = 0L
        private var free = 0L
        private var uri: Uri? = null

        override fun open(spec: DataSpec): Long {
            transferInitializing(spec)
            val f = now ?: throw IOException("Торрент закрыт")
            film = f
            uri = spec.uri
            at = spec.position
            left = if (spec.length != C.LENGTH_UNSET.toLong()) spec.length else f.size - at
            free = 0
            if (at > f.size) throw androidx.media3.datasource.DataSourceException(androidx.media3.common.PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE)
            f.jump()
            transferStarted(spec)
            return left
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (length == 0) return 0
            if (left == 0L) return C.RESULT_END_OF_INPUT
            val f = film ?: throw IOException("Торрент закрыт")
            try {
                if (free <= 0) free = f.await(at) { Thread.currentThread().isInterrupted }
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                throw InterruptedIOException()
            }
            val r = file ?: RandomAccessFile(f.file, "r").also { file = it }
            r.seek(at)
            val n = r.read(buffer, offset, minOf(length.toLong(), free, left).toInt())
            if (n <= 0) throw IOException("Кусок ещё не на диске")
            at += n
            left -= n
            free -= n
            bytesTransferred(n)
            return n
        }

        override fun getUri() = uri

        override fun close() {
            file?.close()
            file = null
            if (film != null) {
                film = null
                transferEnded()
            }
        }
    }
}
