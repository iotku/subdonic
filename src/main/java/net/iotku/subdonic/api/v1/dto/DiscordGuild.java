package net.iotku.subdonic.api.v1.dto;

import discord4j.core.object.entity.Guild;

/**
 * @param id the guild's snowflake as a String, since snowflakes exceed JavaScript's safe integer range (2^53)
 */
public record DiscordGuild(String id, String name, int memberCount) {
    public static DiscordGuild fromNativeGuild(Guild guild) {
        return new DiscordGuild(
                guild.getId().asString(),
                guild.getName(),
                guild.getMemberCount()
        );
    }
}
