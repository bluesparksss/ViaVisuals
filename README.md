# ViaVisuals [Beta] 👀

_ViaVersion/ViaBackwards visually perfected!_

Older clients normally see placeholders for blocks, items and mobs. That’s a pain almost every ViaVersion/ViaBackwards user recognizes!

ViaVisuals is a project that tries to make Minecraft on older clients (1.16+) see the world almost the same as the servers native version! It hooks into ViaVersion and ViaBackwards by removing its placeholders with actual animated models, textures and functionality just like vanilla Minecraft.

## Dependencies
- [ViaVersion](https://modrinth.com/plugin/viaversion)
- [ViaBackwards](https://modrinth.com/plugin/viabackwards)
- [PacketEvents](https://modrinth.com/plugin/packetevents)

I am not affiliated with any of these projects, but please show them some love!

## Version support
Client versions from 26.4.1 to 1.16 are supported. More support might be added in the future, but the inexistence of interaction entities, attributes and display entities make it a lot more challenging.
Currently 1.16.5-1.16 works, but looks visually less appealing with less smooth, laggier animations and worse rendering for blocks (most of this might get fixed in the future!)

Server versions from 26.4.1 to 1.21.4 are supported.

A 26.4 server needs at least ViaVersion and ViaBackwards 5.13.2 and PacketEvents 2.15.1. On 26.4.1, PacketEvents 2.15.1 prints that it does not support this version. It works, so you can ignore that message.

## Features
- Animated mob models on older clients
- Correct item textures on older clients
- Correct item usage on older clients
- New crafting recipe support
- Correct spear animations on older clients, with an attack recharge bar
- Riding happy ghasts, nautiluses and camel husks on older clients, with their saddles, harnesses and armor
- Automatic resource pack download on clients
- Optional retextured (and animated) mobs and new baby mobs support
- Locator bar support
- Armor trim support
- Fully correct hitboxes (interaction entities)
- New pearl physics fix
- New world height and deepslate layer support (1.16)
- A small logo that plays once after joining. Turn it off with `logo-animation: false` in the config

## Spear swapping
Paper blocks attribute swapping by default, also for players on the newest version. If you want it on your server, set `update-equipment-on-player-actions` to `false` in `config/paper-global.yml` (under `unsupported-settings`). Swapping to a spear then also works for older clients.

## Known limits on older clients
- Everything needs the resource pack. Players who decline it on 1.16, or whose download fails, only get what ViaBackwards shows.
- The freezing effect works, but has no icon.
- The new jukebox menu looks like a chest.
- Ice and ice crystals make no ambient sounds, and icicles drop no snow dust.
- Frost Walker ice shows no cracks.
- On 1.16, mobs and blocks close to your feet can disappear.
- Steering a new mount reacts a little later with a high ping.
- While holding a spear, the inventory screen shows Haste. It is only visual.
- The logo and resource packs of other plugins that change how text is drawn (some HUD plugins) can get in each other's way. Turn the logo off if it is in the wrong place.

## Performance
Because of heavy culling for some blocks and just resource pack retextures, blocks don't really lag your game at all. Entities consist of multiple body parts, but are relatively optimized to not lag your client too much. These limbs also get replaced with just 1 model when they are far enough from you, causing even less performance drops.
In 1.16, support for larger world sizes and deepslate layer was added, but can cause a lag spike while switching through layers. This will probably stay this way for now and is a known issue.

## Glitches/exploits
If you find any glitches or exploits, please let me know by making a new issue on the [Viavisuals Github](https://github.com/bluesparksss/ViaVisuals/issues) or by contacting me on discord "bluesparksss". Because this is still the beta, expect there still to be minor glitches.

## Use of generative AI
### (Please do not let this scare you off, and give it a chance!)
Generative AI was used in the making of this plugin, but still months of work and testing went into it. Because this is still a beta version, I will be open to feedback and try to patch as many glitches as possible.
