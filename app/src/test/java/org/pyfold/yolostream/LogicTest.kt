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

    @Test fun keepsOnlyTheCatalogueOfStremio() {
        assertTrue(Engine.own("https://v3-cinemeta.strem.io/manifest.json"))
        assertFalse(Engine.own("https://strem.io.evil.example/manifest.json"))
        assertFalse(Engine.own("https://torrentio.strem.fun/manifest.json"))
    }

    @Test fun knowsAnime() {
        fun meta(country: String, genre: String) = json.parseToJsonElement("{\"country\":\"$country\",\"genres\":[\"$genre\"]}") as kotlinx.serialization.json.JsonObject
        assertTrue(Lampac.anime(meta("Japan, United States", "Animation")))
        assertFalse(Lampac.anime(meta("Japan", "Drama")))
        assertFalse(Lampac.anime(meta("United States", "Animation")))
    }

    @Test fun loadSurvivesTheFile() {
        val x = Load("tt1:1:2", "tt1", "series", "A", season = 1, episode = 2, state = Load.State.DONE, url = "https://x/a.m3u8", mime = "application/x-mpegURL", keys = listOf(listOf(0, 1, 2)), skips = listOf(Skip(1, 2, true)))
        val s = kotlinx.serialization.builtins.ListSerializer(Load.serializer())
        assertEquals(listOf(x), json.decodeFromString(s, json.encodeToString(s, listOf(x))))
        assertEquals("tt1:1:2", x.source().local)
        assertEquals(listOf("tt1:1:2"), Load.details(x, listOf(x)).episodes.map { it.id })
    }

    @Test fun russianVoiceBeatsQuality() {
        fun source(voice: String, height: Int) = Source(voice, "", "x", Kind.DIRECT, "https://x/$voice", facts = Facts(height, languages = setOf(Lampac.voice("Filmix", voice))))
        val dub = source("LostFilm", 480)
        assertEquals(dub, Picker.best(listOf(source("Оригинал", 1080), dub), Choice(), false))
        assertEquals("uk", Lampac.voice("Ashdi", "Дубляж"))
        assertEquals("ru", Lampac.voice("Filmix", ""))
    }

    @Test fun names() {
        Names.load(java.io.File("src/main/assets/names.bin").readBytes())
        assertEquals("Интерстеллар", Names.of("tt0816692"))
        assertEquals("Игра престолов", Names.of("tt0944947"))
        assertEquals(null, Names.of("kitsu:1"))
        val found = Names.search("во все тяж")
        assertEquals("tt0903747", found.first().id)
        assertEquals("series", found.first().type)
        assertEquals("tt0816692", Names.search("интерстел").first().id)
    }

    @Test fun rooms() {
        assertEquals("AbC_-12345", Room.code("yolostream://room/AbC_-12345"))
        assertNull(Room.code("yolostream://room/../x"))
        assertNull(Room.code("https://evil.example/r/AbC_-12345"))
        val s = RoomState(playing = true, at = 1000, stamp = 5000)
        assertEquals(3000, s.position(7000))
        assertEquals(1000, s.copy(waiting = true).position(7000))
        assertEquals(1000, s.copy(playing = false).position(7000))
        val got = json.decodeFromString<RoomState>("{\"v\":2,\"media\":{\"url\":\"https://x/a\"},\"n\":1,\"said\":[{\"id\":1,\"me\":\"a\",\"text\":\"да\"}],\"people\":2}")
        assertEquals("https://x/a", got.media?.url)
    }
}
