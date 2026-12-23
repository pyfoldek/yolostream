package org.pyfold.yolostream

import com.stremio.core.Fetcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import okhttp3.Cache
import okhttp3.CacheControl
import okhttp3.Dns
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.dnsoverhttps.DnsOverHttps
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.URI
import java.util.concurrent.TimeUnit

/** One host of the journal. It lives in memory only and is gone with the process. */
data class Visit(val host: String, val count: Int, val stopped: Int, val last: Long)

class Blocked(host: String) : IOException("Заблокировано: $host")

/** The only way of the app to the network: the core, the pictures and the player all go through here. */
class Net(cacheDir: File, private val settings: () -> Privacy) : Fetcher {
    private val seen = MutableStateFlow<Map<String, Visit>>(emptyMap())
    val journal: StateFlow<Map<String, Visit>> = seen

    private val cache = Cache(File(cacheDir, "http"), 80L * 1024 * 1024)

    private val guard = Interceptor { chain ->
        val url = chain.request().url
        val p = settings()
        if (refused(url, p)) {
            note(url.host, true)
            throw Blocked(url.host)
        }
        chain.proceed(chain.request())
    }

    // sees redirects too, and only what really leaves the phone
    private val witness = Interceptor { chain ->
        val url = chain.request().url
        if (refused(url, settings())) {
            note(url.host, true)
            throw Blocked(url.host)
        }
        note(url.host, false)
        chain.proceed(chain.request())
    }

    private var made: Pair<Pair<String, String>, OkHttpClient>? = null

    /** The client for what is set now. Connections are shared until DNS or proxy change. */
    val client: OkHttpClient
        @Synchronized get() {
            val p = settings()
            val key = p.dns to p.proxy
            made?.let { if (it.first == key) return it.second else it.second.connectionPool.evictAll() }
            return build(p).also { made = key to it }
        }

    /** For films: nothing of them stays in the cache. */
    val streams: OkHttpClient get() = client.newBuilder().cache(null).readTimeout(40, TimeUnit.SECONDS).build()

    private fun build(p: Privacy): OkHttpClient {
        val proxy = if (p.proxy.isBlank()) null else proxyOf(p.proxy) ?: throw IOException("Прокси записан неверно")
        val base = OkHttpClient.Builder()
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(25, TimeUnit.SECONDS)
            .apply { if (proxy != null) proxy(proxy) }
            .build()
        val dns = resolvers[p.dns]?.let { r ->
            DnsOverHttps.Builder().client(base).url(r.url.toHttpUrl()).resolvePrivateAddresses(true)
                .bootstrapDnsHosts(r.hosts.map(InetAddress::getByName)).build()
        } ?: Dns.SYSTEM
        return base.newBuilder().cache(cache).dns(dns).addInterceptor(guard).addNetworkInterceptor(witness)
            .dispatcher(okhttp3.Dispatcher().apply { maxRequestsPerHost = 12 }).build()
    }

    private fun note(host: String, stopped: Boolean) = seen.update { m ->
        val old = m[host]
        m + (host to Visit(host, (old?.count ?: 0) + if (stopped) 0 else 1, (old?.stopped ?: 0) + if (stopped) 1 else 0, System.currentTimeMillis()))
    }

    fun forget() {
        seen.value = emptyMap()
        runCatching { cache.evictAll() }
    }

    override fun fetch(method: String, url: String, body: ByteArray): ByteArray {
        // there is no server of Stremio on the phone, and nobody has to wait for it
        if (url.startsWith("http://127.0.0.1:11470") || url.startsWith(Lampac.NOWHERE)) throw IOException("Нет сервера")
        val r = Request.Builder().url(url)
        if (method == "GET") r.get() else r.method(method, body.toRequestBody("application/json".toMediaType()))
        val request = r.build()
        return try {
            read(request)
        } catch (e: IOException) {
            // without a connection yesterday's catalogue is better than none
            if (method != "GET" || e is Blocked) throw e
            runCatching { read(request.newBuilder().cacheControl(CacheControl.FORCE_CACHE).build()) }.getOrElse { throw e }
        }
    }

    private fun read(request: Request): ByteArray = client.newCall(request).execute().use {
        if (!it.isSuccessful) throw IOException("Ответ ${it.code}")
        it.body.bytes()
    }

    fun text(url: String, agent: String? = null): String = read(Request.Builder().url(url).apply { if (agent != null) header("User-Agent", agent) }.build()).decode()

    class Resolver(val name: String, val url: String, val hosts: List<String>)

    companion object {
        val resolvers = linkedMapOf(
            "quad9" to Resolver("Quad9", "https://dns.quad9.net/dns-query", listOf("9.9.9.9", "149.112.112.112")),
            "mullvad" to Resolver("Mullvad", "https://dns.mullvad.net/dns-query", listOf("194.242.2.2")),
            "adguard" to Resolver("AdGuard", "https://dns.adguard-dns.com/dns-query", listOf("94.140.14.14", "94.140.15.15")),
            "cloudflare" to Resolver("Cloudflare", "https://cloudflare-dns.com/dns-query", listOf("1.1.1.1", "1.0.0.1")),
        )

        fun proxyOf(text: String): Proxy? = runCatching {
            val u = URI(text.trim())
            val type = when (u.scheme) {
                "socks5", "socks", "socks5h" -> Proxy.Type.SOCKS
                "http" -> Proxy.Type.HTTP
                else -> return null
            }
            if (u.host == null || u.port !in 1..65535) return null
            Proxy(type, if (type == Proxy.Type.SOCKS) InetSocketAddress(u.host, u.port) else InetSocketAddress.createUnresolved(u.host, u.port))
        }.getOrNull()

        fun refused(url: HttpUrl, p: Privacy): Boolean =
            p.blocked.any { url.host == it || url.host.endsWith(".$it") } || (p.httpsOnly && !url.isHttps && !home(url.host))

        /** A machine in the same house: there is no stranger on the way to it. */
        fun home(host: String): Boolean = host == "localhost" || host.endsWith(".local") || host.startsWith("127.") || host.startsWith("10.") ||
            host.startsWith("192.168.") || Regex("""172\.(1[6-9]|2\d|3[01])\..*""").matches(host)

        /** Subtitles still come in old encodings. */
        fun ByteArray.decode(): String {
            val utf = Charsets.UTF_8.newDecoder()
            return runCatching { utf.decode(java.nio.ByteBuffer.wrap(this)).toString() }.getOrElse { String(this, charset("windows-1251")) }.removePrefix("\uFEFF")
        }
    }
}
