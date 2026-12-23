<!-- github-only -->
<div align="center">

# Better Discord Link

**Discord chat bridge, account verification and role sync for NeoForge and Fabric servers.**

[![Minecraft versions](https://img.shields.io/badge/minecraft-1.21%20--%201.21.11-62B47A)](https://github.com/sennecools/Better-Discord-Link)
[![Loaders](https://img.shields.io/badge/loader-NeoForge%20%7C%20Fabric-F16436)](https://github.com/sennecools/Better-Discord-Link)
![Side](https://img.shields.io/badge/side-server--side-4FACFE)
[![License](https://img.shields.io/badge/license-MIT-lightgrey)](LICENSE)
[![Build](https://github.com/sennecools/Better-Discord-Link/actions/workflows/build.yml/badge.svg)](https://github.com/sennecools/Better-Discord-Link/actions/workflows/build.yml)

</div>

<!-- /github-only -->
Better Discord Link connects your Minecraft server to Discord. Chat goes both ways, players link their Minecraft account
to their Discord account before they can join, and Discord roles can grant ranks or groups in game.

**Minecraft 1.21 to 1.21.11** · **NeoForge and Fabric** · **Java 21** · Server-side, no client install needed

## Features

- **Two-way chat** between Minecraft and a Discord channel.
- **Account verification:** unlinked players get a short code when they try to join and finish linking on Discord.
- **Your own messages:** style the verification screen and the join and leave messages with colours and gradients.
- **Role sync:** map Discord roles to FTB Ranks ranks or LuckPerms groups.
- **Discord bans** keep a player out of the server.
- **Role gates:** require a Discord role to join, or keep players with certain roles out.
- **Server events:** joins, leaves, deaths and advancements, plus start and stop messages.
- **Global chat** across several servers when you use a hub. Players can opt out.
- **Console relay** to a Discord channel, with secrets and IP addresses removed before anything leaves the server.
- **Hidden players:** vanished players never show up in Discord events or the online list.
- **Remote commands** from the hub, limited to an allowlist and off by default.

## Screenshots

![Two servers, StoneBlock 4 on top and All of Create below, sharing chat with each other and with Discord](docs/screenshots/cross-server-chat.png)

![A Discord reply shown as a quoted header, followed by a clickable link from Discord](docs/screenshots/discord-reply-links.png)

## Modes

Set `mode` in the config. The default is `disabled`, which does nothing.

| Mode | Use it when |
|---|---|
| `hub` | A hub service owns the Discord bot for one or more servers. The server connects out to it over a WebSocket. |
| `discord` | The server talks to Discord directly with its own bot. No extra service needed. |

## Commands

**In Minecraft**

| Command | What it does |
|---|---|
| `/global toggle` (alias `/global`) | Turn global chat on or off for yourself |
| `/g <message>` | Send one message to global chat |
| `/verify` or `/verify info` | Show whether your account is linked, and how to link it |
| `/discord` | Show the Discord invite as a clickable link |
| `/bdl status` | **Admin:** mode, connection, revision, linked accounts and global chat state |
| `/bdl reload` | **Admin:** reload the config and restart the connection |

Admin commands need operator level 2.

**In Discord**

| Command | What it does |
|---|---|
| `/verify <code>` | Link your Discord account using the code shown in Minecraft |
| `/list` | List who is online |
| `/online` | List who is online, with TPS and MSPT |
| `/staff-verify <minecraft> <user>` | **Staff:** link a Minecraft account to a Discord member without a code |
| `/staff-unverify [minecraft] [user]` | **Staff:** remove a link by Minecraft name or Discord member |

The Discord commands above are for `discord` mode; in `hub` mode the hub provides its own. Staff means a role listed in
`staffRoleIds`, or the Manage Server or Administrator permission. `/staff-verify` looks the name up with Mojang to get the
UUID.

## Installation

1. Put the JAR for your loader and Minecraft version in `mods/`. Fabric also needs [Fabric API](https://modrinth.com/mod/fabric-api).
2. Start the server once to create `config/betterdiscordlink/config.json`.
3. Set `mode` and the fields below, then run `/bdl reload`.

If the config is invalid or the mod fails to start, the reason goes to the server log and players cannot join until you
fix it and run `/bdl reload` from the server console, or restart. To turn the admission checks off, set
`"mode": "disabled"`.

Better Discord Link is for dedicated servers. It does nothing in singleplayer or on LAN worlds.

| Field | Default | Mode | Meaning |
|---|---|---|---|
| `mode` | `disabled` | both | `disabled`, `hub` or `discord` |
| `displayName` | empty | both | Name for this server, up to 64 characters |
| `discordInvite` | empty | both | `https` invite link shown to players who need to verify |
| `verificationRequired` | `true` | both | Only linked players may join |
| `verificationMessage` | styled text | both | Screen an unlinked player sees, see [Messages](#messages) |
| `joinLeaveMessages` | on | both | Join and leave messages, see [Messages](#messages) |
| `globalChat` | `true` | both | Allow global chat |
| `console` | `false` | both | Relay the server console |
| `roleMappings` | empty | both | Discord role ID to a list of ranks or groups |
| `requiredRoleIds` | empty | both | Discord role IDs; a player needs at least one of them to join |
| `deniedRoleIds` | empty | both | Discord role IDs; a player with any of them cannot join |
| `hiddenPlayers` | empty | both | Player UUIDs that are always hidden from Discord |
| `remoteCommands` | off | hub | `enabled` and `allowedPrefixes`, see [Remote Commands](#remote-commands) |
| `serverId` | empty | hub | ID for this server (letters, digits, `_` or `-`, up to 64) |
| `hubUrl` | empty | hub | `ws://` or `wss://` URL of the hub |
| `hubToken` | empty | hub | Secret for this server |
| `botToken` | empty | discord | Discord bot token |
| `guildId` | empty | discord | Your Discord server ID |
| `channelId` | empty | discord | Chat channel ID |
| `webhookUrl` | empty | discord | Optional `https` webhook URL |
| `consoleChannelId` | empty | discord | Console channel ID, required when `console` is on |
| `verifiedRoleId` | empty | discord | Role given on link and taken away on unlink |
| `staffRoleIds` | empty | discord | Role IDs allowed to use the staff commands |
| `avatarStyle` | `3d` | discord | Webhook avatar: `3d` for a rendered head, `2d` for a flat face |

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

The hub decides which Discord server and channels this Minecraft server belongs to, and identifies the server by its
token. It must speak wire protocol version 1. Use a `wss://` URL, because the token is sent as a bearer token.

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
3. Add the bot to your server and make sure it can see and post in the chat channel, and the console channel if you use one.
4. Turn on Discord developer mode to copy the server and channel IDs.

## Verification

With `verificationRequired` on, a player must be linked to a Discord account to join. In hub mode, either the server or
the hub can require verification. The server remembers the hub's last setting across restarts and requires verification
until it learns that setting.

1. An unlinked player tries to join and is turned away with a short code, on a screen you can [style yourself](#messages).
2. They run `/verify <code>` in Discord.
3. They join again and are let in.

Codes are prepared ahead of time, so a join never waits on Discord. If no code is available right now, the player is
told verification is temporarily unavailable and can try again shortly. In game, `/verify` shows the invite link.

## Messages

The verification screen and the join and leave messages can be changed in the config. These are the defaults, and a config
that does not have these fields yet uses them too:

```json
{
  "verificationMessage": "&6&lThis server is whitelisted!\n\n&f1. Join our Discord\n&b&n{invite}\n\n&f2. Run this command on Discord\n&a&l/verify {code}",
  "joinLeaveMessages": {
    "enabled": true,
    "join": "&a+ &f{player} &7joined",
    "leave": "&c- &f{player} &7left",
    "discordJoin": "{player} joined the server",
    "discordLeave": "{player} left the server"
  }
}
```

| Write | To get |
|---|---|
| `&0` to `&9`, `&a` to `&f` | A Minecraft colour. This also ends bold, underline and other formats |
| `&l` `&n` `&o` `&m` `&k` `&r` | Bold, underline, italic, strikethrough, obfuscated, reset |
| `<#FF8800>` or `&#FF8800` | Any colour. Formats stay on |
| `<gradient:#FF0000:#FFAA00>text</gradient>` | A gradient from the first colour to the second |
| `\n` | A new line |

**Verification screen:** `{code}` is the player's code and must be in the message. `{invite}` is the Discord invite without
`https://`, because players cannot click or copy text on that screen and have to type it over. Without an invite, a line
with `{invite}` is left out unless it also has `{code}`. At most 1024 characters.

**Join and leave messages:** use `{player}`, `{server}` (the `displayName`, or else the `serverId`) and `{rank}` (the FTB Ranks
or LuckPerms rank as `[Rank]`, in its own colours). A player without a rank gets no gap. At most 256 characters each.

- `join` and `leave` replace the vanilla lines in chat. The server console keeps the vanilla lines, so panels and log tools
  still recognise them. Players hidden by a vanish mod or `hiddenPlayers` also keep the vanilla handling.
- `discordJoin` and `discordLeave` are sent as plain text, without colours. In hub mode the hub decides where it shows them.
- Set `enabled` to `false` to go back to the vanilla lines and the built-in Discord text.

An empty message uses its default. Run `/bdl reload` after a change.

## Role Sync

`roleMappings` ties a Discord role ID to one or more entries written as `ftbranks:<rank>` or `luckperms:<group>`:

```json
{
  "roleMappings": {
    "123456789012345678": ["luckperms:supporter"],
    "234567890123456789": ["ftbranks:moderator", "luckperms:staff"]
  }
}
```

- An entry is granted while the player has the Discord role.
- The mod records every grant it applies and only revokes grants it recorded. Ranks and groups you assigned by hand are never removed.
- A grant is taken away when the player loses the role, is unlinked, or the mapping leaves the config.
- Failed changes are retried.

FTB Ranks, LuckPerms and [Better Leveling](https://github.com/sennecools/Better-Leveling) are optional. FTB Ranks and
LuckPerms also supply the rank shown with relayed chat, and Better Leveling supplies the level and star.

## Role Gates

`requiredRoleIds` and `deniedRoleIds` are checked against the Discord roles synced for a linked player. A denied role
always wins. When `requiredRoleIds` is set, a player has to be linked to join, even with `verificationRequired` off.

```json
{
  "requiredRoleIds": ["123456789012345678"],
  "deniedRoleIds": ["234567890123456789"]
}
```

## Hidden Players

Joins, leaves, deaths and advancements of a hidden player are not sent to Discord, and the player is left out of the
online count and list. A player is hidden when their UUID is in `hiddenPlayers`, or when
the Vanish (Fabric) or VanishMod (NeoForge) mod reports
them as vanished. Neither mod is required.

## Remote Commands

In hub mode the hub can run console commands on the server and gets the output back. This is off by default:

```json
{
  "remoteCommands": {
    "enabled": true,
    "allowedPrefixes": ["list", "tps", "say", "whitelist", "kick", "bdl"]
  }
}
```

A command runs only when it starts with one of the prefixes, so `whitelist` allows `whitelist add Steve` and
`whitelist add` allows only that subcommand. Anything else is refused and logged. `"*"` allows every command; only add it
if you trust everyone who can reach the hub. Commands run with console permissions on the server thread.

## Fail-Closed and Privacy

- **Fail-closed:** with verification required, nobody joins until the link data has loaded.
- **Startup and config failures** block admission until fixed. That covers a config that cannot be read or fails
  validation, and a mode that fails to start. Setting `mode` to `disabled` is the only way to turn the mod off, and then
  joins work as in vanilla.
- **Plain denials:** all other kick messages are generic. A banned player only sees that they cannot join, with no ban reason,
  Discord name or role name.
- **Minimal data:** chat, join and leave events, and player names and UUIDs leave the server. Console output is redacted
  first: tokens, webhook URLs, configured secrets, IP addresses, six-digit codes and the arguments of commands such as
  `/verify` are masked.
- **Secrets:** `hubToken`, `botToken` and `webhookUrl` are not printed in the config summary. Keep `config.json`
  readable only by the server user.
- **Global chat opt-outs** are saved on the server.

## Support

Bug reports and ideas go to the [issue tracker](https://github.com/sennecools/Better-Discord-Link/issues). Please include
your Minecraft version, loader and `latest.log`, and remove any tokens first.

## Related Mods

Part of a small set of server-side mods that work alone and pick each other up when installed together:
[SimpleEconomy](https://modrinth.com/mod/simple-economies) for money and shops,
[Better Leveling](https://github.com/sennecools/Better-Leveling) for levels and daily challenges,
[Better-RTP](https://github.com/sennecools/Better-RTP) for random teleports and
[Better TabList](https://modrinth.com/mod/better-tablist) for the tab list.

<!-- modrinth-end -->

## Building

With Java 21, run `./gradlew :1.21.1-neoforge:build`. Replace `1.21.1-neoforge` with any `<version>-<loader>` target.
Tests run as part of `build`, or on their own with `:1.21.1-neoforge:test`. JARs end up in
`versions/<target>/build/libs/`. Only libraries that ship with Minecraft or the mod loader are used, so nothing is bundled into the JAR.

To check test results and packaged JARs after a build, run `python3 scripts/verify_jars.py [target...]`.

## License

[MIT](LICENSE)
