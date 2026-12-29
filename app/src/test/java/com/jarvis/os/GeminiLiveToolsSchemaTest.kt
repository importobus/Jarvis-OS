package com.jarvis.os

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GeminiLiveToolsSchemaTest {

    @Test
    fun buildToolDeclarations_includesAllTwentyOneTools() {
        val decls = GeminiLiveClient.buildToolDeclarations()
        val names = mutableSetOf<String>()
        for (i in 0 until decls.length()) {
            names.add(decls.getJSONObject(i).getString("name"))
        }
        val requiredTools = listOf(
            "open_and_search",
            "search_on_screen",
            "tap_on_screen",
            "scroll_screen",
            "go_back_screen",
            "read_screen_now",
            "run_playbook",
            "get_daily_digest",
            "toggle_ai_cursor",
            "mark_inbox_read",
            "teach_or_correct_action",
            "start_visual_calibration",
            "toggle_dynamic_island",
            "set_system_alarm",
            "tap_screen_element",
            "set_silent_mode",
            "show_latest_notification_island",
            "open_voice_packs"
        )
        for (tool in requiredTools) {
            assertTrue("Missing Live tool: $tool", names.contains(tool))
        }
        assertEquals(26, decls.length())
    }

    @Test
    fun zeroArgTools_omitParametersKey() {
        val decls = GeminiLiveClient.buildToolDeclarations()
        val zeroArgTools = setOf(
            "go_back_screen",
            "read_screen_now",
            "list_pending_replies",
            "device_status",
            "get_daily_digest"
        )
        var checked = 0
        for (i in 0 until decls.length()) {
            val fn = decls.getJSONObject(i)
            val name = fn.getString("name")
            if (name in zeroArgTools) {
                assertFalse("0-arg tool $name must omit parameters key", fn.has("parameters"))
                checked++
            }
        }
        assertEquals(zeroArgTools.size, checked)
    }

    @Test
    fun openAndSearchTool_hasAppNameAndQueryStringProps() {
        val decls = GeminiLiveClient.buildToolDeclarations()
        var found = false
        for (i in 0 until decls.length()) {
            val fn = decls.getJSONObject(i)
            if (fn.getString("name") == "open_and_search") {
                val props = fn.getJSONObject("parameters").getJSONObject("properties")
                assertEquals("STRING", props.getJSONObject("app_name").getString("type"))
                assertEquals("STRING", props.getJSONObject("query").getString("type"))
                found = true
            }
        }
        assertTrue(found)
    }

    @Test
    fun setupJson_includesScreenControlAndAudioTranscriptionConfig() {
        val setup = GeminiLiveClient.buildSetupJson("models/gemini-live-1").getJSONObject("setup")
        val sysText = setup.getJSONObject("systemInstruction")
            .getJSONArray("parts")
            .getJSONObject(0)
            .getString("text")
        assertTrue(sysText.contains("open_and_search"))
        assertTrue(sysText.contains("tap_on_screen"))
        assertTrue(sysText.contains("read_screen_now"))

        val genCfg = setup.getJSONObject("generationConfig")
        val modalities = genCfg.getJSONArray("responseModalities")
        assertEquals(1, modalities.length())
        assertEquals("AUDIO", modalities.getString(0))
        assertTrue(setup.has("inputAudioTranscription"))
        assertTrue(setup.has("outputAudioTranscription"))
    }

    @Test
    fun selfLearningAndCalibrationTools_haveValidSchemas() {
        val decls = GeminiLiveClient.buildToolDeclarations()
        val byName = mutableMapOf<String, org.json.JSONObject>()
        for (i in 0 until decls.length()) {
            val fn = decls.getJSONObject(i)
            byName[fn.getString("name")] = fn
        }

        val teach = byName["teach_or_correct_action"]
        assertTrue("Missing teach_or_correct_action", teach != null)
        val teachProps = teach!!.getJSONObject("parameters").getJSONObject("properties")
        assertEquals("STRING", teachProps.getJSONObject("app_name").getString("type"))
        assertEquals("STRING", teachProps.getJSONObject("intent_name").getString("type"))
        assertEquals("STRING", teachProps.getJSONObject("wrong_target").getString("type"))
        assertEquals("STRING", teachProps.getJSONObject("correct_target").getString("type"))
        assertEquals("STRING", teachProps.getJSONObject("rule_note").getString("type"))

        val calib = byName["start_visual_calibration"]
        assertTrue("Missing start_visual_calibration", calib != null)
        val calibProps = calib!!.getJSONObject("parameters").getJSONObject("properties")
        assertEquals("STRING", calibProps.getJSONObject("mode").getString("type"))
        assertEquals("STRING", calibProps.getJSONObject("target_hint").getString("type"))

        val island = byName["toggle_dynamic_island"]
        assertTrue("Missing toggle_dynamic_island", island != null)
        val islandProps = island!!.getJSONObject("parameters").getJSONObject("properties")
        assertEquals("BOOLEAN", islandProps.getJSONObject("enabled").getString("type"))
    }
}
