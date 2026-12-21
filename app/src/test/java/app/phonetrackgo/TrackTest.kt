package app.phonetrackgo

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket
import kotlin.concurrent.thread

class TrackTest {
    // about 111 m per 0.001 degree of latitude
    private fun f(ts: Long, north: Double, acc: Float = 5f) = Fix(ts, 52.0 + north / 111195.0, 19.0, acc)

    @Test fun normalDrivingPasses() {
        val t = TrackFilter()
        assertEquals(Verdict.MOVE, t.offer(f(0, 0.0)))
        for (i in 1..20) assertEquals(Verdict.MOVE, t.offer(f(i * 5L, i * 100.0)))
    }

    @Test fun jumpInAFieldIsRejected() {
        val t = TrackFilter()
        t.offer(f(0, 0.0)); t.offer(f(5, 20.0))
        assertEquals(Verdict.BAD, t.offer(f(10, 170.0)))   // from 14 km/h to ~108 km/h in 5 s
        assertEquals(Verdict.MOVE, t.offer(f(15, 60.0)))
    }

    @Test fun badFirstPointDoesNotBlock() {
        val t = TrackFilter()
        t.offer(f(0, 0.0))
        assertEquals(Verdict.BAD, t.offer(f(5, 5000.0)))
        assertEquals(Verdict.BAD, t.offer(f(10, 5000.0)))
        assertEquals(Verdict.MOVE, t.offer(f(15, 5000.0)))
        assertEquals(Verdict.MOVE, t.offer(f(20, 5030.0)))
    }

    @Test fun standingStillAddsNoNoise() {
        val t = TrackFilter()
        t.offer(f(0, 0.0))
        assertEquals(Verdict.NOISE, t.offer(f(5, 6.0)))
        assertEquals(Verdict.BAD, t.offer(f(10, 0.0, acc = 120f)))
        assertEquals(Verdict.HEARTBEAT, t.offer(f(700, 4.0)))
    }

    @Test fun simplifyAndSegments() {
        val line = (0..100).map { f(it.toLong(), it * 10.0) }
        assertEquals(2, simplify(line).size)
        assertEquals(1000.0, lengthM(line.filterIndexed { i, _ -> i % 2 == 0 }), 2.0)
        assertEquals(2, segments(listOf(f(0, 0.0), f(5000, 0.0))).size)
    }

    @Test fun loggingLink() {
        val t = Target.parse("https://nxc.example.org/index.php/apps/phonetrack/logGet/abc123/yourname?lat=LAT&lon=LON")!!
        assertEquals("abc123", t.token); assertNull(t.device)
        assertEquals("https://nxc.example.org/index.php/apps/phonetrack/logPostMultiple/abc123/Pixel%208", t.url("Pixel 8"))
        assertEquals("tel", Target.parse("https://x.pl/apps/phonetrack/log/osmand/tok/tel?a=1")!!.device)
        assertNull(Target.parse("http://x.pl/apps/phonetrack/logGet/tok/a"))
        assertNull(Target.parse("https://x.pl/cokolwiek"))
    }

