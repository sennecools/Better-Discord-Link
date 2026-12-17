package com.betterdiscordlink.minecraft;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.util.ArrayList;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;

class WebsiteChatTest {
    @Test
    void publishesDiscordIdentityRoleReplyAndAttachmentsToLiveSubscriptions() throws Exception {
        JsonObject data = JsonParser.parseString("""
                {"messageId":"1234567890123456789","author":"Ally","discordId":"2001","roleName":"Builder","roleColor":"#ab12cd",
                 "text":"Here is the screenshot","attachments":["build.png"],
                 "replyToAuthor":"Steve","replyToText":"How is it going?","replyToId":"1001"}
                """).getAsJsonObject();
        var received = new ArrayList<String>();
        try (AutoCloseable ignored = WebsiteChat.subscribe(received::add)) {
            WebsiteChat.publishDiscord(data, "survival");
        }
        WebsiteChat.publishDiscord(data, "survival");
        assertEquals(1, received.size());
        JsonObject message = JsonParser.parseString(received.getFirst()).getAsJsonObject();
        assertEquals("1234567890123456789", message.get("id").getAsString());
        assertEquals("discord", message.get("source").getAsString());
        assertEquals("Ally", message.get("name").getAsString());
        assertEquals("2001", message.get("authorId").getAsString());
        assertEquals("Builder", message.get("roleName").getAsString());
        assertEquals("#AB12CD", message.get("color").getAsString());
        assertEquals("Here is the screenshot [build.png]", message.get("text").getAsString());
        JsonObject reply = message.getAsJsonObject("reply");
        assertEquals("survival", reply.get("serverId").getAsString());
        assertEquals("1001", reply.get("id").getAsString());
        assertEquals("Steve", reply.get("name").getAsString());
        assertEquals("How is it going?", reply.get("text").getAsString());
    }

    @Test
    void plainDiscordMessageHasNoInventedRoleOrReply() {
        JsonObject data = JsonParser.parseString("""
                {"author":"Ally","discordId":"2001","text":"Hello","roleColor":"red"}
                """).getAsJsonObject();
        JsonObject message = WebsiteChat.discordEvent(data, "survival");
        assertEquals("Hello", message.get("text").getAsString());
        assertFalse(message.has("roleName"));
        assertFalse(message.has("color"));
        assertFalse(message.has("reply"));
    }

    @Test
    void parsesOnlyRecognizedContextAtUnicodeCodePointLimits() {
        JsonObject input = JsonParser.parseString("""
                {"minecraftUuid":"0a70a527-8ab3-4378-baf7-cf3500501be4","rank":"%s","extra":"ignored",
                 "reply":{"id":"1234567890123456789","discordMessageId":"1234567890123456789",
                          "name":"%s","text":"%s","extra":"ignored"}}
                """.formatted("🛠".repeat(64), "🛠".repeat(80), "🛠".repeat(512))).getAsJsonObject();
        JsonObject expected = input.deepCopy();
        expected.remove("extra");
        expected.getAsJsonObject("reply").remove("extra");
        assertEquals(expected, WebsiteChat.context(input.toString()));

        JsonObject reply = input.getAsJsonObject("reply");
        reply.addProperty("name", "🛠".repeat(81));
        assertFalse(WebsiteChat.context(input.toString()).has("reply"));
        reply.addProperty("name", "Name");
        reply.addProperty("text", "🛠".repeat(513));
        assertFalse(WebsiteChat.context(input.toString()).has("reply"));
        input.addProperty("rank", "🛠".repeat(65));
        assertFalse(WebsiteChat.context(input.toString()).has("rank"));
    }

    @Test
    void dropsInvalidContextFieldsWithoutDiscardingValidOnes() {
        JsonObject validReply = WebsiteChat.context("""
                {"minecraftUuid":"bad","rank":"Builder\u007f","reply":{"name":"Ally","text":"Hello","id":123,
                 "discordMessageId":"not-decimal"}}
                """);
        assertEquals(JsonParser.parseString("""
                {"reply":{"name":"Ally","text":"Hello"}}
                """), validReply);
        assertNull(WebsiteChat.context("{\"reply\":{\"name\":\"Ally\"}}"));
        assertNull(WebsiteChat.context("{\"reply\":{\"name\":\"Ally\",\"text\":\"\\u0000\"}}"));
        assertNull(WebsiteChat.context("{rank:'Builder'}"));
        assertNull(WebsiteChat.context("[]"));
    }
}
