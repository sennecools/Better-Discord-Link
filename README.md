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

## Compatibility

| | |
|---|---|
| **Side** | Dedicated server only. Players join with a vanilla client and install nothing. It does nothing in singleplayer or on LAN worlds. |
| **Minecraft** | 1.21 to 1.21.11, with a separate JAR for each version |
| **Loader** | NeoForge, or Fabric (Fabric Loader 0.16.9 or newer, plus [Fabric API](https://modrinth.com/mod/fabric-api)) |
| **Java** | 21 |
| **Optional mods** | FTB Ranks, LuckPerms, Better Leveling, Vanish (Fabric), VanishMod (NeoForge) |

## Features

- **Two-way chat** between Minecraft and a Discord channel.
- **Account verification:** unlinked players get a short code when they try to join and finish linking on Discord.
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

## Installation

1. **Add the mod.** Put the JAR for your loader and exact Minecraft version in the server's `mods/` folder. Its name looks
   like `betterdiscordlink-<loader>-<minecraft version>-<mod version>.jar`. On Fabric, add Fabric API too. If there is no
   [release](https://github.com/sennecools/Better-Discord-Link/releases) for your version, you can
   [build the JAR yourself](https://github.com/sennecools/Better-Discord-Link#building).
2. **Start the server once.** This creates `config/betterdiscordlink/config.json`. The mod stays off until you pick a mode.
3. **Fill in the config.** Copy the example for [Hub mode](#hub-mode) or [Discord mode](#discord-mode), replace the
   placeholder values and run `/bdl reload`. `/bdl status` should then say `Connected: yes`.

If you use hub mode, set the hub up first. With the default settings nobody can join until the link data has loaded.

## Modes

Set `mode` in the config. The default is `disabled`, which does nothing.

| Mode | Use it when |
|---|---|
| `hub` | A hub service, such as Clanker, owns the Discord bot for one or more servers. The server connects out to it over a WebSocket. |
| `discord` | The server talks to Discord directly with its own bot. No extra service needed. |

## Configuration

The config is strict JSON: use double quotes, no comments and no comma after the last item. Keys you leave out use their
default, so the short examples below are complete files. Discord IDs are 17 to 20 digits and go in quotes.

### Hub mode

```json
{
  "mode": "hub",
  "serverId": "survival",
  "hubUrl": "wss://hub.example.com/mc-link/ws",
  "hubToken": "paste-the-secret-for-this-server",
  "discordInvite": "https://discord.gg/yourinvite"
}
```

| Key | What to put there |
|---|---|
| `mode` | `hub` |
| `serverId` | The ID the hub uses for this server. You choose it when you add the server to the hub, and both sides must match exactly, including upper and lower case. Up to 64 letters, digits, `_` or `-`. Every server needs its own ID. |
| `hubUrl` | The WebSocket address of the hub, starting with `wss://` or `ws://`, not `https://`. The path is always `/mc-link/ws`; the mod adds it if you leave it out, so `wss://hub.example.com` works too. |
| `hubToken` | The secret the hub has stored for this server ID. It works like a password: the hub uses it to recognise the server, so give each server a different one and never share it. |
| `discordInvite` | Invite link shown to players who need to verify. Optional: an invite sent by the hub is used instead. |

The Minecraft server connects out to the hub, so you do not need to open a port on the Minecraft server. The hub does
have to be reachable from it. Use `wss://` whenever the connection crosses the internet, because plain `ws://` sends the
token unencrypted. Only use `ws://` inside a private network or VPN.

The hub holds the bot token and decides which Discord server and channels are used, so `botToken`, `guildId`, `channelId`
and the other `discord` keys stay empty in this mode. A hub must speak wire protocol version 1.

#### Connecting to Clanker

Clanker is a Discord bot with a built-in hub. You need access to its `config.json` and environment file.

1. **Pick an ID**, for example `survival`. Clanker only accepts lowercase letters, digits and `-`. The ID must already be
   the `key` of a server under `servers_info.servers` in Clanker's `config.json`.
2. **Create a secret** of at least 32 characters, for example with `openssl rand -hex 32`. Make a new one for every server.
3. **Add the server to Clanker.** In `config.json`, add the ID under `mc_link.servers` with a `displayName`, and set a
   chat channel: `chatChannelId` for that server or `mc_link.sharedChatChannelId` for all of them. In the environment
   file, set `ENABLE_MC_LINK=true`, `MC_LINK_HMAC_KEY` (a separate `openssl rand -hex 32` value) and `MC_LINK_TOKENS`.
   That last one maps each ID to its secret, on one line:

   ```json
   {"survival": "secret-for-survival", "creative": "secret-for-creative"}
   ```

4. **Recreate the Clanker container** so it reads the new settings.
5. **Fill in this mod's config.** `serverId` is the ID, `hubToken` is that ID's secret from `MC_LINK_TOKENS`, and `hubUrl`
   is Clanker's address, such as `ws://<clanker-address>:8787/mc-link/ws` on a private network, or its `wss://` address
   when it sits behind a reverse proxy with TLS.
6. **Run `/bdl reload`**, then `/bdl status`. The server log shows `Connected to hub as survival`.

Keep `MC_LINK_HMAC_KEY` with your backups. Clanker cannot read its stored links without it.

### Discord mode

```json
{
  "mode": "discord",
  "botToken": "paste-your-bot-token",
  "guildId": "123456789012345678",
  "channelId": "234567890123456789",
  "discordInvite": "https://discord.gg/yourinvite"
}
```

| Key | What to put there |
|---|---|
| `mode` | `discord` |
| `botToken` | The token from the **Bot** page of your application. It works like a password. |
| `guildId` | The ID of your Discord server |
| `channelId` | The ID of the chat channel |
| `discordInvite` | Invite link shown to players who need to verify. Optional, but without it they do not see where to go. |

1. Create an application in the [Discord Developer Portal](https://discord.com/developers/applications) and add a bot.
2. Under **Bot**, turn on the **Server Members Intent** and the **Message Content Intent**.
3. Invite the bot to your server with the `bot` and `applications.commands` scopes. It must be able to see and post in the
   chat channel, and the console channel if you use one. Give it **Ban Members** so it can read the ban list, and
   **Manage Roles** if you set `verifiedRoleId`. The bot's own role has to be above that role.
4. In Discord, turn on developer mode under **Advanced**. You can then right-click a server, channel or role to copy its ID.

### All settings

| Field | Default | Mode | Meaning |
|---|---|---|---|
| `mode` | `disabled` | both | `disabled`, `hub` or `discord` |
| `discordInvite` | empty | both | `https` invite link shown to players who need to verify |
| `verificationRequired` | `true` | both | Only linked players may join |
| `globalChat` | `true` | both | Share chat with Discord and other servers. `false` stops chat in both directions; joins, deaths and other events are still sent |
| `console` | `false` | both | Relay the server console |
| `roleMappings` | empty | both | Discord role ID to a list of ranks or groups, see [Role Sync](#role-sync) |
| `requiredRoleIds` | empty | both | Discord role IDs; a player needs at least one of them to join |
| `deniedRoleIds` | empty | both | Discord role IDs; a player with any of them cannot join |
| `hiddenPlayers` | empty | both | Player UUIDs, with hyphens, that are always hidden from Discord |
| `maintenanceMode` | `false` | both | Set by `/bdl maintenance`, see [Maintenance Notices](#maintenance-notices) |
| `maintenanceMessage` | a standard text | both | Text of the maintenance notice |
| `allowOpsDuringMaintenance` | `true` | both | Has no effect in this version |
| `serverId` | empty | hub | ID for this server (letters, digits, `_` or `-`, up to 64) |
| `hubUrl` | empty | hub | `ws://` or `wss://` URL of the hub |
| `hubToken` | empty | hub | Secret for this server |
| `remoteCommands` | off | hub | `enabled` and `allowedPrefixes`, see [Remote Commands](#remote-commands) |
| `displayName` | empty | both | Name for this server, up to 64 characters. Not shown anywhere in this version; in hub mode the hub sets the name |
| `botToken` | empty | discord | Discord bot token |
| `guildId` | empty | discord | Your Discord server ID |
| `channelId` | empty | discord | Chat channel ID |
| `webhookUrl` | empty | discord | Optional `https` webhook URL; chat then shows each player's name and head |
| `consoleChannelId` | empty | discord | Console channel ID, required when `console` is on |
| `verifiedRoleId` | empty | discord | Role given on link and taken away on unlink |
| `staffRoleIds` | empty | discord | Role IDs allowed to use the staff commands |
| `avatarStyle` | `3d` | discord | Webhook avatar: `3d` for a rendered head, `2d` for a flat face |

## Commands and Permissions

**In Minecraft**

| Command | Who can use it | What it does |
|---|---|---|
| `/global` or `/global toggle` | Every player | Turn global chat on or off for yourself. While it is off, your messages stay on this server and you do not see chat from Discord or other servers |
| `/g <message>` | Every player | Send one message to global chat, even if you turned it off |
| `/verify` or `/verify info` | Every player | Show whether your account is linked, and how to link it |
| `/discord` | Everyone | Show the Discord invite as a clickable link |
| `/bdl status` | Operator level 2 | Show the mode, connection, revision, linked accounts and global chat state |
| `/bdl reload` | Operator level 2 | Reload the config and restart the connection |
| `/bdl maintenance on\|off\|status` | Operator level 2 | Change or show the maintenance setting, see [Maintenance Notices](#maintenance-notices) |

The server console can run all `/bdl` commands. There are no separate permission nodes.

**In Discord**

| Command | Who can use it | What it does |
|---|---|---|
| `/verify <code>` | Everyone | Link your Discord account using the code shown in Minecraft |
| `/unlink [confirm]` | Everyone | Remove your own link. Asks for confirmation unless `confirm` is true |
| `/list` | Everyone | List who is online |
| `/online` | Everyone | List who is online, with TPS and MSPT |
| `/staff-verify <minecraft> <user>` | Staff | Link a Minecraft account to a Discord member without a code |
| `/staff-unverify [minecraft] [user]` | Staff | Remove a link by Minecraft name or Discord member |

The Discord commands above are for `discord` mode; in `hub` mode the hub provides its own. Staff means a role listed in
`staffRoleIds`, or the Manage Server or Administrator permission. `/staff-verify` looks the name up with Mojang to get the
UUID.

## Verification

With `verificationRequired` on, a player must be linked to a Discord account to join. In hub mode, either the server or
the hub can require verification. The server remembers the hub's last setting across restarts and requires verification
until it learns that setting.

1. An unlinked player tries to join and is turned away with a short code.
2. They run `/verify <code>` in Discord.
3. They join again and are let in.

Codes are prepared ahead of time, so a join never waits on Discord. If no code is available right now, the player is
told verification is temporarily unavailable and can try again shortly. In game, `/verify` shows the invite link.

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

Each key is a Discord role ID. Each value is the list of ranks or groups that role gives. Add `roleMappings` next to the
keys you already have in `config.json`; the same goes for the examples below.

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

- `requiredRoleIds`: a player needs at least one of these roles.
- `deniedRoleIds`: a player with any of these roles is kept out.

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

- `enabled`: `true` lets the hub run commands on this server.
- `allowedPrefixes`: the commands the hub may run, without the slash. The list above is the default.

A command runs only when it starts with one of the prefixes, so `whitelist` allows `whitelist add Steve` and
`whitelist add` allows only that subcommand. Anything else is refused and logged. `"*"` allows every command; only add it
if you trust everyone who can reach the hub. Commands run with console permissions on the server thread.

## Maintenance Notices

`/bdl maintenance on` saves `maintenanceMode` in the config and, in `discord` mode, posts `maintenanceMessage` in the chat
channel. `/bdl maintenance off` posts that the server is open again. In `hub` mode the notice only appears if the hub
supports it; Clanker currently does not.

**In this version it is only a notice and does not stop anyone from joining.** To keep players out, use the vanilla
whitelist.

## Fail-Closed and Privacy

- **Fail-closed:** with verification required, nobody joins until the link data has loaded.
- **Startup and config failures** block admission until fixed. That covers a config that cannot be read or fails
  validation, and a mode that fails to start. Setting `mode` to `disabled` is the only way to turn the mod off, and then
  joins work as in vanilla.
- **Plain denials:** kick messages are generic. A banned player only sees that they cannot join, with no ban reason,
  Discord name or role name.
- **Minimal data:** chat, join and leave events, and player names and UUIDs leave the server. Console output is redacted
  first: tokens, webhook URLs, configured secrets, IP addresses, six-digit codes and the arguments of commands such as
  `/verify` are masked.
- **Secrets:** `hubToken`, `botToken` and `webhookUrl` are not printed in the config summary. Keep `config.json`
  readable only by the server user.
- **Global chat opt-outs** are saved on the server.

## Troubleshooting

Run `/bdl status` first, then look in `logs/latest.log`.

| What you see | What to do |
|---|---|
| `could not load config.json` | The JSON is broken or a value is not allowed. The log leaves out the details so that it never contains a secret. Check the file with a JSON validator, then compare each value with [Configuration](#configuration). |
| `Hub rejected the configured hubToken` | `hubToken` is not a secret the hub knows. Copy it again and check that the hub was restarted after you added it. |
| `Hub reported error BAD_ORIGIN` or `Hub token belongs to server …` | `serverId` does not match the ID that belongs to this token in the hub. |
| `Cannot reach hub` | Check the address and port in `hubUrl`, the firewall, and that the hub is running. |
| `Hub handshake failed (HTTP 404)` | `hubUrl` points to something else, or the hub's Minecraft link is off. |
| `Hub session superseded` | Another server is using the same token. Give each server its own ID and token. |
| Nobody can join: `Discord verification is temporarily unavailable` | The link data has not loaded or no code is ready. Check that `/bdl status` says `Connected: yes`. |

After a config mistake nobody can join until you fix the file and run `/bdl reload` from the server console, or restart.
To turn the admission checks off, set `"mode": "disabled"`.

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
`versions/<target>/build/libs/`. Only libraries that ship with Minecraft are used, so nothing is bundled into the JAR.

To check test results and packaged JARs after a build, run `python3 scripts/verify_jars.py [target...]`.

## License

[MIT](LICENSE)
