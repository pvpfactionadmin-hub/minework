package com.stevequest.pvpfaction.core.text;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;

public final class MessageUtil {
    private static final MiniMessage MM = MiniMessage.miniMessage();

    private MessageUtil() {}

    public static Component mm(String input) {
        return MM.deserialize(input);
    }
}
