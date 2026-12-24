package nz.galaxybridge.watch

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset

class FixesTest {
    private fun ms(d: String, zone: String) = LocalDateTime.parse(d).atZone(ZoneId.of(zone)).toInstant().toEpochMilli()
    private fun utc(d: String) = LocalDate.parse(d).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()

    @Test fun allDayEventsStayOnTheirDay() {
        for (zone in listOf("Pacific/Auckland", "America/Los_Angeles", "UTC", "Asia/Kolkata")) {
            // the iPhone's all-day event: midnight to 23:59:59, local time
            val one = CalendarMirror.allDayUtc(ms("2026-12-25T00:00:00", zone), ms("2026-12-25T23:59:59", zone), ZoneId.of(zone))
            assertEquals(zone, utc("2026-12-25") to utc("2026-12-26"), one)
            // the same with an end at the next midnight, and one over three days
            assertEquals(zone, one, CalendarMirror.allDayUtc(ms("2026-12-25T00:00:00", zone), ms("2026-12-26T00:00:00", zone), ZoneId.of(zone)))
            assertEquals(zone, utc("2026-12-25") to utc("2026-12-28"),
                CalendarMirror.allDayUtc(ms("2026-12-25T00:00:00", zone), ms("2026-12-27T23:59:59", zone), ZoneId.of(zone)))
        }
        // over the change to summer time, when a day has 23 hours
        assertEquals(utc("2026-09-27") to utc("2026-09-28"),
            CalendarMirror.allDayUtc(ms("2026-09-27T00:00:00", "Pacific/Auckland"), ms("2026-09-27T23:59:59", "Pacific/Auckland"), ZoneId.of("Pacific/Auckland")))
    }

    @Test fun stepsAfterARestartCount() {
        assertEquals(40, StepCounter.delta(1_000, 1_040))
        assertEquals(0, StepCounter.delta(1_000, 1_000))
        assertEquals(250, StepCounter.delta(9_000, 250)) // the counter began again at 0
    }

    @Test fun oneBadFirstBeatDoesNotLoseTheRecording() {
        val good = List(60) { 800 + (it % 5) * 10 }
        val clean = Hrv.compute(good)
        assertNotNull(clean)
        for (artefact in listOf(400, 1_700)) {
            val r = Hrv.compute(listOf(artefact) + good)
            assertNotNull("first beat $artefact", r)
            assertEquals(clean!!.rmssd, r!!.rmssd, 0.5)
        }
        assertNull(Hrv.compute(emptyList()))
    }

    @Test fun oversizedRepliesAreRefused() {
        assertEquals("hello", Updater.readText("hello".byteInputStream(), 5))
        assertThrows(IllegalStateException::class.java) { Updater.readText("hello!".byteInputStream(), 5) }
    }

    @Test fun oldWeatherIsNotShown() {
        val now = 1_800_000_000_000
        LinkService.weather.value = PhoneMessage.Weather("Rotorua", 18.9, 21.0, 9.0, 1, now - 3_600_000)
        assertNotNull(PhoneInfo.weather(now))
        assertNull(PhoneInfo.weather(now + 12 * 3_600_000))
        LinkService.weather.value = null
    }

    @Test fun forecastIsCheckedAndKept() {
        val w = PhoneMessage.decode("""{"t":"weather","place":"Rotorua","temp":18.5,"hi":21,"lo":9,"code":3,"at":5,"days":[
            {"d":"2026-12-25","hi":21,"lo":9,"code":3},{"d":"nonsense","hi":1,"lo":1},{"d":"2026-12-27","hi":19.6,"lo":-0.6,"code":61,"rain":140},
            {"d":"2026-12-28","hi":19,"lo":8,"code":0,"rain":10}]}""".toByteArray()) as PhoneMessage.Weather
        assertEquals(listOf("2026-12-25", "2026-12-27"), w.days.map { it.date.toString() }) // three at most, the bad one left out
        assertEquals(listOf(-1, -1), w.days.map { it.rain })
        val stored = org.json.JSONObject().put("t", "weather").put("temp", 1).put("hi", 1).put("lo", 1).put("days", PhoneMessage.forecastJson(w.days))
        assertEquals(w.days, (PhoneMessage.decode(stored.toString().toByteArray()) as PhoneMessage.Weather).days)
        assertEquals(emptyList<PhoneMessage.Day>(), (PhoneMessage.decode("""{"t":"weather","temp":1,"hi":1,"lo":1}""".toByteArray()) as PhoneMessage.Weather).days)
        val shown = WeatherTile.nextDays(w.days, LocalDate.parse("2026-12-25"))
        assertEquals(1, shown.size)
        assertTrue(shown[0], shown[0].contains("20°") && shown[0].contains("-1°") && !shown[0].contains("%"))
        assertTrue(WeatherTile.nextDays(w.days, LocalDate.parse("2027-01-01")).isEmpty())
    }

    @Test fun leftBehindOnlyBuzzesWhenItHelps() {
        fun alert(on: Boolean = true, android: Boolean = false, charging: Boolean = false, asleep: Boolean = false, up: Long = 600_000) =
            LeftBehind.shouldAlert(on, android, charging, asleep, up)
        assertTrue(alert())
        assertTrue(!alert(on = false) && !alert(android = true) && !alert(charging = true) && !alert(asleep = true) && !alert(up = 30_000))
        assertTrue(WatchSettings.isValid(WatchSettings.LEFT_BEHIND, 1))
    }

    @Test fun intervalsGoThroughEveryRound() {
        val p = IntervalPlan(workSec = 40, restSec = 20, rounds = 3)
        fun at(sec: Double) = p.at((sec * 1000).toLong())
        val W = IntervalPlan.Phase.WORK; val R = IntervalPlan.Phase.REST
        assertEquals(IntervalPlan.Position(IntervalPlan.Phase.READY, 1, 5), at(0.0))
        assertEquals(IntervalPlan.Position(W, 1, 40), at(5.0))
        assertEquals(IntervalPlan.Position(W, 1, 1), at(44.5))
        assertEquals(IntervalPlan.Position(R, 1, 20), at(45.0))
        assertEquals(IntervalPlan.Position(W, 2, 40), at(65.0))
        assertEquals(IntervalPlan.Position(W, 3, 1), at(164.9))
        assertEquals(IntervalPlan.Phase.DONE, at(165.0).phase) // no rest after the last round
        assertEquals(165, p.totalSec)
        assertEquals(W, IntervalPlan(30, 0, 2).at(35_000).phase) // no rest at all: straight on
        assertEquals(IntervalPlan(5, 0, 50), IntervalPlan(-3, -1, 900).valid())
    }

    @Test fun trafficCanBeCountedFromSeveralThreads() {
        val p = LinkPriority()
        val errors = java.util.Collections.synchronizedList(ArrayList<Throwable>())
        val threads = (1..6).map { Thread { runCatching { for (i in 0 until 20_000L) p.note(i / 4, 512) }.onFailure { errors += it } }.apply { start() } }
        threads.forEach { it.join() }
        assertTrue(errors.toString(), errors.isEmpty())
    }
}
