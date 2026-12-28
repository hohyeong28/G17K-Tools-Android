package com.mw.update4g17k

import android.content.Context
import java.util.Locale

internal const val WORLD_LIMIT = 5

internal data class ClockEntry(val city: WatchCity, val place: ClockPlace?) {
    fun current(at: Long) = place?.city(at, city.id) ?: city
}

internal data class ClockPlan(
    val remove: List<Int>,
    val update: List<WatchCity>,
    val create: List<WatchCity>
)

internal fun checkedCities(rows: List<WatchCity>): List<WatchCity> {
    check(rows.size <= WORLD_LIMIT && rows.all { it.id in 0 until WORLD_LIMIT } &&
        rows.distinctBy { it.id }.size == rows.size) { "도시 목록을 확인할 수 없습니다. 다시 불러오세요." }
    return rows
}

// The firmware appends new records and assigns the first free ID. Display order
// therefore need not match the ID order. Reuse slots instead of clearing the watch.
internal fun clockPlan(previous: List<WatchCity>, desired: List<WatchCity>): ClockPlan {
    checkedCities(previous)
    require(desired.size <= WORLD_LIMIT) { "도시는 최대 5개까지 등록할 수 있습니다." }
    require(desired.map { it.name.lowercase(Locale.ROOT) }.distinct().size == desired.size) {
        "같은 도시는 한 번만 등록할 수 있습니다."
    }
    val wanted = desired.map { it.name }.toMutableSet()
    val remove = previous.filterNot { wanted.remove(it.name) }
        .take((previous.size - desired.size).coerceAtLeast(0)).map { it.id }
    val kept = previous.filterNot { it.id in remove }
    val update = kept.zip(desired).mapNotNull { (old, entry) ->
        entry.copy(id = old.id).takeIf { it != old }
    }
    return ClockPlan(remove, update, desired.drop(kept.size).map { it.copy(id = 0) })
}

internal fun verifyCities(received: List<WatchCity>, desired: List<WatchCity>) {
    checkedCities(received)
    check(received.size == desired.size && received.zip(desired).all { (actual, expected) ->
        actual == expected.copy(id = actual.id)
    }) { "워치의 도시 목록과 일치하지 않습니다. 다시 불러온 후 확인하세요." }
}

// Bound local time checks to once a day, except just after an offset change.
// No polling of the watch is necessary when the offset stays the same.
internal fun nextZoneCheck(places: List<ClockPlace>, now: Long): Long {
    if (places.isEmpty()) return 0L
    var delay = 86_400_000L
    for (place in places.distinctBy { it.zoneId }) {
        val offset = place.offsetAt(now)
        if (place.offsetAt(now + delay) == offset) continue
        var start = 0L
        while (delay - start > 1000L) {
            val mid = (delay + start) / 2
            if (place.offsetAt(now + mid) == offset) start = mid else delay = mid
        }
    }
    return delay.coerceAtLeast(1000L)
}

internal object WorldClockSync {
    private fun storage(context: Context, address: String) =
        context.applicationContext.getSharedPreferences(
            "world_clocks_" + address.uppercase(Locale.ROOT), Context.MODE_PRIVATE
        )

    private fun associations(context: Context, address: String): List<ClockEntry> {
        val prefs = storage(context, address)
        return (0 until WORLD_LIMIT).mapNotNull { id ->
            val name = prefs.getString("name$id", null) ?: return@mapNotNull null
            val zone = prefs.getString("zone$id", null)
            val offset = prefs.getInt("offset$id", Int.MIN_VALUE)
            val place = clockPlaces.find { it.name == name && it.zoneId == zone }
            if (offset !in -48..56 || place == null) return@mapNotNull null
            ClockEntry(WatchCity(id, name, offset), place)
        }
    }

    private fun remember(context: Context, address: String, entries: List<ClockEntry>) {
        val edit = storage(context, address).edit().clear()
        entries.forEach { (city, place) ->
            if (place != null && !city.local) {
                edit.putString("name${city.id}", city.name)
                    .putString("zone${city.id}", place.zoneId)
                    .putInt("offset${city.id}", city.offset)
            }
        }
        check(edit.commit()) { "워치에 저장했으나 앱에 시간대를 기록하지 못했습니다. 다시 확인하세요." }
    }

    // Do not claim or overwrite cities from other apps, an old pairing or a reset watch.
    internal fun match(rows: List<WatchCity>, known: List<ClockEntry>): List<ClockEntry> =
        checkedCities(rows).map { city -> ClockEntry(city, known.find { it.city == city }?.place) }

    fun load(context: Context, address: String, io: WatchSettingsIo) =
        match(io.readCities(), associations(context, address))

    fun save(context: Context, address: String, io: WatchSettingsIo, initial: List<ClockEntry>,
             edited: List<ClockEntry>) {
        val before = io.readCities()
        check(before == initial.map { it.city }) {
            "워치에서 도시가 변경되었습니다. 목록을 다시 불러오세요."
        }
        val now = System.currentTimeMillis()
        val desired = edited.map { it.current(now) }
        val plan = clockPlan(before, desired)
        plan.remove.forEach { io.deleteCity(it) }
        plan.update.forEach { io.updateCity(it) }
        plan.create.forEach { io.createCity(it) }
        val actual = io.readCities()
        verifyCities(actual, desired)
        remember(context, address, actual.zip(edited) { city, row -> row.copy(city = city) })
    }

    fun refresh(context: Context, address: String, io: WatchSettingsIo): Long {
        val known = associations(context, address)
        if (known.isEmpty()) return 0L
        val now = System.currentTimeMillis()
        if (known.none { it.current(now) != it.city }) {
            return nextZoneCheck(known.mapNotNull { it.place }, now)
        }
        val rows = match(io.readCities(), known)
        val desired = rows.map { it.current(now) }
        val changes = desired.filterIndexed { index, city -> city != rows[index].city }
        changes.forEach { io.updateCity(it) }
        if (changes.isNotEmpty()) verifyCities(io.readCities(), desired)
        remember(context, address, rows.zip(desired) { row, city -> row.copy(city = city) })
        return nextZoneCheck(rows.mapNotNull { it.place }, now)
    }
}
