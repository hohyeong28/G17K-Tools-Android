package com.mw.update4g17k

import java.io.DataInputStream
import java.io.InputStream
import kotlin.math.roundToInt

// See assets/third_party/WeatherDistricts.txt. Each polygon starts with an
// exterior ring, followed by its holes. Coordinates are WGS84 microdegrees.
internal class WeatherDistricts(input: InputStream) {
    private class Ring(data: DataInputStream) {
        private val left = data.readInt()
        private val bottom = data.readInt()
        private val right = data.readInt()
        private val top = data.readInt()
        private val xy = IntArray(data.readInt() * 2) { data.readInt() }

        fun contains(x: Int, y: Int): Boolean {
            if (x !in left..right || y !in bottom..top) return false
            var inside = false
            for (i in 2 until xy.size step 2) {
                val y0 = xy[i - 1]
                val y1 = xy[i + 1]
                if ((y0 > y) == (y1 > y)) continue
                val x0 = xy[i - 2]
                val cross = (xy[i] - x0).toLong() * (y - y0) - (x - x0).toLong() * (y1 - y0)
                if ((cross > 0) == (y1 > y0)) inside = !inside
            }
            return inside
        }
    }

    private class District(data: DataInputStream) {
        val name = data.readUTF()
        val polygons = List(data.readInt()) { List(data.readInt()) { Ring(data) } }
    }

    private val districts = DataInputStream(input.buffered()).use { data ->
        List(data.readInt()) { District(data) }
    }

    fun name(point: WeatherPoint): String? {
        val x = (point.lon * 1e6).roundToInt()
        val y = (point.lat * 1e6).roundToInt()
        return districts.firstOrNull { district ->
            district.polygons.any { rings ->
                rings.first().contains(x, y) && (1 until rings.size).none { rings[it].contains(x, y) }
            }
        }?.name
    }
}
