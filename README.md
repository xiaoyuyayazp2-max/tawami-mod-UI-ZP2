# Tawami

Tawami is an experimental Minecraft mod exploring node-and-beam soft-body
vehicle simulation.

For development and research, start with the [documentation index](docs/README.md).
Build layout, independent Java-library builds and old-data migration are described
in [module documentation](docs/MODULES.md).

## Videos and Channels

- [YouTube playlist](https://youtube.com/playlist?list=PLKse2v6xW8Dc&si=kp0lr9YGZrn9Fw5Q)
- [Bilibili channel](https://space.bilibili.com/270425369?spm_id_from=333.788.upinfo.head.click)

⚠️ Status: early-stage prototype. Not a playable game system.

---

## Installation

### 1. User-provided vehicle data

Tawami does not include or distribute vehicle data. Testing it needs JBeam,
DAE, material and texture data that you supply and place under an asset root.

---

### 2. Asset placement

Vehicle data is loaded from one or more **asset roots**. A root is a directory
whose direct children are vehicle containers — folders or `.zip` archives. A
container's outer name is arbitrary; the real vehicle name is the inner
`vehicles/<name>/` path segment, matched segment-boundary-aware so
`vehicles/sunburst2/` never matches namespace `sunburst`. A container holds the
files a vehicle is built from:

- `vehicles/<name>/*.jbeam` — node, beam and triangle definitions (JSON with
  relaxed syntax)
- `vehicles/<name>/<name>.pc` — the part config, selecting which parts are loaded
- `vehicles/<name>/<name>.dae` — the COLLADA mesh

Roots, conflict resolution and control bindings all live in a single file,
`config/tawami.json` — see **Configuration** below. The default root is the
`mods/tawami/vehicles`.

#### Shared data (`common`)

Many vehicle data sets reference shared definitions and assets that live in
the `common` namespace. Tawami resolves it from either a `vehicles/common/`
folder inside a vehicle container, or a container literally named `common` or
`common.zip` placed directly under an asset root — so no extraction or special
placement is needed.

Tawami does not provide `common` or any other third-party game asset; it
loads what you point it at. Either add an asset root for the folder that holds a
`common` container, or point a root directly at that container.

---

## Configuration

Tawami is configured by a single JSON file in the game directory — in a
development client that is `run/config/tawami.json`. It is created
automatically on first launch if absent; on later launches any missing default
section is merged back in without discarding keys that are not recognised. The
file has these sections:

```json
{
  "assetRoots": [
    "mods/tawami/vehicles",
    "D:/MyVehicles"
  ],
  "conflict": {
    "notify": false,
    "strategy": "later-root"
  },
  "diagnostics": {
    "physicsEventTrace": false
  },
  "input": {
    "throttle": {
      "keys": [{ "key": "key.keyboard.up", "value": 1.0 }],
      "riseTime": 0.15,
      "fallTime": 0.25
    }
  },
  "gamepad": {
    "enabled": true,
    "steeringDeadzone": 0.15,
    "triggerDeadzone": 0.05
  },
  "collision": {
    "softness": 1.0,
    "relaxation": 1.0,
    "plasticRelaxation": 1.0
  }
}
```

### `collision` — crash softness

`collision.softness` sets the default collision softness for newly spawned
vehicles. `1.0` keeps the authored BeamNG beam response; values up to `2.0`
lower the plastic yield threshold of non-wheel body beams so impacts crumple
more easily, while values down to `0.5` stiffen the body against plastic
deformation. Elastic spring/damping rates are not changed, so normal suspension
ride and handling are unaffected.
`collision.relaxation` is the contact penetration relaxation (0.05–1.0, default
`1.0`) and `collision.plasticRelaxation` is the plastic deformation relaxation
per substep (0.05–1.0, default `1.0`). The same controls are available in the
in-game Tawami menu (default key `F7` or `/tawami menu`): Collision Softness on
the Vehicle page and the two relaxation sliders on the Debug page.

### `diagnostics` — impact event tracing

Set `physicsEventTrace` to `true` and restart the client to enable manual
substep-level capture. Press F8 before the test to start recording, then press F8
again after the event to stop. F8 is exposed in Minecraft's Controls menu and can
be rebound. Up to the newest ten seconds are retained and written in the
background to `tawami-traces/physics-trace-<timestamp>.csv`. The console and
`latest.log` receive only short start/stop/path messages, and no HUD panel is
added.

### `assetRoots` — where vehicles are loaded from

An ordered list of roots, scanned in order. Relative paths are resolved against
the game directory (the default entry preserves the classic
`mods/tawami/vehicles` location) and absolute paths are used as they are, so
an installed vehicle data set can be pointed at directly:

```json
"assetRoots": [
  "mods/tawami/vehicles",
  "D:/MyVehicles",
  "E:/MyVehicleData"
]
```

Add as many roots as you like. Each one is scanned for the containers described
under **Asset placement**; a root that is missing is simply empty, not an error.

### `conflict` — which copy of an asset wins

The same logical path can exist in several roots. `conflict.strategy` picks the
winner:

| Value | Winning source |
|---|---|
| `later-root` (default) | the root listed last |
| `earlier-root` | the root listed first |
| `newer` | the newest file; a `.zip` entry with no usable timestamp counts as oldest |

`conflict.notify` (default `false`) additionally posts a one-line in-game chat
message naming the conflicting sources. Conflicts are logged either way.

### `input` — driving controls

Every action takes a **list** of keys, so one control can be driven by several
physical keys. Keys are GLFW translation keys — `key.keyboard.up`,
`key.keyboard.left.shift`, `key.mouse.left` — and an action that is absent or
empty keeps the default listed below. Blank or unparseable entries are ignored
with a warning in the log rather than breaking the section.

| Action | Kind | Default |
|---|---|---|
| `exitVehicle` | key | Left Shift |
| `starter` | key | V |
| `shiftUp` / `shiftDown` | key | X / Z |
| `shiftModeToggle` / `autoClutchToggle` | key | M / N |
| `rangeBoxToggle` | key | B |
| `resetVehicle` | key | G |
| `headlightToggle` | key | U |
| `leftIndicator` / `rightIndicator` | key | `,` / `.` |
| `hazardToggle` | key | `;` |
| `fogToggle` | key | `'` |
| `steering` | axis | ← / → |
| `throttle` | axis | ↑ |
| `brake` | axis | ↓ |
| `clutch` | axis | C |

The four continuous actions are **axes**: each key carries a signed `value` in
`-1..1`, so a single axis can be driven in both directions and a key can supply
a partial input (the defaults read `left = -1`, `right = +1`). They also accept
optional `riseTime` / `fallTime` in seconds — the axis ramps linearly toward its
target instead of snapping, which is what turns a keyboard's on/off into a
usable pedal:

```json
"clutch": {
  "keys": [
    { "key": "key.keyboard.c", "value": 1.0 },
    { "key": "key.mouse.right", "value": 1.0 }
  ],
  "riseTime": 0.10,
  "fallTime": 0.10
}
```

Defaults are deliberately never written out, so a fresh config carries an empty
`input` section; an entry overriding one field inherits the rest. If the section
is malformed it is reset on its own, leaving the asset settings usable.

### `gamepad` — controller support

Gamepads use the GLFW standard mapping (Xbox layout) by default; a PS4/DualShock
controller that GLFW only reports as a joystick uses the raw DirectInput fallback
with automatic L2/R2 trigger baseline calibration. Keyboard/mouse and gamepad
remain active together. `enabled`, `steeringDeadzone`, `triggerDeadzone`, the
trigger/stick axis names, and every action button can be changed in this section;
names are case-insensitive and accept both Xbox and PlayStation labels
(`a`/`cross`, `b`/`circle`, `x`/`square`, `y`/`triangle`, `lb`/`l1`, `rb`/`r1`,
`lt`/`l2`, `rt`/`r2`, `back`/`share`/`select`, `start`/`options`, `ls`/`l3`,
`rs`/`r3`).

---

## Usage

### Spawn a vehicle

`/spawnvehicle <name> <pcFile> [color]`

- `<name>`: vehicle identifier from the compatible vehicle data
- `<pcFile>`: vehicle configuration / preset file
- `[color]` (optional): paint color name (for example `red`, `silver`,
  `sky_blue`) or hex value (`#ff8000`, `0xff8000`). Two-layer BeamNG paint
  materials (`colorPaletteMap` + paint mask) are tinted with this color; leaving
  it out keeps the original material paint.

---

### Enter, drive, and exit

Right-click (the vanilla use key) a spawned vehicle to get in. Driving uses
the following defaults:

| Control | Default key |
|---|---|
| Steer | ← / → |
| Throttle | ↑ |
| Brake | ↓ |
| Clutch | C |
| Starter (ignition) | V |
| Shift up / down | X / Z |
| Range box toggle | B |
| Shift mode / auto clutch | M / N |
| Headlights | U |
| Left / right indicator | `,` / `.` |
| Hazard lights | `;` |
| Fog lights | `'` |
| Reset vehicle to player | G |
| Exit vehicle | Left Shift |

Every one of these is rebindable from the `input` section of
`config/tawami.json`, which also controls how the continuous pedals ramp —
see **Configuration** above. Gamepads mirror these actions (see `gamepad`).

### Door and hood handles

Vehicle authors can add a `tawamiLatchHandles` section to an installed JBeam
part. Each entry defines a spherical Use target centred on a moving physics node.
The group is the `advancedCouplerControl` controller name or a non-welded
legacy `couplerTag`. A front-right door could use the following entry.

```json
"tawamiLatchHandles": [
  {
    "node": "door_handle_node",
    "group": "door_FR_coupler",
    "radius": 0.12,
    "pushFrom": "door_inner_body_node",
    "openSpeed": 1.2
  }
]
```

Use the door's node for `node` and a chassis node inboard of it for the optional
`pushFrom`. Radius defaults to 0.1 m. The optional `openSpeed` sets the
relative speed in m/s added away from the chassis node on release. The door
still needs a working physical hinge.

Aim at the handle and right-click to release the latch. After the lock nodes
leave their capture range, bringing the door back into range can latch it
automatically. Use the handle again while released to start pulling the door
closed from its current position. Right-clicking the vehicle body outside a
handle still requests a seat. Handle actions use the local vehicle simulation.
JBeam box and sphere triggers can also act as handles when their `action0`
event names a direct `advancedCouplerControl` group toggle. For `triggers2`,
Tawami resolves the action from the vehicle and common `*.interaction.json`
maps. Use a Tawami handle entry for other action expressions.

`/tawami debug handles on` shows the interaction volumes. Amber outlines mark
available handles. The handle selected by the Use ray turns green.
`/tawami debug handles off` hides the outlines.

---

### Remove spawned vehicles

`/kill @e[type=tawami:physics_vehicle]`

---

## Features

Working so far:

1. Node–beam soft-body physics simulation
2. Constraint types: beams, torsion bars, sliders, couplers, hydro actuators
3. Collision with the Minecraft voxel world and soft-body ↔ soft-body interaction
4. Wheels with inflatable tires and compliant braking (non-destructible)
5. Partial part damage and breakage: breakable triangles, beam break-groups
   (cascading part loss), deform groups (a damaged part switches to its damaged
   material), and beam plastic deformation
6. A powertrain assembled from the vehicle's own authored devices:
   - naturally aspirated combustion engine (torque curve, idle control)
   - electric motor (torque curve, RPM, inertia, direct-drive differential and
     half-shafts, battery SOC, discharge and lift-off/brake regeneration)
   - turbocharger (prototype) and supercharger
   - manual and dual-clutch gearboxes, friction clutch, torque converter
   - range box, split shafts and nested split couplings
   - open differential and the torsion reactor
   - per-wheel and reactor torque-reaction paths
7. Beam tuning taken from the vehicle data: bounded-beam transitions and
   separate fast/rebound damping channels with a velocity split
8. Torsion hydro steering
9. Get in / get out of a vehicle, with the player riding the entity; the
   server entity position is kept in sync for multiplayer visibility
10. Configurable driving controls: several keys per action, signed analog axes
    and linear ramp times (see Configuration); Xbox / PS4 gamepad support with a
    raw PlayStation fallback, deadzones and per-action rebinding
11. GPU-accelerated skinned mesh rendering (with CPU skinning fallback, RGBA8
    texture upload and an emissive entity shader on GL < 3.2):
    - COLLADA (`.dae`) meshes loaded via Assimp, split by material
    - textures and material effects loaded from vehicle data
    - glowMap-driven vehicle lighting (headlights, low/high beam, indicators,
      hazards, brake, reverse, ignition, fog, DRL, backlight) drawn through the
      materials' own emissive maps, with a light-state HUD
12. Physics runs asynchronously on a background thread, decoupled from the
    render timeline (the renderer consumes published snapshots)
13. A snapshot-based electric bus that carries player input and control signals
    from the render thread into the physics solvers
14. Multi-root asset discovery and conflict resolution via `config/tawami.json`
15. Multiplayer light/position/node relay: driver clients keep physics
    authority and publish compact position, light-state and quantized node
    snapshots; observers interpolate and suspend their local simulation for
    remotely driven vehicles
16. A universal distribution jar containing both Windows x64 and Android ARM64
    Assimp natives

---

## Missing Features

1. Sound (engine, tire, and collision audio)
2. Electronic controls and driver aids (ABS, traction control, etc.)
3. An event system for interactive parts — doors cannot yet be opened or closed
4. Some vehicle models are not implemented (e.g. the steering wheel)
5. Full powertrain coverage: automatic and sequential gearbox shift logic, and
   the driveline devices that are still unhandled
6. Interaction with other Minecraft entities
7. Aerodynamics (drag, lift, downforce)
8. Gameplay systems

---

## Limitations

- Not a playable game system
- Driving is experimental and largely unpolished
- Rendering bugs may occur
- No gameplay loop
- Performance not optimized
- Multiplayer keeps the last state when a driver disconnects; door/hood latches
  and boost pressure are not synced, and lights do not light up the surroundings
- Gamepad support is untested on some PS4/DS4 hardware and drivers
- See [ZP2-CHANGELOG.md](ZP2-CHANGELOG.md) for the `0.3.1-zp2` independent-line release notes, and [CHANGELOG.md](CHANGELOG.md) for the upstream `alpha v0.2.2` notes

---

## Compatibility

Minecraft 1.21 Fabric

Other versions not tested.

---

## Development Notes

- Some code is AI-assisted
- Many code comments are in Chinese; log and error output is in English
- [Source provenance](SOURCE_PROVENANCE.md) identifies the implementations
  replaced, the inputs used for those replacements and known historical exposure.
- Architecture: [ARCHITECTURE.md](ARCHITECTURE.md)

---

## Asset Notice

The mod ships without BeamNG.drive® vehicle packs, meshes or textures.
Optional integration tests require separately supplied local data.

Tawami is an independent, unofficial Minecraft mod and interoperability
experiment. It is not approved by, endorsed by, associated with, supported by,
or connected to Mojang, Microsoft, or BeamNG GmbH. Users are responsible for
ensuring that they have the right to use any data they load.

Minecraft is a trademark of the Microsoft group of companies. BeamNG.drive® is
a registered trademark of BeamNG GmbH. All other trademarks belong to their
respective owners.

---

## License

Copyright (C) 2026 M1AO.

Tawami's original code is licensed under the [GNU GPL version 3 only](LICENSE).

Historical BeamNG source adaptations retain their previous licenses; the current
replacement code does not relicense them or erase prior source exposure. See
[Source provenance](SOURCE_PROVENANCE.md) for the replacement and historical records.

Portions derived from the Fabric Example Mod remain available under CC0 1.0.
Bundled third-party components retain their respective licenses; see
[Third-Party Notices](THIRD_PARTY_NOTICES.md) for copyright and license details.

## Optional experiments

Experiment Java and optional Gradle tasks are in the sibling `tawami-research` directory. See [research setup](docs/RESEARCH.md). Ordinary `build` and `runClient` do not require the research directory.
