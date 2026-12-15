<div align="center">

# Better Discord Link

**Server-side Discord chat bridge, account verification and role sync for NeoForge and Fabric.**

![Minecraft versions](https://img.shields.io/badge/minecraft-1.21%20--%201.21.11-62B47A)
![Loaders](https://img.shields.io/badge/loader-NeoForge%20%7C%20Fabric-F16436)
![Server-side](https://img.shields.io/badge/side-server--side-4FACFE)
[![License](https://img.shields.io/badge/license-MIT-lightgrey)](LICENSE)
[![Build](https://github.com/sennecools/Better-Discord-Link/actions/workflows/build.yml/badge.svg)](https://github.com/sennecools/Better-Discord-Link/actions/workflows/build.yml)

</div>

Connect your Minecraft server to Discord. Chat flows both ways, players link their Minecraft account to their Discord
account before they can join, and Discord roles can grant ranks or groups in game.

**Minecraft 1.21 to 1.21.11** · **NeoForge and Fabric** · **Java 21** · Server-only (no client install needed)

## Features

- **Two-way chat** between Minecraft and a Discord channel.
- **Account verification:** unlinked players get a short code when they try to join and finish linking on Discord.
- **Role sync:** map Discord roles to FTB Ranks ranks or LuckPerms groups.
- **Discord bans** keep a player out of the server.
- **Server events:** joins, leaves, deaths and advancements, plus start and stop messages.
- **Global chat:** share chat across several servers when you use a hub. Players can opt out.
- **Console relay** to a Discord channel, with secrets and IP addresses removed before anything leaves the server.

## Modes

Set `mode` in the config. The default is `disabled`, which does nothing.

| Mode | Use it when |
|---|---|
| `hub` | You run a hub service that owns the Discord bot for one or more servers. The server connects out to it over a WebSocket. |
| `discord` | You want the server to talk to Discord directly with its own bot. No extra service needed. |

## Commands

### In Minecraft

| Command | What it does |
|---|---|
| `/global toggle` (alias `/global`) | Turn global chat on or off for yourself |
| `/g <message>` | Send one message to global chat |
| `/verify` or `/verify info` | Show whether your account is linked, and how to link it |
| `/bdl status` | **Admin:** mode, connection, revision, linked accounts and global chat state |
| `/bdl reload` | **Admin:** reload the config and restart the connection |

Admin commands need operator level 2.

### In Discord

| Command | What it does |
|---|---|
| `/verify <code>` | Link your Discord account using the code shown in Minecraft |
| `/list` | List who is online |

## Installation & Configuration

1. Put the JAR for your loader and Minecraft version in `mods/`. Fabric also needs [Fabric API](https://modrinth.com/mod/fabric-api).
2. Start the server once to create `config/betterdiscordlink/config.json`.
3. Set `mode` and the matching fields below, then run `/bdl reload`.

If the config is invalid or the mod fails to start, the reason is written to the server log and players cannot join
until you fix it and run `/bdl reload` from the server console or restart the server.
Set `"mode": "disabled"` to turn off the mod's admission checks.

Better Discord Link is for dedicated servers. It does nothing in singleplayer or on LAN worlds.

| Field | Default | Used in | Meaning |
|---|---|---|---|
| `mode` | `disabled` | both | `disabled`, `hub` or `discord` |
| `displayName` | empty | both | Name for this server, up to 64 characters |
| `discordInvite` | empty | both | `https` invite link shown to players who need to verify |
| `verificationRequired` | `true` | both | Only linked players may join |
| `globalChat` | `true` | both | Allow global chat |
| `console` | `false` | both | Relay the server console |
| `roleMappings` | empty | both | Discord role ID to a list of ranks or groups |
| `serverId` | empty | hub | ID for this server (letters, digits, `_` or `-`, up to 64) |
| `hubUrl` | empty | hub | `ws://` or `wss://` URL of the hub |
| `hubToken` | empty | hub | Secret for this server |
| `botToken` | empty | discord | Discord bot token |
| `guildId` | empty | discord | Your Discord server ID |
| `channelId` | empty | discord | Chat channel ID |
| `webhookUrl` | empty | discord | Optional `https` webhook URL |
| `consoleChannelId` | empty | discord | Console channel ID, required when `console` is on |

### Hub mode

```json
{
  "mode": "hub",
  "serverId": "survival",
  "displayName": "Survival",
  "hubUrl": "wss://hub.example.com/mc-link/ws",
  "hubToken": "paste-the-secret-for-this-server",
  "discordInvite": "https://discord.gg/yourinvite"
}
```

The hub decides which Discord server and channels this Minecraft server belongs to, and it identifies the server by
its token. It must speak wire protocol version 1. Use a `wss://` URL, because the token is sent as a bearer token.

### Discord mode

```json
{
  "mode": "discord",
  "displayName": "Survival",
  "botToken": "paste-your-bot-token",
  "guildId": "123456789012345678",
  "channelId": "123456789012345678",
  "discordInvite": "https://discord.gg/yourinvite"
}
```

1. Create an application in the [Discord Developer Portal](https://discord.com/developers/applications) and add a bot.
2. Under **Bot**, turn on the **Server Members Intent** and the **Message Content Intent**.
3. Add the bot to your server and make sure it can see and post in the chat channel (and the console channel if you
   use it).
4. Turn on Discord developer mode to copy the server and channel IDs.

## Verification

With `verificationRequired` on, a player must be linked to a Discord account to join.
In Hub mode, either the server or the Hub can require verification. The server remembers
the Hub's last setting across restarts and requires verification until it learns that setting.

1. An unlinked player tries to join and is turned away with a short code.
2. They run `/verify <code>` in Discord.
3. They join again and are let in.

Codes are prepared ahead of time, so a join never waits on Discord. If no code is available right now, the player is
told verification is temporarily unavailable and can try again shortly. In game, `/verify` shows the invite link.

## Role Ownership

`roleMappings` ties a Discord role ID to one or more entries written as `ftbranks:<rank>` or `luckperms:<group>`:

```json
{
  "roleMappings": {
    "123456789012345678": ["luckperms:supporter"],
    "234567890123456789": ["ftbranks:moderator", "luckperms:staff"]
  }
}
```

- The mod records every grant it applies, and only revokes grants it recorded. Ranks and groups you assigned by hand
  are never removed.
- A mapped entry is granted while the player has the Discord role.
- When a player loses the role, is unlinked, or the mapping is removed from the config, the grant the mod applied is
  taken away.
- Failed changes are retried.

FTB Ranks, LuckPerms and [Better Leveling](https://github.com/sennecools/Better-Leveling) are optional. FTB Ranks and
LuckPerms also supply the rank shown with relayed chat, and Better Leveling supplies the level and star.

## Fail-Closed and Privacy

- **Fail-closed:** with verification required, nobody joins until the link data has loaded. The player is told
  verification is temporarily unavailable.
- **Startup and config failures** block admission until fixed. This covers a config that cannot be read or fails
  validation and a mode that fails to start. Setting `mode` to `disabled` yourself is the only way to turn the mod off,
  and then joins are allowed as in vanilla.
- **Plain denials:** kick messages are generic. A banned player sees only that they cannot join, and no ban reason,
  Discord name or role name is shown.
- **Minimal data:** chat, join and leave events, and player names and UUIDs leave the server. Console output is
  redacted on the server first: tokens, webhook URLs, configured secrets, IP addresses, six-digit codes and arguments
  of commands such as `/verify` are masked.
- **Secrets:** `hubToken`, `botToken` and `webhookUrl` are not printed in the config summary. Keep `config.json`
  readable only by the server user.
- **Global chat opt-outs** are saved on the server.

## Building

With Java 21, run Gradle through the lock wrapper so builds on a shared machine do not overlap:

```sh
flock "$HOME/.cache/better-mods-gradle.lock" nice -n 19 ./gradlew --no-parallel --max-workers=1 :1.21.1-neoforge:build
```

Replace `1.21.1-neoforge` with any `<version>-<loader>` target. Tests run as part of `build`, or on their own with
`:1.21.1-neoforge:test`. JARs end up in `versions/<target>/build/libs/`. Only the libraries that ship with Minecraft
are used, so nothing is bundled into the JAR.

To check test results and packaged JARs after a build, run `python3 scripts/verify_jars.py [target...]`.

## License

[MIT](LICENSE)
