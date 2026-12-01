package net.iotku.subdonic.web;

import java.util.List;

/** Decides which guilds a Discord user may control through the web panel. */
public interface GuildAccess {
    /** A guild the bot is in and the user may control. */
    record GuildInfo(String id, String name, String iconUrl, boolean connected) {}

    /** True for the person running the bot (the Discord application owner). */
    boolean isBotAdmin(long userId);

    boolean canControl(long userId, long guildId);

    List<GuildInfo> accessibleGuilds(long userId);
}
