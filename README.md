# Subdonic

Discord Bot for Subsonic compatible servers.

The bot is currently far from feature complete and considered experimental.

## Requirements

- Java 21
    - Gradle
- Discord Bot Token
  - "Message Content Intent" must be enabled in developer dev portal bot settings
- Subsonic Server (e.g. Navidrome, Airsonic)

## Running

Copy `.env-example` -> `.env` and fill with appropriate values for environment variables.

Then use `gradle run` to launch.

## Web panel

Browse to the bot's HTTP port (default `:8080`) and log in with Discord. Users can control the player in any server where
they hold a role named `bot` (configurable via `SUBDONIC_ACCESS_ROLE`) or are an administrator
(`SUBDONIC_ALLOW_GUILD_ADMINS=false` to disable). The Discord application owner can control every server.

Setup: in the Discord Developer Portal -> OAuth2, copy the client id/secret into `DISCORD_CLIENT_ID` /
`DISCORD_CLIENT_SECRET` and add the redirect `<public url>/login/oauth2/code/discord`. Serve it over HTTPS
behind a reverse proxy that sends `X-Forwarded-*` headers. State lives in a SQLite file (`SUBDONIC_DB_PATH`,
default `data/subdonic.db`; mounted at `./data` in docker compose).

## Roadmap

### Done
- Join voice channels (`!join` while in a voice channel)
- Play the first search result of a song (`!play some song name`)
- Show Search Results (`!search`)
- Pick Specific Song by Id 
  - (use `!play #` after using !search, where # is the number of the result)
- Playback Queue (e.g. add multiple songs)

## Later
- Web interface for managing playback and settings
- Admin controls
- Usage stats & logging

## Thanks / Acknowledgements

Subdonic uses the following libraries

- https://github.com/Discord4J/Discord4J
- https://github.com/calne-ca/subsonic-java-client
- https://github.com/spring-projects/spring-framework
