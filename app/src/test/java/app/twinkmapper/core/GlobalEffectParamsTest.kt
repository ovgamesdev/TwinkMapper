package app.twinkmapper.core

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Общие масштаб и скорость эффектов: команды, ответы прошивки и расчёт действующих значений. */
class GlobalEffectParamsTest {

    private fun gt(vararg b: Int) = byteArrayOf('G'.code.toByte(), 'T'.code.toByte(), *b.map { it.toByte() }.toByteArray())

    @Test fun commands() {
        assertArrayEquals(gt(4, 8), GtProtocol.resetOwnScale())
        assertArrayEquals(gt(4, 9), GtProtocol.resetOwnSpeed())
        assertArrayEquals(gt(6, 0), GtProtocol.globalParamsQuery())
        assertArrayEquals(gt(6, 1, 80), GtProtocol.setGlobalScaleGradient(80))
        assertArrayEquals(gt(6, 2, 255), GtProtocol.setGlobalScaleNoise(999))
        assertArrayEquals(gt(6, 3, 0), GtProtocol.setGlobalSpeed(-5))
        assertArrayEquals(gt(6, 4), GtProtocol.resetAllOwn())
    }

    @Test fun globalReply() {
        val r = gt(6, 1, 80, 120, 200)
        assertEquals(GlobalEffectParams(1, 80, 120, 200), GtProtocol.parseGlobalParams(r, r.size))
        assertNull(GtProtocol.parseGlobalParams(r, r.size - 1))
        assertNull(GtProtocol.parseGlobalParams(gt(4, 1, 80, 120, 200), 7)) // ответ другого типа
    }

    @Test fun effectReplyFlags() {
        // старая прошивка: без байта флагов — значения «общие» не определены, флаги сброшены
        val old = gt(4, 1, 200, 50)
        assertEquals(EffectParams(true, 200, 50, ownScale = false, ownSpeed = false), GtProtocol.parseEffect(old, old.size))
        val none = gt(4, 0, 10, 20, 0)
        assertEquals(EffectParams(false, 10, 20, false, false), GtProtocol.parseEffect(none, none.size))
        val scaleOnly = gt(4, 1, 10, 20, 1)
        assertEquals(EffectParams(true, 10, 20, true, false), GtProtocol.parseEffect(scaleOnly, scaleOnly.size))
        val speedOnly = gt(4, 1, 10, 20, 2)
        assertEquals(EffectParams(true, 10, 20, false, true), GtProtocol.parseEffect(speedOnly, speedOnly.size))
        val both = gt(4, 1, 10, 20, 3)
        assertEquals(EffectParams(true, 10, 20, true, true), GtProtocol.parseEffect(both, both.size))
    }

    @Test fun scaleDependsOnEffectGroup() {
        val g = GlobalEffectParams(1, scaleGradient = 30, scaleNoise = 90, speed = 140)
        assertEquals(30, g.scaleFor(0))
        assertEquals(30, g.scaleFor(10))
        assertEquals(90, g.scaleFor(11))
        assertEquals(90, g.scaleFor(21))
    }

    @Test fun withGlobalFollowsOnlyWhereNotOwn() {
        val g = GlobalEffectParams(1, 30, 90, 140)
        // без своих значений эффект идёт за общими (градиент 5, шум 15)
        val free = EffectParams(true, 1, 2)
        assertEquals(EffectParams(true, 30, 140), free.withGlobal(g, 5))
        assertEquals(EffectParams(true, 90, 140), free.withGlobal(g, 15))
        // свой масштаб остаётся, скорость общая
        val ownScale = EffectParams(false, 77, 2, ownScale = true)
        assertEquals(EffectParams(false, 77, 140, ownScale = true), ownScale.withGlobal(g, 15))
        // своя скорость остаётся, масштаб общий
        val ownSpeed = EffectParams(false, 1, 66, ownSpeed = true)
        assertEquals(EffectParams(false, 30, 66, ownSpeed = true), ownSpeed.withGlobal(g, 0))
        // оба своих — ничего не меняется
        val both = EffectParams(false, 77, 66, ownScale = true, ownSpeed = true)
        assertEquals(both, both.withGlobal(g, 3))
    }

    @Test fun factoryValues() {
        val g = GlobalEffectParams(1, 80, 120, 200)
        assertEquals(GlobalEffectParams(1, 50, 50, 150), g.factory())
        assertEquals(50, GlobalEffectParams.DEFAULT_SCALE)
        assertEquals(150, GlobalEffectParams.DEFAULT_SPEED)
        // свои значения эффекта после сброса общих остаются, свободные эффекты идут за заводскими
        val own = EffectParams(false, 77, 66, ownScale = true)
        assertEquals(EffectParams(false, 77, 150, ownScale = true), own.withGlobal(g.factory(), 3))
    }

    @Test fun resetBringsEffectBackToGlobal() {
        val g = GlobalEffectParams(1, 30, 90, 140)
        val own = EffectParams(true, 77, 66, ownScale = true, ownSpeed = true)
        val r = own.copy(ownScale = false, ownSpeed = false).withGlobal(g, 12)
        assertEquals(EffectParams(true, 90, 140, ownScale = false, ownSpeed = false), r)
        assertFalse(r.ownScale)
        assertTrue(r.favorite)
    }
}
