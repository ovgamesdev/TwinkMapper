package app.twinkmapper.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class Tree3DTest {
    private val tree = Tree3D(listOf(Tree3D.Point(128, 0, 228, false), Tree3D.Point(228, 200, 128, true)))

    @Test fun encodeRoundTrip() {
        assertEquals(tree.points, Tree3D.decode(tree.encode())!!.points)
        assertNull(Tree3D.decode("1 2 300 0"))
        assertNull(Tree3D.decode(""))
    }

    @Test fun quarterTurnMovesFrontToSide() {
        assertEquals(100f, tree.project(0f, 0f)[0].depth, 0.01f)
        val turned = tree.project((Math.PI / 2).toFloat(), 0f)[0]
        assertEquals(-100f, turned.x, 0.01f)
        assertEquals(0f, turned.depth, 0.01f)
    }
}
