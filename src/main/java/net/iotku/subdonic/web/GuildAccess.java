package net.iotku.subdonic.web;

import java.util.List;

/** Decides which guilds a Discord user may access and control through the web panel. */
public interface GuildAccess {
    /** A guild the bot is in and the user may access. */
    record GuildInfo(String id, String name, String iconUrl, boolean connected) {}

    /** Live voice channel state for a user and the bot in a guild. */
    record VoiceStatus(boolean userInVoice, String userChannelName, boolean botConnected,
                       String botChannelName, boolean inSameChannel) {
        public static final VoiceStatus NONE = new VoiceStatus(false, null, false, null, false);
    }

    enum JoinResult { JOINED, NOT_IN_VOICE, FAILED }

    /** True for the person running the bot (the Discord application owner). */
    boolean isBotAdmin(long userId);

    /** True if the bot is in the guild and the user is a bot/guild admin or has the designated bot role. */
    boolean hasGuildAccess(long userId, long guildId);

    /**
     * True if the user is a bot admin, guild admin, or holds the designated bot role (can bulk-queue full albums/folders).
     * Non-privileged users, if granted web access in the future, are restricted to a small per-request cap.
     */
    default boolean isPrivileged(long userId, long guildId) {
        return isBotAdmin(userId) || hasGuildAccess(userId, guildId);
    }

    /** True if the bot has a live voice connection in the guild and the user is in that same voice channel. */
    boolean inSameVoiceChannel(long userId, long guildId);

    /** Live voice channel state of the user and the bot in the guild. */
    default VoiceStatus voiceStatus(long userId, long guildId) {
        return VoiceStatus.NONE;
    }

    /**
     * Join the bot to the user's current voice channel in the guild.
     * Caller must verify {@link #hasGuildAccess(long, long)} first.
     */
    default JoinResult joinUserVoiceChannel(long userId, long guildId) {
        return JoinResult.NOT_IN_VOICE;
    }

    List<GuildInfo> accessibleGuilds(long userId);
}
