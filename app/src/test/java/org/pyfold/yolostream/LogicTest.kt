package org.pyfold.yolostream

import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LogicTest {
    private fun source(text: String, kind: Kind = Kind.DIRECT, group: String? = null) = Source(text, "", "a", kind, group = group, facts = Picker.read(text))

    @Test
    fun readsFacts() {
        val f = Picker.read("Addon 4K\nFilm.2024.2160p.WEB-DL.DV.HDR.HEVC.DDP5.1.Atmos\n👤 142 💾 18.4 GB 🇷🇺")
        assertEquals(2160, f.height)
        assertEquals(18_400_000_000, f.bytes)
        assertEquals(142, f.seeds)
        assertEquals("Dolby Vision", f.hdr)
        assertEquals("HEVC", f.codec)
        assertEquals("Atmos", f.sound)
        assertEquals(setOf("ru"), f.languages)
        assertFalse(f.camera)
        assertTrue(Picker.read("Film 2025 HDTS 1080p").camera)
        assertFalse(Picker.read("Nuts.2025.1080p DTS").camera)
        assertEquals(720_000_000, Picker.read("720 MB").bytes)
    }

    @Test
    fun picksWhatWasAskedFor() {
        val uhd = source("2160p rus 30 GB")
        val hd = source("1080p rus 6 GB")
        val cam = source("1080p rus CAM")
        val eng = source("1080p eng")
        val torrent = source("1080p rus 👤 900", Kind.TORRENT)
        val all = listOf(uhd, cam, eng, torrent, hd)
        assertEquals(hd, Picker.best(all, Choice(quality = 1080), true))
        assertEquals(uhd, Picker.best(all, Choice(quality = 2160), true))
        assertEquals(hd, Picker.best(all, Choice(quality = 2160, maxGb = 10), false))
        assertNull(Picker.best(listOf(torrent), Choice(), false))
        assertNotNull(Picker.best(listOf(torrent), Choice(), true))
        val same = source("720p rus", group = "g")
        assertEquals(same, Picker.best(all + same, Choice(), true, "g"))
    }

    @Test
    fun evening() {
        val a = Title("a", "movie", "A", minutes = 85, genres = listOf("Comedy"))
        val b = Title("b", "movie", "B", minutes = 150, genres = listOf("Comedy"))
        val c = Title("c", "movie", "C", minutes = 80, genres = listOf("Drama"), watched = true)
        val d = Title("d", "movie", "D")
        assertEquals(listOf(a), Picker.evening(listOf(a, b, c, d), "movie", 90, "comedy", emptySet()))
        assertEquals(3, Picker.evening(listOf(a, b, c, d, a), "movie", 0, null, emptySet()).size)
    }

    @Test
    fun minutes() {
        assertEquals(112, minutesOf("1h 52min"))
        assertEquals(112, minutesOf("112 min"))
        assertEquals(120, minutesOf("2 ч"))
        assertEquals(0, minutesOf(null))
    }

    @Test
    fun guardsTheNetwork() {
        val p = Privacy(httpsOnly = true, blocked = setOf("track.example"))
        assertTrue(Net.refused("https://a.track.example/x".toHttpUrl(), p))
        assertFalse(Net.refused("https://nottrack.example/x".toHttpUrl(), p))
        assertTrue(Net.refused("http://site.example".toHttpUrl(), p))
        assertFalse(Net.refused("http://192.168.1.5:8080".toHttpUrl(), p))
        assertFalse(Net.home("172.40.1.1"))
        assertEquals(java.net.Proxy.Type.SOCKS, Net.proxyOf("socks5://10.0.0.1:1080")?.type())
        assertNull(Net.proxyOf("10.0.0.1:1080"))
    }

    @Test
    fun readsSubtitles() {
        val srt = "1\r\n00:00:01,500 --> 00:00:03,000\r\n<i>Привет</i>\r\nмир\r\n\r\n2\r\n01:00:00,000 --> 01:00:01,000\r\n{\\an8}Конец\r\n"
        val l = Subs.parse(srt)
        assertEquals(2, l.size)
        assertEquals(Cue(1500, 3000, "Привет\nмир"), l[0])
        assertEquals("Конец", l[1].text)
        assertEquals("Привет\nмир", Subs.at(l, 2000))
        assertNull(Subs.at(l, 3500))
        assertEquals(1, Subs.parse("WEBVTT\n\nNOTE x\n\n00:01.000 --> 00:02.000 line:0\nHi").size)
    }

    @Test
    fun readsAddresses() {
        assertEquals("https://a.example/manifest.json", Engine.address("stremio://a.example/manifest.json"))
        assertEquals("https://a.example/x/manifest.json", Engine.address(" a.example/x/ "))
        assertEquals("http://192.168.1.2:7000/manifest.json", Engine.address("stremio://192.168.1.2:7000/manifest.json"))
        assertEquals("http://b.example/manifest.json", Engine.address("http://b.example/manifest.json"))
    }
}
