# CityBuilder

A Minecraft plugin that builds roads, intersections, towers and whole city blocks with simple commands. It uses WorldEdit, so everything you build can be undone with `//undo`.

> **Alpha version:** expect bugs, and back up your world before using it.

## Features

- **Roads** that go straight or diagonally, follow the terrain, and tunnel through hills
- **Intersections** that are made automatically where roads cross, with optional crosswalks, stop lines, traffic lights and rounded corners
- **Buildings** that you save yourself and place facing the closest road
- **Towers** with any number of floors, made from a building with at least 2 floors
- **City blocks** that combine a grid of roads with buildings between them
- **Your own styles**, copied from a WorldEdit selection or written in the config

## Requirements

- Paper 26.3
- Java 25
- WorldEdit 7.4.6 or newer

Other servers, such as Spigot and Purpur, haven't been tested. Fabric, Forge and Folia aren't supported.

## Installation

1. Put WorldEdit and CityBuilder in your server's `plugins` folder.
2. Restart the server.
3. Look in the direction you want to build and run `/road city 50`.

## Commands

`<>` is required and `[]` is optional.

| Command | What it does |
|---|---|
| `/road <type> <length> [options]` | Builds a road in the direction you are looking |
| `/road remove` | Removes the road you are standing on and restores the ground |
| `/road create <name>` | Makes a road type from your WorldEdit selection |
| `/road delete <name>` | Deletes a road type |
| `/road reload` | Loads the config again |
| `/road cleardata` | Forgets where all roads are, but leaves their blocks. Can't be undone |
| `/grid <roads along x> <roads along z> <type> [options]` | Builds a grid of roads in your selection |
| `/intersection <type>` | Decorates the intersection you are standing on or near |
| `/intersection remove` | Removes the decoration |
| `/intersection create <name>` | Makes an intersection type from your selection |
| `/intersection delete <name>` | Deletes an intersection type |
| `/building save <name>` | Saves your selection as a building. The side you are looking at is its front |
| `/building <name or group:name> [base block] [options]` | Places a building in your selection |
| `/building delete <name>` | Deletes a saved building |
| `/building group add <group> <buildings> [floors:5-15]` | Adds buildings to a group |
| `/building group remove <group> <buildings>` | Removes buildings from a group |
| `/building group list` | Shows all groups |
| `/cityblock <roads along x> <roads along z> <road type> <building or group:name> [base block] [options]` | Builds a grid of roads with buildings between them |
| `/clearforest [types]` | Clears trees and plants in your selection |

### Road options

These work with `/road`, `/grid` and `/cityblock`, in any order.

| Option | What it does |
|---|---|
| `width:7` | Width of the whole road |
| `sidewalk:2` | Width of the sidewalk on each side |
| `terrain:straight` | How the road follows the ground: `straight`, `softfollow`, `hardfollow` (default), `horizontalmap` or `fullmap` |
| `objects:10` | Clears trees up to 10 blocks away. Also `alltrees`, `allleaves`, `allflowers`, `allplants` or `all` |
| `fillblock:stone,andesite` | Fills the gap below a raised road. Also `ground` or `none` |
| `tunnelwalls:glass,stone_bricks` | Walls and ceiling of tunnels, and the walls that hold back water |
| `staysundersurface:false` | Lets a road that starts underground or underwater come up. Only for `/road` |

Several blocks are mixed randomly. Write a block twice to use it more often.

### Building options

These work with `/building` and `/cityblock`.

| Option | What it does |
|---|---|
| `distance:2` | Blocks between the building and the road. Without it, the building is centered |
| `floors:10` or `floors:5-15` | Number of floors, or a random number in a range |
| `buildings:4` | Number of buildings in each block. Only for `/cityblock` |

### Examples

```
/road highway 100 terrain:softfollow objects:10
/road city 60 terrain:straight tunnelwalls:glass,deepslate_bricks
/grid 3 3 old_town objects:alltrees
/building tower stone_bricks floors:12
/cityblock 3 3 city group:towers floors:5-15 buildings:4
```

## Built-in types

- **Roads:** `city`, `city_streetlights`, `wooden`, `wooden_streetlights`, `old_town`, `highway`, `modern`
- **Intersections:** `crosswalks`, `stop_lines`, `crosswalks_stop_lines`, `rounded`, `rounded_crosswalks`, `traffic_lights`, `full`

## Permissions

All permissions are for operators by default.

| Permission | Allows |
|---|---|
| `citybuilder.road` | `/road` |
| `citybuilder.removeroad` | `/road remove` |
| `citybuilder.roadtypes` | `/road create` and `/road delete` |
| `citybuilder.reload` | `/road reload` |
| `citybuilder.cleardata` | `/road cleardata` |
| `citybuilder.grid` | `/grid` |
| `citybuilder.intersection` | `/intersection` |
| `citybuilder.intersectiontypes` | `/intersection create` and `/intersection delete` |
| `citybuilder.building` | Placing buildings with `/building` |
| `citybuilder.savebuildings` | `/building save`, `/building delete` and `/building group` |
| `citybuilder.cityblock` | `/cityblock` |
| `citybuilder.clearforest` | `/clearforest` |

## Configuration

Road types, streetlights, intersection types, size limits and default settings are in `plugins/CityBuilder/config.yml`, which explains every option. Run `/road reload` after changing it.

## Known issues

- `/road` and `/grid` replace buildings in their way without asking.
- `//undo` sometimes doesn't bring back tall grass, seagrass or mushrooms.
- `objects:all` can leave a stray log behind.
- Rounded corners and copied intersection types don't work on diagonal roads.

## Building from source

You need JDK 25.

```
./gradlew build
```

On Windows, use `.\gradlew.bat build`. The plugin is then in `build/libs`.

## AI disclosure

Most of this plugin's code and this README were written with generative AI, based on the author's ideas and in-game testing.
