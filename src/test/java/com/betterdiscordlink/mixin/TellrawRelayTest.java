package com.betterdiscordlink.mixin;

import static com.mojang.brigadier.builder.LiteralArgumentBuilder.literal;
import static com.mojang.brigadier.builder.RequiredArgumentBuilder.argument;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.StringReader;
import com.mojang.brigadier.arguments.ArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class TellrawRelayTest {
    private static final ArgumentType<String> SELECTOR = reader -> {
        int start = reader.getCursor();
        while (reader.canRead() && reader.peek() != ' ') {
            reader.skip();
        }
        return reader.getString().substring(start, reader.getCursor());
    };

    private final List<Boolean> seen = new ArrayList<>();
    private final CommandDispatcher<Object> dispatcher = new CommandDispatcher<>();

    TellrawRelayTest() {
        dispatcher.register(literal("tellraw")
                .then(argument(TellrawRelay.TARGETS, SELECTOR)
                        .then(argument(TellrawRelay.MESSAGE, StringArgumentType.greedyString())
                                .executes(this::record))));
        dispatcher.register(literal("execute").then(literal("run").redirect(dispatcher.getRoot())));
    }

    private int record(CommandContext<Object> context) {
        seen.add(TellrawRelay.targetsAllPlayers(context));
        return 1;
    }

    private boolean run(String command) throws CommandSyntaxException {
        seen.clear();
        dispatcher.execute(command, new Object());
        assertEquals(1, seen.size());
        return seen.get(0);
    }

    @Test
    void unqualifiedAllPlayersIsPublic() throws CommandSyntaxException {
        assertTrue(run("tellraw @a {\"text\":\"Restart in 5 minutes\"}"));
    }

    @Test
    void allPlayersThroughExecuteIsPublic() throws CommandSyntaxException {
        assertTrue(run("execute run tellraw @a \"hello\""));
    }

    @Test
    void qualifiedOrTargetedSelectorsAreNotPublic() throws CommandSyntaxException {
        assertFalse(run("tellraw @a[tag=staff] \"secret\""));
        assertFalse(run("tellraw @a[] \"secret\""));
        assertFalse(run("tellraw @p \"secret\""));
        assertFalse(run("tellraw @s \"secret\""));
        assertFalse(run("tellraw Steve \"secret\""));
        assertFalse(run("tellraw @e[type=player] \"secret\""));
        assertFalse(run("execute run tellraw @r \"secret\""));
    }

    @Test
    void contextWithoutTargetsIsNotPublic() throws CommandSyntaxException {
        CommandDispatcher<Object> other = new CommandDispatcher<>();
        List<Boolean> result = new ArrayList<>();
        other.register(literal("say").then(argument("message", StringArgumentType.greedyString()).executes(context -> {
            result.add(TellrawRelay.targetsAllPlayers(context));
            return 1;
        })));
        other.execute(new StringReader("say @a"), new Object());
        assertEquals(List.of(false), result);
    }
}
