package com.framework.mobile.network;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class MiniJsonTest {

    @Test
    void parsesAddOnStatus() {
        String json = "{\"inflight\": 1, \"idleMs\": 0, \"pending\": [{\"id\": \"a\", \"method\": \"POST\", "
                + "\"url\": \"https://api.ncba/transfer?x=\\\"1\\\"\", \"ageMs\": 1200}], \"longRunning\": [], "
                + "\"total\": 7, \"seq\": 12, \"ratio\": 0.5, \"ok\": true, \"none\": null}";
        Map<String, Object> m = MiniJson.object(json);
        NetworkStatus s = new NetworkStatus(m);
        assertEquals(1, s.inflight);
        assertEquals(7L, s.total);
        assertEquals("POST https://api.ncba/transfer?x=\"1\" (1200 ms)", s.pending.get(0));
        assertFalse(s.idle());
        assertEquals(0.5, m.get("ratio"));
        assertTrue(m.containsKey("none"));
    }

    @Test
    void parsesEvents() {
        String json = "{\"events\": [{\"id\": \"a\", \"method\": \"GET\", \"url\": \"u\", \"host\": \"h\", \"start\": 1,"
                + " \"seq\": 3, \"type\": \"loadingFinished\", \"ts\": 99, \"status\": 200, \"durationMs\": 812}], \"next\": 3}";
        @SuppressWarnings("unchecked")
        List<Object> ev = (List<Object>) MiniJson.object(json).get("events");
        @SuppressWarnings("unchecked")
        NetworkEvent e = new NetworkEvent((Map<String, Object>) ev.get(0));
        assertEquals(NetworkEvent.Type.LOADING_FINISHED, e.type);
        assertEquals(200, e.status);
        assertEquals(812L, e.durationMs);
    }

    @Test
    void writesStateForTheDashboard() {
        Map<String, Object> state = new java.util.LinkedHashMap<>();
        state.put("loaderVisible", true);
        state.put("loaderReason", "xpath //*[@id='x'] -> \"spinner\"\n");
        state.put("stable", null);
        String json = MiniJson.write(state);
        Map<String, Object> back = MiniJson.object(json);
        assertEquals(Boolean.TRUE, back.get("loaderVisible"));
        assertEquals("xpath //*[@id='x'] -> \"spinner\"\n", back.get("loaderReason"));
        assertTrue(back.containsKey("stable"));
    }

    @Test
    void rejectsBrokenJson() {
        assertThrows(IllegalArgumentException.class, () -> MiniJson.parse("{\"a\": }"));
    }
}
