package net.iotku.subdonic.youtube;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * YouTube playback settings ({@code subdonic.youtube.*}). YouTube is only reachable from the web panel.
 * @param enabled           off by default
 * @param oauthRefreshToken optional refresh token for a (burner) Google account, if YouTube blocks anonymous playback
 * @param poToken           optional proof-of-origin token, used together with {@code visitorData}
 * @param visitorData       optional visitor data matching {@code poToken}
 * @param maxLengthMinutes  longest video that can be queued, in minutes; 0 means no limit
 */
@ConfigurationProperties("subdonic.youtube")
public record YoutubeProperties(boolean enabled, String oauthRefreshToken, String poToken, String visitorData,
                                int maxLengthMinutes) {
    public YoutubeProperties {
        if (maxLengthMinutes < 0) throw new IllegalArgumentException("subdonic.youtube.max-length-minutes must be >= 0");
        oauthRefreshToken = blankToNull(oauthRefreshToken);
        poToken = blankToNull(poToken);
        visitorData = blankToNull(visitorData);
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }
}
