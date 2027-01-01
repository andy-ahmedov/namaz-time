package ru.namaztime.tv.domain

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class PreparedPrayerScheduleTest {
    private val engine = PrayerTimeEngine()

    @Test
    fun `prepared full leap year matches raw resolution across countdown policies and boundaries`() {
        val schedule = fullYear()
        policies().forEach { policy ->
            val policyEngine = PrayerTimeEngine(policy)
            val prepared = policyEngine.prepare(schedule).ready()
            schedule.days.forEach { day ->
                val date = LocalDate.parse(day.localDate)
                listOf("00:00:00", "03:10:00", "03:10:00.000000001", "13:15:00", "23:59:59").forEach { time ->
                    val now = java.time.LocalDateTime.parse("$date" + "T$time")
                        .atZone(ZoneId.of(schedule.timezoneId)).toInstant()
                    assertEquals("$date $time $policy", policyEngine.resolve(schedule, now), policyEngine.resolve(prepared, now))
                }
            }
        }
    }

    @Test
    fun `prepare reads days and date overrides linearly and ticks never revisit input`() {
        listOf(1, 30, 365, 366).forEach { count ->
            val source = fullYear()
            val days = CountingList(source.days.take(count))
            val overrides = CountingList(source.iqamahDateOverrides.take(count))
            val schedule = source.copy(days = days, iqamahDateOverrides = overrides)
            val prepared = engine.prepare(schedule).ready()
            assertTrue("$count days read ${days.reads} times", days.reads <= count * 4)
            assertTrue("$count overrides read ${overrides.reads} times", overrides.reads <= count * 4)
            val dayReads = days.reads
            val overrideReads = overrides.reads
            repeat(1_000) { tick ->
                engine.resolve(prepared, Instant.parse("2028-01-01T00:00:00Z").plusSeconds(tick.toLong()))
            }
            assertEquals(dayReads, days.reads)
            assertEquals(overrideReads, overrides.reads)
        }
    }

    @Test
    fun `prepared content remains immutable after caller mutates every input collection`() {
        val source = fullYear()
        val days = source.days.toMutableList()
        val rules = source.iqamahRules.toMutableList()
        val overrides = source.iqamahDateOverrides.toMutableList()
        val sessions = source.jumuahSessions.toMutableList()
        val prepared = engine.prepare(source.copy(days = days, iqamahRules = rules,
            iqamahDateOverrides = overrides, jumuahSessions = sessions)).ready()
        val now = Instant.parse("2028-01-07T09:30:00Z")
        val expected = engine.resolve(prepared, now)
        days.clear()
        rules.clear()
        overrides.clear()
        sessions.clear()
        assertEquals(expected, engine.resolve(prepared, now))
        val available = expected as PrayerTimeResolution.Available
        assertThrows(UnsupportedOperationException::class.java) {
            (available.prayers as MutableMap).clear()
        }
        assertThrows(UnsupportedOperationException::class.java) {
            (available.jumuahSessions as MutableList).clear()
        }
        assertEquals(expected, engine.resolve(prepared, now))
    }

    @Test
    fun `ticks reuse resolved prayer collections and roll over without preparing again`() {
        val prepared = engine.prepare(fullYear()).ready()
        val before = engine.resolve(prepared, Instant.parse("2028-02-28T23:59:59Z")) as PrayerTimeResolution.Available
        val earlier = engine.resolve(prepared, Instant.parse("2028-02-28T12:00:00Z")) as PrayerTimeResolution.Available
        val after = engine.resolve(prepared, Instant.parse("2028-02-29T00:00:00Z")) as PrayerTimeResolution.Available
        assertSame(before.prayers, earlier.prayers)
        assertSame(before.jumuahSessions, earlier.jumuahSessions)
        assertEquals(LocalDate.parse("2028-02-29"), before.nextEvent?.localDate)
        assertEquals(LocalDate.parse("2028-02-29"), after.localDate)
    }

    @Test
    fun `outside coverage and final date retain explicit missing next event`() {
        val prepared = engine.prepare(PrayerScheduleInput("UTC", listOf(day("2028-12-31")))) .ready()
        assertNull((engine.resolve(prepared, Instant.parse("2028-12-31T23:00:00Z")) as PrayerTimeResolution.Available).nextEvent)
        assertEquals(PrayerTimeResolution.Unavailable("SCHEDULE_DATE_OUTSIDE_COVERAGE", LocalDate.parse("2029-01-01")),
            engine.resolve(prepared, Instant.parse("2029-01-01T00:00:00Z")))
        assertEquals(PrayerTimeResolution.Unavailable("SCHEDULE_INVALID_LOCAL_VALUE"), engine.resolve(prepared, Instant.MAX))
    }

    @Test
    fun `future day iqamah failure blocks preparation without changing raw current day contract`() {
        val schedule = PrayerScheduleInput("UTC", listOf(day("2028-01-01"), day("2028-01-02").copy(isha = "23:00")),
            iqamahRules = listOf(rule().copy(prayer = "isha", offsetMinutes = 120)))
        assertEquals(PrayerSchedulePreparation.Invalid("IQAMAH_CROSSES_LOCAL_DATE", LocalDate.parse("2028-01-02")), engine.prepare(schedule))
        assertEquals("IQAMAH_CROSSES_LOCAL_DATE", engine.validate(schedule))
        assertTrue(engine.resolve(schedule, Instant.parse("2028-01-01T12:00:00Z")) is PrayerTimeResolution.Available)
    }

    @Test
    fun `structure support codes and precedence are preserved`() {
        val valid = PrayerScheduleInput("UTC", listOf(day("2028-01-01")))
        val cases = listOf(
            valid.copy(days = emptyList()) to "SCHEDULE_EMPTY",
            valid.copy(days = listOf(day("2028-01-01"), day("2028-01-01"))) to "SCHEDULE_DUPLICATE_DATE",
            valid.copy(days = listOf(day("2028-01-01"), day("2028-01-03"))) to "SCHEDULE_DATE_GAP",
            valid.copy(days = listOf(day("invalid"))) to "SCHEDULE_INVALID_LOCAL_VALUE",
            valid.copy(timezoneId = "+03:00") to "SCHEDULE_INVALID_TIMEZONE",
            valid.copy(timezoneId = "invalid") to "SCHEDULE_INVALID_LOCAL_VALUE",
            valid.copy(iqamahRules = listOf(rule(), rule())) to "IQAMAH_RULE_DUPLICATE_ID",
            valid.copy(iqamahRules = listOf(rule().copy(prayer = "sunrise"))) to "IQAMAH_RULE_INVALID",
            valid.copy(iqamahRules = listOf(rule().copy(weekdaysMask = 0))) to "IQAMAH_RULE_INVALID",
            valid.copy(iqamahRules = listOf(rule().copy(priority = -1))) to "IQAMAH_RULE_INVALID",
            valid.copy(iqamahRules = listOf(rule().copy(validTo = "2027-12-31"))) to "IQAMAH_RULE_INVALID",
            valid.copy(iqamahRules = listOf(rule().copy(mode = "unknown"))) to "IQAMAH_RULE_INVALID",
            valid.copy(iqamahRules = listOf(rule().copy(offsetMinutes = 241))) to "IQAMAH_RULE_INVALID",
            valid.copy(iqamahDateOverrides = listOf(override(), override())) to "IQAMAH_OVERRIDE_DUPLICATE",
            valid.copy(iqamahDateOverrides = listOf(override().copy(prayer = "unknown"))) to "IQAMAH_OVERRIDE_INVALID",
            valid.copy(jumuahSessions = listOf(session(), session())) to "JUMUAH_DUPLICATE_ID",
            valid.copy(jumuahSessions = listOf(session().copy(validTo = "2027-12-31"))) to "JUMUAH_SESSION_INVALID",
            valid.copy(days = listOf(day("2028-01-01").copy(fajr = "13:00"))) to "SCHEDULE_PRAYER_ORDER_INVALID",
            valid.copy(iqamahRules = listOf(rule().copy(mode = "fixed_time", fixedTime = "01:00", offsetMinutes = null))) to "IQAMAH_BEFORE_ADHAN",
            valid.copy(iqamahRules = listOf(rule(), rule().copy(id = "second"))) to "IQAMAH_RULE_AMBIGUOUS",
        )
        cases.forEach { (input, code) ->
            assertEquals(code, (engine.prepare(input) as PrayerSchedulePreparation.Invalid).supportCode)
            assertEquals(code, engine.validate(input))
        }
    }

    @Test
    fun `override still suppresses otherwise ambiguous rules and higher priority clears lesser ties`() {
        val rules = listOf(rule(), rule().copy(id = "second"), rule().copy(id = "highest", priority = 5))
        val source = PrayerScheduleInput("UTC", listOf(day("2028-01-01")), iqamahRules = rules)
        val now = Instant.parse("2028-01-01T03:00:00Z")
        assertEquals(engine.resolve(source, now), engine.resolve(engine.prepare(source).ready(), now))
        val overridden = source.copy(iqamahRules = rules.dropLast(1), iqamahDateOverrides = listOf(override().copy(prayer = "fajr", fixedTime = "03:40")))
        assertEquals(engine.resolve(overridden, now), engine.resolve(engine.prepare(overridden).ready(), now))
    }

    @Test
    fun `tomorrow fajr DST failure precedes tomorrow prayer order failure`() {
        val schedule = PrayerScheduleInput("Europe/London", listOf(day("2028-03-25"), day("2028-03-26").copy(fajr = "01:30", dhuhr = "04:00")))
        assertEquals(PrayerSchedulePreparation.Invalid("SCHEDULE_NONEXISTENT_LOCAL_TIME", LocalDate.parse("2028-03-26")), engine.prepare(schedule))
    }

    @Test
    fun `DST overlaps remain rejected`() {
        val schedule = PrayerScheduleInput("Europe/London", listOf(day("2028-10-29").copy(fajr = "01:30")))
        assertEquals(PrayerSchedulePreparation.Invalid("SCHEDULE_AMBIGUOUS_LOCAL_TIME", LocalDate.parse("2028-10-29")), engine.prepare(schedule))
    }

    @Test
    fun `policy excluded sunrise and iqamah DST events retain validation behavior`() {
        val sunrise = PrayerScheduleInput("Europe/London", listOf(day("2028-03-26").copy(fajr = "00:30", sunrise = "01:30")))
        assertTrue(engine.prepare(sunrise) is PrayerSchedulePreparation.Ready)
        assertEquals("SCHEDULE_NONEXISTENT_LOCAL_TIME", PrayerTimeEngine(CountdownPolicy(includeSunrise = true)).validate(sunrise))
        val iqamah = sunrise.copy(days = listOf(sunrise.days.single().copy(sunrise = "05:00")),
            iqamahRules = listOf(rule().copy(mode = "fixed_time", fixedTime = "01:30", offsetMinutes = null)))
        assertEquals("SCHEDULE_NONEXISTENT_LOCAL_TIME", engine.validate(iqamah))
        assertTrue(PrayerTimeEngine(CountdownPolicy(includeIqamah = false)).prepare(iqamah) is PrayerSchedulePreparation.Ready)
    }

    @Test
    fun `preparation owns its countdown policy`() {
        val input = PrayerScheduleInput("UTC", listOf(day("2028-01-01")))
        val policyEngine = PrayerTimeEngine(CountdownPolicy(includeSunrise = true))
        val prepared = policyEngine.prepare(input).ready()
        val now = Instant.parse("2028-01-01T04:00:00Z")
        assertEquals(policyEngine.resolve(input, now), engine.resolve(prepared, now))
    }

    @Test
    fun `timezone skipped whole date preserves local noon validation failure`() {
        val input = PrayerScheduleInput("Pacific/Apia", listOf(day("2011-12-30")))
        assertEquals(PrayerSchedulePreparation.Invalid("SCHEDULE_DATE_OUTSIDE_COVERAGE", LocalDate.parse("2011-12-31")), engine.prepare(input))
    }

    private fun PrayerSchedulePreparation.ready(): PreparedPrayerSchedule {
        assertTrue("expected prepared schedule, got $this", this is PrayerSchedulePreparation.Ready)
        return (this as PrayerSchedulePreparation.Ready).schedule
    }

    private fun fullYear(): PrayerScheduleInput {
        val days = (0L until 366L).map { day(LocalDate.of(2028, 1, 1).plusDays(it).toString()) }
        return PrayerScheduleInput("UTC", days,
            iqamahRules = listOf(rule(), rule().copy(id = "friday", priority = 2, weekdaysMask = 1 shl 4, offsetMinutes = 30)),
            iqamahDateOverrides = days.map { override().copy(localDate = it.localDate) },
            jumuahSessions = listOf(session(), session().copy(id = "second", salahTime = "14:00")))
    }

    private fun policies(): List<CountdownPolicy> = (0..7).map {
        CountdownPolicy(includeSunrise = it and 1 != 0, includeIqamah = it and 2 != 0, includeJumuah = it and 4 != 0)
    }

    private fun day(date: String) = PrayerDayInput(date, "03:10", "05:00", "12:00", "16:00", "19:00", "21:00")
    private fun rule() = IqamahRuleInput("base", "fajr", "2028-01-01", "2028-12-31", 127, 1, "offset_after_adhan", null, 20)
    private fun override() = IqamahDateOverrideInput("2028-01-01", "asr", "fixed_time", "16:15", null)
    private fun session() = JumuahSessionInput("first", "Friday", "13:00", "13:15", "2028-01-01", "2028-12-31")

    private class CountingList<T>(private val values: List<T>) : AbstractList<T>() {
        var reads: Int = 0
            private set
        override val size: Int get() = values.size
        override fun get(index: Int): T {
            reads++
            return values[index]
        }
    }
}
