package com.betterdiscordlink.minecraft;

import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.Style;

/** Digits of 3 by 5 square cells for vanilla screens, with the default font. */
public final class BigDigits {
    private static final String[] SHAPES = {
            "### #.# #.# #.# ###", ".#. ##. .#. .#. ###", "### ..# ### #.. ###", "### ..# ### ..# ###",
            "#.# #.# ### ..# ..#", "### #.. ### ..# ###", "### #.. ### #.# ###", "### ..# ..# ..# ..#",
            "### #.# ### #.# ###", "### #.# ### ..# ###"};
    private static final int FIRST_COLOR = 0xFFD84A;
    private static final int LAST_COLOR = 0xFF9F2E;
    // Every format is set, so a bold or underlined template cannot change the cell widths.
    private static final Style PLAIN = Style.EMPTY.withBold(false).withItalic(false).withUnderlined(false)
            .withStrikethrough(false).withObfuscated(false);

    private BigDigits() {
    }

    /** A filled cell is a full block (9 px) and an empty one a space plus a bold space (4 + 5 px). */
    public static MutableComponent render(String digits) {
        MutableComponent out = Component.empty();
        int columns = digits.length() * 4 - 1;
        for (int row = 0; row < 5; row++) {
            if (row > 0) {
                out.append(Component.literal("\n").withStyle(PLAIN));
            }
            for (int column = 0; column < columns; column++) {
                int x = column % 4;
                if (x < 3 && SHAPES[digits.charAt(column / 4) - '0'].charAt(row * 4 + x) == '#') {
                    int color = StyledText.mix(FIRST_COLOR, LAST_COLOR, column / (float) columns);
                    out.append(Component.literal("\u2588").withStyle(PLAIN.withColor(color)));
                } else {
                    out.append(Component.literal(" ").withStyle(PLAIN));
                    out.append(Component.literal(" ").withStyle(PLAIN.withBold(true)));
                }
            }
        }
        return out;
    }
}
