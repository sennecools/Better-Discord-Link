package com.betterdiscordlink.core;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RankTextTest {
    @Test
    void stripsLegacyAndHexCodes() {
        assertEquals("[Owner]", RankText.plain("&c[Owner]"));
        assertEquals("[Owner]", RankText.plain("§c§l[Owner]"));
        assertEquals("[Owner]", RankText.plain("&#ff8800[Owner]"));
        assertEquals("[Owner]", RankText.plain("§x§f§f§8§8§0§0[Owner]"));
        assertEquals("", RankText.plain(null));
    }

    @Test
    void labelNeverDoubleWrapsBrackets() {
        assertEquals("[Owner]", RankText.label("&c[Owner]"));
        assertEquals("[Owner]", RankText.label("Owner"));
        assertEquals("[Owner]", RankText.label("&cOwner"));
        assertEquals("", RankText.label("&c"));
        assertTrue(RankText.bracketed("[Owner]"));
        assertFalse(RankText.bracketed("Owner"));
    }

    @Test
    void displayNameDropsTheRankPrefixOnly() {
        assertEquals("senne1009", RankText.withoutRank("[Owner] senne1009", "&c[Owner]"));
        assertEquals("senne1009", RankText.withoutRank("[Owner] senne1009", "Owner"));
        assertEquals("senne1009", RankText.withoutRank("&c[Owner] senne1009", "&c[Owner]"));
        assertEquals("senne1009", RankText.withoutRank("[Owner] [Owner] senne1009", "&c[Owner]"));
        assertEquals("senne1009", RankText.withoutRank("senne1009", "&c[Owner]"));
        assertEquals("[Owner]x", RankText.withoutRank("[Owner]x", "&c[Owner]"));
        assertEquals("[Owner] senne1009", RankText.withoutRank("[Owner] senne1009", ""));
    }
}
