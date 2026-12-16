package com.chatnotebook.app.reminder

import android.content.Context
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26])
@Suppress("DEPRECATION")
class XiaomiSuperIslandParamsTest {
    private lateinit var context: Context
    private val content = XiaomiIslandContent(frontTitle = "14:30", title = "旅行", content = "下午交周报")

    @Before fun setup() {
        context = RuntimeEnvironment.getApplication()
    }

    private fun paramV2(content: XiaomiIslandContent = this.content, ongoing: Boolean): JsonObject =
        Json.parseToJsonElement(XiaomiSuperIslandParams.build(content, ongoing))
            .jsonObject
            .getValue("param_v2")
            .jsonObject

    private fun JsonObject.textInfo(): JsonObject =
        getValue("bigIslandArea").jsonObject
            .getValue("imageTextInfoLeft").jsonObject
            .getValue("textInfo").jsonObject

    @Test fun ongoingParamsStayCollapsedUpdatableAndLongLived() {
        val v2 = paramV2(ongoing = true)

        assertFalse(v2.getValue("islandFirstFloat").jsonPrimitive.boolean)
        assertFalse(v2.getValue("enableFloat").jsonPrimitive.boolean)
        assertTrue(v2.getValue("updatable").jsonPrimitive.boolean)
        val island = v2.getValue("param_island").jsonObject
        assertFalse(island.getValue("dismissIsland").jsonPrimitive.boolean)
        assertEquals(
            XiaomiSuperIslandParams.ONGOING_TIMEOUT_MS,
            island.getValue("islandTimeout").jsonPrimitive.long,
        )
    }

    @Test fun dueParamsExpandOnceWithoutTimeout() {
        val v2 = paramV2(ongoing = false)

        assertTrue(v2.getValue("islandFirstFloat").jsonPrimitive.boolean)
        assertTrue(v2.getValue("enableFloat").jsonPrimitive.boolean)
        assertFalse(v2.getValue("updatable").jsonPrimitive.boolean)
        assertFalse(v2.getValue("param_island").jsonObject.getValue("dismissIsland").jsonPrimitive.boolean)
        // 到点提醒不设超时，交给系统按自身节奏收起。
        assertFalse(v2.getValue("param_island").jsonObject.containsKey("islandTimeout"))
    }

    @Test fun textInfoCarriesTimeSessionAndContent() {
        val v2 = paramV2(ongoing = true)
        val textInfo = v2.textInfo()

        assertEquals("14:30", textInfo.getValue("frontTitle").jsonPrimitive.content)
        assertEquals("旅行", textInfo.getValue("title").jsonPrimitive.content)
        assertEquals("下午交周报", textInfo.getValue("content").jsonPrimitive.content)
        assertEquals("旅行", v2.getValue("baseInfo").jsonObject.getValue("title").jsonPrimitive.content)
        assertEquals("下午交周报", v2.getValue("baseInfo").jsonObject.getValue("content").jsonPrimitive.content)
    }

    @Test fun quotesNewlinesChineseAndEmojiSurviveRoundTrip() {
        val tricky = XiaomiIslandContent(
            frontTitle = "明日 00:01",
            title = "他说：\"别忘了带伞\"",
            content = "第一行\n第二行\t📌",
        )

        val textInfo = paramV2(tricky, ongoing = false).textInfo()

        assertEquals(tricky.frontTitle, textInfo.getValue("frontTitle").jsonPrimitive.content)
        assertEquals(tricky.title, textInfo.getValue("title").jsonPrimitive.content)
        assertEquals(tricky.content, textInfo.getValue("content").jsonPrimitive.content)
    }

    @Test fun extrasCarryParamJsonAndIcon() {
        val extras = XiaomiSuperIslandParams.extras(context, content, ongoing = true)

        val param = extras.getString(XiaomiSuperIslandParams.EXTRA_PARAM)
        assertNotNull(param)
        assertTrue(Json.parseToJsonElement(param!!).jsonObject.containsKey("param_v2"))
        val pics = extras.getBundle(XiaomiSuperIslandParams.EXTRA_PICS)
        assertNotNull(pics)
        assertTrue(pics!!.containsKey(XiaomiSuperIslandParams.PIC_KEY))
        assertNotNull(pics.getParcelable(XiaomiSuperIslandParams.PIC_KEY))
    }
}
