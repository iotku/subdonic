package net.iotku.subdonic.web;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Web panel settings ({@code subdonic.web.*}).
 * @param accessRole name of the Discord role (case-insensitive) that grants panel access in a guild
 * @param allowGuildAdmins whether guild owners/administrators get access without holding the role
 */
@ConfigurationProperties("subdonic.web")
public record WebProperties(String accessRole, boolean allowGuildAdmins) {
    public WebProperties {
        if (accessRole == null || accessRole.isBlank()) accessRole = "bot";
    }
}
