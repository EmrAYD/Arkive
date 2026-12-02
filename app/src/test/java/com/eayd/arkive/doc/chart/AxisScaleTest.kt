package com.eayd.arkive.doc.chart

import org.junit.Assert.assertEquals
import org.junit.Test

class AxisScaleTest {

    private fun check(s: AxisScale, min: Double, max: Double, unit: Double) {
        assertEquals(min, s.min, 1e-9)
        assertEquals(max, s.max, 1e-9)
        assertEquals(unit, s.unit, 1e-9)
    }

    @Test
    fun excelLikeAutomaticScale() {
        check(AxisScale.auto(10.0, 40.0, 10), 0.0, 45.0, 5.0)
        check(AxisScale.auto(0.0, 100.0, 6), 0.0, 120.0, 20.0)
        check(AxisScale.auto(-30.0, 50.0, 8), -40.0, 60.0, 20.0)
        check(AxisScale.auto(95.0, 100.0, 6), 94.0, 101.0, 1.0)
        check(AxisScale.auto(0.0, 0.0, 6), 0.0, 1.0, 0.2)
    }

    @Test
    fun fixedValuesWin() {
        check(AxisScale.auto(10.0, 40.0, 10, fixedMin = 5.0, fixedMax = 50.0, fixedUnit = 15.0), 5.0, 50.0, 15.0)
        assertEquals(listOf(5.0, 20.0, 35.0, 50.0), AxisScale.auto(10.0, 40.0, 10, fixedMin = 5.0, fixedMax = 50.0, fixedUnit = 15.0).ticks())
    }

    @Test
    fun logarithmic() {
        val s = AxisScale.auto(3.0, 800.0, 5, logBase = 10.0)
        assertEquals(1.0, s.min, 1e-9)
        assertEquals(1000.0, s.max, 1e-9)
        assertEquals(listOf(1.0, 10.0, 100.0, 1000.0), s.ticks())
        assertEquals(0.5, s.fraction(31.6227766), 1e-6)
    }

    @Test
    fun niceAndClean() {
        assertEquals(0.5, AxisScale.nice(0.3), 1e-12)
        assertEquals(2.0, AxisScale.nice(1.2), 1e-12)
        assertEquals(10.0, AxisScale.nice(7.0), 1e-12)
        assertEquals(0.3, AxisScale.clean(0.1 + 0.2), 0.0)
    }
}
