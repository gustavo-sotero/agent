package com.past9.phoneaos

import com.past9.phoneaos.data.ChatItem
import com.past9.phoneaos.ui.screens.homePreviewItem
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class HomePreviewQuietTest {
    @Test fun quietRoutineRowsStayOutOfTheHomePreview() {
        val loud = ChatItem(id = 1, kind = "agent", text = "Visible answer", meta = JSONObject().put("routine", "mail").toString())
        val quiet = ChatItem(id = 2, kind = "agent", text = "[[no-update]]", meta = JSONObject().put("routine", "mail").put("quiet", true).toString())
        assertEquals(loud.id, homePreviewItem(listOf(loud, quiet))?.id)
        assertNull(homePreviewItem(listOf(quiet)))
        val voice = ChatItem(id = 3, kind = "voice", text = "Spoken answer", meta = "{}")
        assertEquals(voice.id, homePreviewItem(listOf(loud, quiet, voice))?.id)
    }
}
