package com.orewa.traktsimklsync.core.cloudbackup

import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.StringWriter

class JsonPagesTest {
    private fun join(vararg pages: String): Pair<String, Int> {
        val w = StringWriter()
        w.write("[")
        var n = 0
        for (p in pages) n = JsonPages.appendObjects(w, JSONArray(p), n)
        w.write("]")
        return Pair(w.toString(), n)
    }

    @Test
    fun pagesBecomeOneValidArrayInOrder() {
        val (text, n) = join("""[{"id":1},{"id":2}]""", """[{"id":3}]""")
        assertEquals(3, n)
        val arr = JSONArray(text)
        assertEquals(3, arr.length())
        assertEquals(1, arr.getJSONObject(0).getInt("id"))
        assertEquals(3, arr.getJSONObject(2).getInt("id"))
    }

    @Test
    fun emptyPagesAddNothingAndNoStrayComma() {
        val (text, n) = join("""[]""", """[{"id":7}]""", """[]""")
        assertEquals(1, n)
        assertEquals(1, JSONArray(text).length())
    }

    @Test
    fun noPagesGiveAnEmptyArray() {
        val (text, n) = join()
        assertEquals(0, n)
        assertEquals(0, JSONArray(text).length())
    }

    @Test
    fun itemsThatAreNotObjectsAreSkipped() {
        val (text, n) = join("""[{"a":1}, 5, "x", null, {"b":2}]""")
        assertEquals(2, n)
        assertEquals(2, JSONArray(text).length())
    }

    @Test
    fun textWithQuotesAndUnicodeSurvives() {
        val (text, _) = join("""[{"title":"Say \"hi\" \u00e9 \u65e5\u672c"}]""")
        assertEquals("Say \"hi\" \u00e9 \u65e5\u672c", JSONArray(text).getJSONObject(0).getString("title"))
    }
}
