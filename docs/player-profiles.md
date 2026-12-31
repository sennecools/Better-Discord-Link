# Player profiles over hub protocol v1

Deploy the hub consumer first. Accept the hello capability `player_profiles` and the
server-to-hub [player.profile envelope](../contracts/v1/player.profile.json).
The mod sends automatically over the existing authenticated hub connection, with
no new token or endpoint. Use WSS outside a trusted network. Validate the session
and origin against the authenticated server and resolve the UUID against current
links at ingestion. Never attribute a sample by player name. Acknowledge the
message ID using [ack](../contracts/v1/ack.json), including duplicate deliveries.

The server samples visible linked players on join, every 60 seconds online and
on leave while connected. Samples use the low priority queue with a 60-second
expiry. Offline players are sampled when they next play. Standalone Discord
mode sends no profiles.

| data field | JSON type | Meaning |
| --- | --- | --- |
| uuid | string | Hyphenated Minecraft UUID |
| name | string | Current scoreboard name |
| sampledAt | integer | Unix milliseconds at capture, independent of delivery time |
| playtimeTicks | integer | World's cumulative minecraft:play_time stat, nominally 20 ticks per second |
| advancements | string array | Completed namespaced advancement IDs with display metadata, plus matching ATM Star IDs |
| atmStar | boolean | A completed non-recipe advancement ends in the path component atm_star, atm-star or atmstar |
| truncated | boolean | Some IDs exceeded the 240,000-byte array content budget |
| deaths | optional integer | Cumulative minecraft:deaths stat |
| mobKills | optional integer | Cumulative minecraft:mob_kills stat |
| playerKills | optional integer | Cumulative minecraft:player_kills stat |
| blocksMined | optional integer | Sum of minecraft:mined stats over all blocks |
| itemsCrafted | optional integer | Sum of minecraft:crafted stats over all items |
| distanceCm | optional integer | Total movement in centimetres, including mounted travel and flight, excluding falls |
| skinUrl | optional string | HTTPS textures.minecraft.net/texture/ URL with a 32–64 character lowercase hex texture ID |

The six counters are optional, nullable and nonnegative, within the signed 64-bit range
(0 to 9223372036854775807). A missing or null counter means unknown, not zero. Never
treat an unknown counter as 0 or overwrite a stored value with it.

Upsert the latest sample per authenticated server and UUID by sampledAt. Ignore
older retries. Sum the latest counters across servers only. World/stat resets
can lower a counter. Replace the advancement set on a complete sample and merge
on a truncated sample. Missing skinUrl means unknown. No texture signature or
raw profile property is sent. The URL is cosmetic and cannot prove identity.

ATM Star detection runs before truncation. False means no matching advancement
was found. Crafting through automation, quest-only awards and packs using other
IDs can go undetected. The example namespace in the fixture is illustrative.
