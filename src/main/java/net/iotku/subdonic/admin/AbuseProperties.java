package net.iotku.subdonic.admin;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Abuse limits ({@code subdonic.abuse.*}); values {@code <= 0} fall back to the defaults.
 * @param actionsPerMinute web panel actions (pause, skip, queue edits, ...) per user
 * @param searchesPerMinute web panel searches per user
 * @param chatCommandsPerMinute chat commands per user
 * @param maxQueue most tracks allowed in one guild's queue
 * @param retentionDays how long usage events are kept
 */
@ConfigurationProperties("subdonic.abuse")
public record AbuseProperties(int actionsPerMinute, int searchesPerMinute, int chatCommandsPerMinute,
                              int maxQueue, int retentionDays) {
    public AbuseProperties {
        if (actionsPerMinute <= 0) actionsPerMinute = 60;
        if (searchesPerMinute <= 0) searchesPerMinute = 12;
        if (chatCommandsPerMinute <= 0) chatCommandsPerMinute = 20;
        if (maxQueue <= 0) maxQueue = 200;
        if (retentionDays <= 0) retentionDays = 90;
    }
}
