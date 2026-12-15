package com.betterdiscordlink.transport.hub;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

class EnvelopeTest {
    private static final String VALID = """
            {"v":1,"type":"chat.discord","id":"e1","origin":"hub","session":"s1","seq":3,"ts":1797330000123,
             "data":{"text":"hi"}}""";

    private static Envelope.ProtocolException reject(String text) {
        return assertThrows(Envelope.ProtocolException.class, () -> Envelope.parse(text));
    }

    private static String with(String field, String json) {
        JsonObject root = JsonParser.parseString(VALID).getAsJsonObject();
        if (json == null) {
            root.remove(field);
        } else {
            root.add(field, JsonParser.parseString(json));
        }
        return root.toString();
    }

    @Test
    void parsesAndRoundTrips() throws Exception {
        Envelope envelope = Envelope.parse(VALID);
        assertEquals("chat.discord", envelope.type());
        assertEquals("e1", envelope.id());
        assertEquals("s1", envelope.session());
        assertEquals(3, envelope.seq());
        assertEquals("hi", envelope.data().get("text").getAsString());
        assertEquals(envelope, Envelope.parse(envelope.toJson()));
    }

    @Test
    void serializesNullFieldsAsTheContractRequires() throws Exception {
        JsonObject data = new JsonObject();
        data.addProperty("refId", "x");
        data.addProperty("ok", true);
        data.add("error", com.google.gson.JsonNull.INSTANCE);
        String json = new Envelope(1, "ack", "a1", "atm10", "s1", 2, 5, data).toJson();
        assertEquals(true, JsonParser.parseString(json).getAsJsonObject().getAsJsonObject("data").has("error"));
    }

    @Test
    void rejectsUnsupportedVersionWithRefId() {
        Envelope.ProtocolException error = reject(with("v", "2"));
        assertEquals("UNSUPPORTED_VERSION", error.code());
        assertEquals("e1", error.refId());
    }

    @Test
    void rejectsMalformedAndLenientJson() {
        assertEquals("INVALID_ENVELOPE", reject("{not json").code());
        assertEquals("INVALID_ENVELOPE", reject("{'v':1}").code());
        assertEquals("INVALID_ENVELOPE", reject(VALID + " {}").code());
        assertEquals("INVALID_ENVELOPE", reject("[]").code());
        assertNull(reject("[]").refId());
    }

    @Test
    void rejectsWrongFieldTypes() {
        assertEquals("INVALID_ENVELOPE", reject(with("v", "\"1\"")).code());
        assertEquals("INVALID_ENVELOPE", reject(with("seq", "1.5")).code());
        assertEquals("INVALID_ENVELOPE", reject(with("seq", "0")).code());
        assertEquals("INVALID_ENVELOPE", reject(with("ts", "-1")).code());
        assertEquals("INVALID_ENVELOPE", reject(with("id", "\"\"")).code());
        assertEquals("INVALID_ENVELOPE", reject(with("type", null)).code());
        assertEquals("INVALID_ENVELOPE", reject(with("session", "null")).code());
        assertEquals("INVALID_ENVELOPE", reject(with("data", "[]")).code());
        assertEquals("INVALID_ENVELOPE", reject(with("origin", "7")).code());
    }

    @Test
    void rejectsOversizedFrames() {
        String big = with("data", "{\"text\":\"" + "é".repeat(Envelope.MAX_FRAME_BYTES / 2) + "\"}");
        assertEquals("FRAME_TOO_LARGE", reject(big).code());
    }
}
