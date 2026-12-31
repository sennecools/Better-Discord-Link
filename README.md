<!-- github-only -->
<div align="center">

# Better Discord Link

**Discord chat bridge, account verification and role sync for NeoForge and Fabric servers.**

[![CI](https://github.com/sennecools/Better-Discord-Link/actions/workflows/ci.yml/badge.svg)](https://github.com/sennecools/Better-Discord-Link/actions/workflows/ci.yml)
[![Release](https://img.shields.io/github/v/release/sennecools/Better-Discord-Link?label=version&color=blue)](https://github.com/sennecools/Better-Discord-Link/releases)
[![Minecraft 1.21 to 1.21.11](https://img.shields.io/badge/minecraft-1.21%20--%201.21.11-62B47A)](#compatibility)
[![Loaders: NeoForge and Fabric](https://img.shields.io/badge/loader-NeoForge%20%7C%20Fabric-F16436)](#compatibility)
[![Side: dedicated server](https://img.shields.io/badge/side-server-4FACFE)](#compatibility)
[![License: MIT](https://img.shields.io/badge/license-MIT-lightgrey)](LICENSE)

[Quick Start](#quick-start) · [Configuration](#configuration) · [Commands](#commands-and-permissions) · [Troubleshooting](#troubleshooting) · [Building](#building)

</div>

<!-- /github-only -->
Better Discord Link connects your Minecraft server to Discord. Chat goes both ways, players link their Minecraft account
to their Discord account before they can join, and Discord roles can grant ranks or groups in game.

## Compatibility

| | |
|---|---|
| **Side** | Dedicated server only. Players join with a vanilla client and install nothing. It does nothing in singleplayer or on LAN worlds. |
| **Minecraft** | Every version from 1.21 to 1.21.11, with a separate JAR for each version and loader |
| **Loader** | NeoForge, or Fabric (Fabric Loader 0.16.9 or newer, plus [Fabric API](https://modrinth.com/mod/fabric-api)) |
| **Java** | 21 |
| **Optional mods** | FTB Ranks, LuckPerms, Better Leveling, Better UI, Vanish (Fabric), VanishMod (NeoForge) |

## Features

- **Two-way chat** between Minecraft and a Discord channel, with clickable links and quoted replies.
- **Live edits and reactions:** with a hub and Better UI, Discord edits and reaction counts update the chat line in game.
- **Account verification:** unlinked players get a short code when they try to join and finish linking on Discord.
- **Styled disconnect screen:** give the verification screen your own text, colours and gradients.
- **Custom join and leave messages:** your own style in game, with the player's rank if you like, and a separate text for Discord.
- **Role sync:** map Discord roles to FTB Ranks ranks or LuckPerms groups.
- **Discord bans** keep a player out of the server.
- **Role gates:** require a Discord role to join, or keep players with certain roles out.
- **Server events:** joins, leaves, deaths and advancements, plus start and stop messages.
- **Global chat** across several servers when you use a hub. Players can opt out.
- **Console relay** to a Discord channel, with secrets and IP addresses removed before anything leaves the server.
- **Hidden players:** vanished players never show up in Discord events or the online list.
- **Remote commands** from the hub, limited to an allowlist and off by default.

## Screenshots

![Rendered view of a Survival server, with messages from a player on the Creative server and from Discord next to local chat](docs/screenshots/cross-server-chat.png)

![Rendered view of a Creative server, with a Discord reply shown under a quoted header and a clickable link](docs/screenshots/discord-reply-links.png)

## Quick Start

1. **Add the mod.** Put the JAR for your loader and exact Minecraft version in the server's `mods/` folder. Its name looks
   like `betterdiscordlink-<loader>-<minecraft version>-<mod version>.jar`. On Fabric, add Fabric API too. If there is no
   [release](https://github.com/sennecools/Better-Discord-Link/releases) for your version, you can
   [build the JAR yourself](https://github.com/sennecools/Better-Discord-Link#building).
2. **Start the server once.** This creates `config/betterdiscordlink/config.json`. The mod stays off until you pick a mode.
3. **Fill in the config.** Copy the example for [Hub mode](#hub-mode) or [Discord mode](#discord-mode), replace the
   placeholder values and run `/bdl reload`. `/bdl status` should then say `Connected: yes`.
4. **Link your account.** Join the server, then run the `/verify <code>` command from the disconnect screen in Discord and
   join again.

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

Hub mode sends [player profile snapshots](docs/player-profiles.md) for visible linked players. Upgrade the hub consumer before installing this version.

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
token unencrypted. Only use `ws://` on the same machine or inside a private network or VPN.

The hub holds the bot token and decides which Discord server and channels are used, so `botToken`, `guildId`, `channelId`
and the other `discord` keys stay empty in this mode. A hub must speak wire protocol version 1.

#### Connecting to Clanker

Clanker is a Discord bot with a built-in hub. These steps connect your first Minecraft server to a Clanker you host
yourself with its example Compose file. Clanker calls that first server `survival`. Run the commands in Clanker's folder,
the one that contains `docker-compose.example.yml`.

1. **Prepare Clanker.** Follow its own setup guide until your `.env` and `config.json` are filled in. Keep `survival` as
   the server ID in `config.json`.
2. **Create the secrets and start Clanker.**

   ```sh
   ./setup-env.py
   docker compose -f docker-compose.example.yml up -d
   ```

   The script adds the secrets that are still blank in `.env`, including one for `survival`, and keeps the ones you
   already have. The first start builds Clanker, so it can take a while.
3. **Show the secret for `survival`.** You need it in the next step. Treat it like a password.

   ```sh
   ./setup-env.py --show-hub-token
   ```

4. **Fill in this mod's config.** On the Minecraft server, open `config/betterdiscordlink/config.json`, set these four keys
   and leave the rest as it is:

   ```json
   {
     "mode": "hub",
     "serverId": "survival",
     "hubUrl": "ws://127.0.0.1:8788/mc-link/ws",
     "hubToken": "paste-the-secret-from-step-3"
   }
   ```

   `mode` turns on hub mode, `serverId` is the name Clanker knows this server by, and `hubToken` is the secret from step 3.
   `hubUrl` depends on where the Minecraft server runs:

   | Minecraft runs | `hubUrl` |
   |---|---|
   | On the same machine as Clanker, not in a container | `ws://127.0.0.1:8788/mc-link/ws` |
   | On another machine, or in a container | `wss://bot.example.com/mc-link/ws`, with your own domain |

   Clanker's port 8788 is only open to the machine it runs on. The `wss://` address therefore needs an HTTPS reverse proxy
   on that machine that supports WebSockets and forwards `/mc-link/ws` to `127.0.0.1:8788`.
5. **Apply it.** Run `/bdl reload` or restart the Minecraft server. The server log shows `Connected to hub as survival`,
   and `/bdl status` says `Connected: yes`.

Back up Clanker's `.env` and keep it private. Without the same `MC_LINK_HMAC_KEY`, Clanker cannot read its stored links.

#### Adding more servers to Clanker

The script only creates a secret for `survival`. For every extra server, make one yourself:

1. **Pick an ID**, for example `creative`. Clanker only accepts lowercase letters, digits and `-`.
2. **Add the ID to Clanker's `config.json`**, as the `key` of a new entry in `servers_info.servers` and as a new entry in
   `mc_link.servers`. Copy the `survival` entries and change the values.
3. **Create a secret** with `openssl rand -hex 32`. Use a different one for every server.
4. **Add it to `MC_LINK_TOKENS`** in Clanker's `.env`. Keep the existing `survival` secret and keep everything on one line:

   ```sh
   MC_LINK_TOKENS={"survival":"keep-the-existing-secret","creative":"paste-the-new-secret"}
   ```

5. **Recreate Clanker** so it reads the changes. A plain `docker compose restart` does not load a changed `.env`.

   ```sh
   docker compose -f docker-compose.example.yml up -d --force-recreate runtime
   ```

6. **Fill in the mod's config on the new server** as in step 4 above, with `creative` as `serverId` and the new secret as
   `hubToken`. Then run `/bdl reload` there.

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
| `verificationMessage` | styled text | both | Screen an unlinked player sees, see [Messages](#messages) |
| `joinLeaveMessages` | on | both | Join and leave messages, see [Messages](#messages) |
| `globalChat` | `true` | both | Share chat with Discord and other servers. `false` stops chat in both directions; joins, deaths and other events are still sent |
| `visibleAdvancementsOnly` | `false` | both | Skip advancements with a hidden display or a `recipes/` path |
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
| `displayName` | empty | both | Name for this server, up to 64 characters. Used for `{server}` in the join and leave [messages](#messages); in hub mode the hub sets the name shown on Discord |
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
  "verificationMessage": "&r\n&f&lOne step left!&r\n\n\n{big_code}\n\n\n<#DDDDDD>1.  Join our Discord:  <#5CE1FF>{invite}\n\n<#DDDDDD>2.  Type there:  <#6DFF7A>/verify {code}\n\n\n<#999999>Then join again. You only do this once.",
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

**Verification screen:** `{code}` is the player's code. `{big_code}` draws it large in blocks, gold to orange; put it on a
line of its own. The message needs at least one of the two. `{invite}` is the Discord invite without `https://`, because
players cannot click or copy text on that screen and have to type it over. Without an invite, a line with `{invite}` is left
out unless it also has `{code}` or `{big_code}`; the default keeps its step 1 without the link. At most 1024 characters.

A code that is not only digits is never drawn large: the default message then uses the plain text of 1.1.1, and a changed
message shows the code as normal text where `{big_code}` is. With the client option **Force Unicode Font** the large digits
look uneven, so keep `{code}` in the message too.

A config that still holds the unchanged default of 1.1.1 shows the new default. The file is not rewritten. A changed message
stays as it is; add `{big_code}` to it to get the large code.

**Join and leave messages:** use `{player}`, `{server}` (the `displayName`, or else the `serverId`) and `{rank}` (the FTB Ranks
or LuckPerms rank as `[Rank]`, in its own colours). A player without a rank gets no gap. At most 256 characters each.

- `join` and `leave` replace the vanilla lines in chat. The server console keeps the vanilla lines, so panels and log tools
  still recognise them. Players hidden by a vanish mod or `hiddenPlayers` also keep the vanilla handling.
- `discordJoin` and `discordLeave` are sent as plain text, without colours. In hub mode the hub decides where it shows them.
- Set `enabled` to `false` to go back to the vanilla lines and the built-in Discord text.

An empty message uses its default. Run `/bdl reload` after a change.

## Live Edits and Reactions

In hub mode, a chat line can keep following its Discord message after it appears in game:

- **Edits:** when a Discord message is edited, its line in game shows the new text.
- **Reactions:** Discord reactions appear with their counts, for both standard and custom emoji.
- **Player chat:** a message typed in Minecraft is linked to its Discord post, so reactions to that post show up too.

This needs a hub that sends these updates and [Better UI](https://github.com/sennecools/Better-UI) on both the server and
the player's client. There is nothing to configure. Everyone else gets the same messages as normal chat lines that do not
change, and players who turned global chat off get no updates. In `discord` mode, edits and reactions are not relayed.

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
- **Plain denials:** all other kick messages are generic. A banned player only sees that they cannot join, with no ban reason,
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
| `Hub rejected the configured hubToken` | `hubToken` is not a secret the hub knows. Copy it again and check that the hub was restarted after you added it. Clanker has to be [recreated](#adding-more-servers-to-clanker), a restart is not enough. |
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
[Better-RTP](https://github.com/sennecools/Better-RTP) for random teleports,
[Better TabList](https://modrinth.com/mod/better-tablist) for the tab list and
[Better UI](https://github.com/sennecools/Better-UI) for live Discord edits and reactions in chat.

<!-- modrinth-end -->

## Building

You need Git and Java 21. This builds and tests the JAR for one target:

```sh
git clone https://github.com/sennecools/Better-Discord-Link.git
cd Better-Discord-Link
./gradlew :1.21.1-neoforge:build
```

A target is `<minecraft version>-<loader>`, so `1.21.11-fabric` works the same way. There are 24: every version from 1.21 to
1.21.11, for both `fabric` and `neoforge`.

| To do this | Run |
|---|---|
| Build and test one target | `./gradlew :<target>:build` |
| Only run its tests | `./gradlew :<target>:test` |
| Check test results and JARs of built targets | `python3 scripts/verify_jars.py <target>...` |
| Check all 24 targets | `python3 scripts/verify_jars.py` |

The JAR for your server is `versions/<target>/build/libs/betterdiscordlink-<loader>-<minecraft version>-<mod version>.jar`.
The `-sources.jar` next to it only holds the source code. Only libraries that ship with Minecraft or the mod loader are
used, so nothing is bundled into the JAR.

[CI](https://github.com/sennecools/Better-Discord-Link/actions/workflows/ci.yml) builds, tests and checks all 24 targets on
every push to `master` and every pull request, and attaches the JARs to the run.

## License

[MIT](LICENSE)