    @Test fun uploadToFakeServer() {
        var got = ""
        var code = 200
        val s = ServerSocket(0, 5, InetAddress.getByName("127.0.0.1"))
        thread(isDaemon = true) {
            while (!s.isClosed) runCatching {
                s.accept().use { c ->
                    val i = c.getInputStream()
                    val head = StringBuilder()
                    while (!head.endsWith("\r\n\r\n")) head.append(i.read().toChar())
                    val len = Regex("(?i)content-length: (\\d+)").find(head)!!.groupValues[1].toInt()
                    val buf = ByteArray(len); var n = 0
                    while (n < len) n += i.read(buf, n, len - n)
                    got = buf.decodeToString()
                    c.getOutputStream().write("HTTP/1.1 $code X\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                }
            }
        }
        val url = "http://127.0.0.1:${s.localPort}/logPostMultiple/t/d"
        assertNull(post(url, body(listOf(Fix(1700000000, 52.5, 18.5, 7f, speed = 3f, bat = 80)))))
        val p = JSONObject(got).getJSONArray("points").getJSONArray(0)
        assertEquals(10, p.length()); assertEquals(52.5, p.getDouble(0), 0.0)
        assertEquals(1700000000L, p.getLong(2)); assertEquals(80, p.getInt(5))
        assertNull(postHa(url, haUser("Pixel 10 Pro"), Fix(1700000000, 52.5, 18.5, 7f, bat = 80)))
        val h = JSONObject(got)
        assertEquals("location", h.getString("_type")); assertEquals("owntracks/pixel_10_pro/phonetrackgo", h.getString("topic"))
        assertEquals(80, h.getInt("batt"))
        code = 201 // NextPush acknowledges with 201
        assertNull(post(url, "pt=test"))
        code = 403
        assertEquals("HTTP 403", post(url, "{}"))
        s.close()
    }

    @Test fun sessionList() {
        val own = """["Farm","tok1","pub",[[5,"Pixel 10 Pro"],[6,"Tractor"]],"1",[],[],[],"no","no"]"""
        val shared = """["Family","tok2","Maria",{"7":{"id":7,"name":"iPhone"}}]"""
        val l = parseSessions("[$own,$shared]")
        assertEquals(Session("Farm", "tok1", null, listOf("Pixel 10 Pro", "Tractor")), l[0])
        assertEquals(Session("Family", "tok2", "Maria", listOf("iPhone")), l[1])
        assertEquals("abc", createdToken("""{"done":1,"token":"abc"}"""))
        assertEquals("abc", Target.parse(logLink("https://n.example.org/", "abc"))!!.token)
    }

    @Test fun batteryRules() {
        // default profile "Balanced": on foot every 60 s, driving every 10 s, still every 10 min
        assertEquals(60_000L, gpsInterval(false, false, 80, false, true))
        assertEquals(10_000L, gpsInterval(false, false, 80, false, true, fast = true))
        assertEquals(60_000L, gpsInterval(false, false, 10, false, true))
        assertEquals(30_000L, gpsInterval(false, false, 10, false, true, fast = true))
        assertEquals(300_000L, gpsInterval(false, false, 3, false, true))
        assertEquals(5_000L, gpsInterval(false, true, 3, false, true))
        assertNull(gpsInterval(true, false, 80, true, true))
        assertEquals(600_000L, gpsInterval(true, false, 80, true, false))
        assertEquals(600_000L, gpsInterval(true, false, 80, false, true))
        assertEquals(60_000L, gpsInterval(true, true, 80, true, true))
    }

    @Test fun adaptiveZone() {
        assertNull(followRadius(FOLLOW_OFF, true, 0f, 600_000))
        assertEquals(200, followRadius(200, false, 30f, 10_000))
        assertEquals(150, followRadius(FOLLOW_AUTO, true, 0f, 600_000))
        assertEquals(150, followRadius(FOLLOW_AUTO, false, 1f, null))
        assertEquals(100, followRadius(FOLLOW_AUTO, false, 1f, 60_000))   // walking: at least 100 m
        assertEquals(300, followRadius(FOLLOW_AUTO, false, 10f, 30_000))  // 36 km/h, every 30 s
        assertEquals(1000, followRadius(FOLLOW_AUTO, false, 30f, 60_000)) // capped
    }

    @Test fun fixModes() {
        val bal = PRESETS[1].second
        assertEquals(Mode.POLL_GPS, fixMode(60_000, false, false, bal, true))
        assertEquals(Mode.CONTINUOUS, fixMode(10_000, false, false, bal, true))
        assertEquals(Mode.POLL_NET, fixMode(600_000, true, false, bal, true))
        assertEquals(Mode.POLL_GPS, fixMode(600_000, true, false, bal, false))
        assertEquals(Mode.POLL_GPS, fixMode(600_000, true, true, bal, true))
        assertEquals(Mode.CONTINUOUS, fixMode(120_000, true, false, PRESETS[5].second, true))
        val home = Fix(0, 52.0, 19.0, 5f)
        assertFalse(netMoved(home, Fix(0, 52.0005, 19.0, 40f)))
        assertTrue(netMoved(home, Fix(0, 52.003, 19.0, 40f)))
        assertFalse(netMoved(home, Fix(0, 52.003, 19.0, 300f)))
        assertFalse(netMoved(null, Fix(0, 52.003, 19.0, 40f)))
        // minimum distance from the profile
        val f = TrackFilter(minDist = 50.0)
        assertEquals(Verdict.MOVE, f.offer(Fix(0, 52.0, 19.0, 5f)))
        assertEquals(Verdict.NOISE, f.offer(Fix(30, 52.0003, 19.0, 5f)))
        assertEquals(Verdict.MOVE, f.offer(Fix(60, 52.0006, 19.0, 5f)))
    }

    @Test fun lastPositionsParsing() {
        val l = parsePositions("""{"tok":{"tablet":{"lat":52.1,"lon":19.2,"timestamp":100,"batterylevel":55,"color":"#ff0000"},"Anna":{"lat":52,"lon":19,"timestamp":50,"batterylevel":null,"color":null}}}""")
        assertEquals(listOf("Anna", "tablet"), l.map { it.name })
        assertNull(l[0].bat); assertNull(l[0].color)
        assertEquals(55, l[1].bat)
        assertTrue(parsePositions("""{"tok":[]}""").isEmpty())
        assertEquals(R.string.ago_min to 5L, ago(300))
    }

    @Test fun historyParsing() {
        val json = """{"tok":{"tel":{"color":null,"points":[{"lat":52,"lon":19,"timestamp":10,"accuracy":5},{"lat":52.001,"lon":19,"timestamp":20,"accuracy":null},{"lat":53,"lon":19,"timestamp":25,"accuracy":5}]}}}"""
        val p = parseHistory(json, "tel")
        assertEquals(3, p.size)
        assertEquals(listOf(10L, 20L), clean(p + p).map { it.ts })
        assertTrue(parseHistory(json, "other").isEmpty())
        assertTrue(parseHistory("""{"tok":[]}""", "tel").isEmpty())
        val custom = Profile(2_000, 2_000, 120_000, 0, 1, 20, false)
        assertEquals(2_000L, gpsInterval(false, false, 80, false, true, pr = custom))
        assertEquals(120_000L, gpsInterval(true, false, 80, false, true, pr = custom))
    }

    @Test fun pauseZones() {
        val z = Zone("Home", 52.0, 19.0, 100)
        assertEquals(z, zoneAt(listOf(z), 52.0005, 19.0))
        assertNull(zoneAt(listOf(z), 52.002, 19.0))
        assertEquals(listOf(z), zonesFromJson(zonesToJson(listOf(z))))
        assertNull(gpsInterval(false, false, 80, true, true, zone = z))
        assertNull(gpsInterval(true, false, 80, false, true, zone = z))
        assertEquals(60_000L, gpsInterval(false, false, 80, false, true, zone = z))
        assertEquals(600_000L, gpsInterval(true, false, 80, false, false, zone = z))
    }

    @Test fun notifications() {
        val url = hookUrl("https://n.example.org/push/abc", "enter", "Home and field", "Anna")
        // PhoneTrack POSTs whatever follows "?"
        assertEquals("Anna · Home and field" to R.string.event_enter, parsePush(url.substringAfter('?')))
        assertEquals(R.string.event_test, parsePush("pt=test")!!.second)
        assertNull(parsePush("cos=innego"))
        val json = """{"3":{"id":3,"token":"tok","shares":[],"devices":[{"id":7,"name":"Anna","geofences":{"9":{"id":9,"name":"PTG Jan: Home","urlenter":"u","urlleave":""}}}]}}"""
        assertEquals(OwnDevice(3, 7, listOf(Fence(9, "PTG Jan: Home", "u", ""))), findOwnDevice(json, "tok", "Anna"))
        assertNull(findOwnDevice(json.replace("\"shares\":[],", ""), "tok", "Anna"))
        val b = JSONObject(fenceBody("Jan", "Anna", Zone("Home", 52.0, 19.0, 100), "https://n/push/x", true, false))
        assertEquals("PTG Jan: Home", b.getString("name")); assertEquals("", b.getString("urlleave"))
        // always 500 m each way although the zone radius is 100 m
        assertEquals(1000.0, (b.getDouble("latmax") - b.getDouble("latmin")) * 110540.0, 1.0)
    }

    @Test fun nearZoneUploads() {
        val z = listOf(Zone("Home", 52.0, 19.0, 100))
        assertTrue(nearZone(z, 52.017, 19.0)); assertFalse(nearZone(z, 52.019, 19.0))
        assertEquals(30_000L, uploadInterval(false, 80, true))
        assertEquals(30_000L, uploadInterval(false, 10, true))
        assertEquals(900_000L, uploadInterval(false, 3, true))
        assertEquals(300_000L, uploadInterval(false, 80, false))
    }
}
