package dev.composeepub.demo.layout

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class FloatOccupancyTest {
    @Test
    fun `左右浮动只在纵向区间内收窄对应侧`() {
        val occupancy = FloatOccupancy()
        occupancy.add(FloatBand(0f, 0f, 40f, 60f, FloatSide.Left))
        occupancy.add(FloatBand(160f, 20f, 200f, 80f, FloatSide.Right))
        assertEquals(40f, occupancy.leftWidthAt(0f, 10f, 0f), .01f)
        assertEquals(40f, occupancy.leftWidthAt(59f, 61f, 0f), .01f)
        assertEquals(0f, occupancy.rightWidthAt(0f, 19f, 200f), .01f)
        assertEquals(40f, occupancy.rightWidthAt(30f, 40f, 200f), .01f)
        assertEquals(0f, occupancy.leftWidthAt(61f, 90f, 0f), .01f)
    }

    @Test
    fun `并排两个浮动按剩余宽计算并保持边距`() {
        val occupancy = FloatOccupancy()
        occupancy.add(FloatBand(0f, 0f, 40f, 80f, FloatSide.Left))
        val right = occupancy.place(0f, 30f, 60f, FloatSide.Right, 0f, 200f)
        assertEquals(170f, right.left, .01f)
        assertEquals(0f, right.top, .01f)
        val below = occupancy.place(0f, 180f, 20f, FloatSide.Left, 0f, 200f)
        assertEquals(80f, below.top, .01f)
    }

    @Test
    fun `浮动顶与底都作为候选位置避免纵向重叠`() {
        val occupancy = FloatOccupancy()
        occupancy.add(FloatBand(0f, 30f, 40f, 70f, FloatSide.Left))
        val placed = occupancy.place(0f, 180f, 50f, FloatSide.Left, 0f, 200f)
        assertEquals(70f, placed.top, .01f)
        assertEquals(0f, placed.left, .01f)
    }

    @Test
    fun `maxBottom 与 clear 移除只影响指定侧`() {
        val occupancy = FloatOccupancy()
        occupancy.add(FloatBand(0f, 0f, 40f, 50f, FloatSide.Left))
        occupancy.add(FloatBand(150f, 0f, 200f, 90f, FloatSide.Right))
        assertEquals(50f, occupancy.maxBottom(FloatSide.Left), .01f)
        assertEquals(90f, occupancy.maxBottom(FloatSide.Right), .01f)
        occupancy.removeSatisfiedBelow(50f, FloatSide.Left)
        assertTrue(occupancy.leftWidthAt(0f, 40f, 0f) == 0f)
        assertEquals(50f, occupancy.rightWidthAt(0f, 40f, 200f), .01f)
    }

    @Test
    fun `超宽浮动回退到同侧已有底边`() {
        val occupancy = FloatOccupancy()
        occupancy.add(FloatBand(0f, 0f, 40f, 30f, FloatSide.Left))
        val placed = occupancy.place(0f, 260f, 20f, FloatSide.Left, 0f, 200f)
        assertEquals(0f, placed.left, .01f)
        assertEquals(30f, placed.top, .01f)
    }
}
