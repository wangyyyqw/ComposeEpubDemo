package dev.composeepub.demo.position

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PointCfiComparisonTest {
    @Test
    fun `按数值比较包路径节点和字符偏移而非字符串`() {
        assertTrue(comparePointCfis("epubcfi(/6/2!/4/2/1:2)", "epubcfi(/6/2!/4/2/1:10)")!! < 0)
        assertTrue(comparePointCfis("epubcfi(/6/2!/4/2/1:10)", "epubcfi(/6/2!/4/10/1:2)")!! < 0)
        assertTrue(comparePointCfis("epubcfi(/6/2!/4/10/1:2)", "epubcfi(/6/10!/4/2/1:0)")!! < 0)
        assertTrue(comparePointCfis("epubcfi(/6/2!/4/2)", "epubcfi(/6/2!/4/2/1:0)")!! < 0)
    }

    @Test
    fun `转义断言不参与数值排序且图片元素点有效`() {
        val text = "epubcfi(/6/2[chapter^,one]!/4/2[a^]b!/1]/1:2)"
        assertEquals(0, comparePointCfis(text, "epubcfi(/6/2!/4/2/1:2)"))
        assertEquals(0, comparePointCfis("epubcfi(/6/2!/4/2/2[image])", "epubcfi(/6/2!/4/2/2)"))
        assertEquals(0, comparePointCfis("epubcfi(/6/2!/4/2/1)", "epubcfi(/6/2!/4/2/1:0)"))
    }

    @Test
    fun `坏点范围和不能成立的路径形状返回空且不影响另一参数校验`() {
        val valid = "epubcfi(/6/2!/4/2/1:2)"
        val invalid = listOf(
            "", "epubcfi(/6/2!/4/2/1:-1)", "epubcfi(/6/2!/4/2/1:+1)",
            "epubcfi(/6/2!/4/2/1:2147483648)", "epubcfi(/6/2!/4/2/1:1.5)",
            "epubcfi(/6/2!/4/2,/1:0,/1:2)", "epubcfi(/6/2!/4/2/2:1)",
            "epubcfi(/6/2!/4/1/2)", "epubcfi(/6/1!/4/2)", "epubcfi(/6/0!/4/2)",
            "epubcfi(/6/2!/4/2/1[text]:0)", "epubcfi(/6/2!/4/2[broken)/1:0)",
        )
        for (cfi in invalid) {
            assertNull(comparePointCfis(cfi, valid), cfi)
            assertNull(comparePointCfis(valid, cfi), cfi)
        }
    }
}
