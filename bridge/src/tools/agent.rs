//! Survival agent tools (stage 5): a fake player that acts like a real one.

use std::time::Duration;

use rmcp::handler::server::wrapper::Parameters;
use rmcp::model::CallToolResult;
use rmcp::{ErrorData, schemars, tool, tool_router};
use serde::{Deserialize, Serialize};
use serde_json::Value;

use super::{McServer, params};

/// Agent actions may take minutes; wait this long before returning a still-running job.
const AGENT_WAIT: Duration = Duration::from_secs(60);

#[derive(Debug, Deserialize, Serialize, schemars::JsonSchema)]
#[serde(rename_all = "camelCase")]
pub struct AgentArgs {
    /// Agent name, default "Agent".
    #[serde(skip_serializing_if = "Option::is_none")]
    pub agent: Option<String>,
}

#[derive(Debug, Deserialize, Serialize, schemars::JsonSchema)]
#[serde(rename_all = "camelCase")]
pub struct SpawnArgs {
    /// Agent name (3-16 letters, digits, _), default "Agent". The inventory is saved like a player's.
    #[serde(skip_serializing_if = "Option::is_none")]
    pub agent: Option<String>,
    /// Where to appear [x, y, z]. Default: next to the first real player.
    #[serde(skip_serializing_if = "Option::is_none")]
    pub pos: Option<[f64; 3]>,
    /// Dimension id; default "minecraft:overworld".
    #[serde(skip_serializing_if = "Option::is_none")]
    pub dimension: Option<String>,
    /// "survival" (default), "creative", "adventure" or "spectator".
    #[serde(skip_serializing_if = "Option::is_none")]
    pub game_mode: Option<String>,
}

#[derive(Debug, Deserialize, Serialize, schemars::JsonSchema)]
#[serde(rename_all = "camelCase")]
pub struct GotoArgs {
    #[serde(skip_serializing_if = "Option::is_none")]
    pub agent: Option<String>,
    /// Target feet position [x, y, z].
    pub pos: [i32; 3],
    /// How close is close enough, in blocks (default 1).
    #[serde(skip_serializing_if = "Option::is_none")]
    pub range: Option<f64>,
    /// Let it dig through blocks that are in the way (needs suitable tools for speed). Default false.
    #[serde(skip_serializing_if = "Option::is_none")]
    pub dig: Option<bool>,
    /// Seconds to wait for the job before returning a still-running job (default 60, max 600).
    #[serde(skip_serializing_if = "Option::is_none")]
    pub wait_seconds: Option<u64>,
}

#[derive(Debug, Deserialize, Serialize, schemars::JsonSchema)]
#[serde(rename_all = "camelCase")]
pub struct PosArgs {
    #[serde(skip_serializing_if = "Option::is_none")]
    pub agent: Option<String>,
    /// Block position [x, y, z].
    pub pos: [i32; 3],
}

#[derive(Debug, Deserialize, Serialize, schemars::JsonSchema)]
#[serde(rename_all = "camelCase")]
pub struct CollectArgs {
    #[serde(skip_serializing_if = "Option::is_none")]
    pub agent: Option<String>,
    /// Search radius around the agent, default 8 (max 32).
    #[serde(skip_serializing_if = "Option::is_none")]
    pub radius: Option<f64>,
    /// Dig a way to items it cannot walk to (e.g. drops left in a hole in a wall). Default false.
    #[serde(skip_serializing_if = "Option::is_none")]
    pub dig: Option<bool>,
    /// Seconds to wait for the job before returning a still-running job (default 60, max 600).
    #[serde(skip_serializing_if = "Option::is_none")]
    pub wait_seconds: Option<u64>,
}

#[derive(Debug, Deserialize, Serialize, schemars::JsonSchema)]
#[serde(rename_all = "camelCase")]
pub struct PlaceArgs {
    #[serde(skip_serializing_if = "Option::is_none")]
    pub agent: Option<String>,
    /// Where to place [x, y, z].
    pub pos: [i32; 3],
    /// Block state, e.g. "minecraft:crafting_table" or "minecraft:oak_stairs[facing=east]". The matching item must be in the inventory.
    pub block: String,
}

#[derive(Debug, Deserialize, Serialize, schemars::JsonSchema)]
#[serde(rename_all = "camelCase")]
pub struct ItemCountArgs {
    #[serde(skip_serializing_if = "Option::is_none")]
    pub agent: Option<String>,
    /// Item id, e.g. "minecraft:oak_planks".
    pub item: String,
    /// How many (default 1).
    #[serde(skip_serializing_if = "Option::is_none")]
    pub count: Option<u32>,
}

#[derive(Debug, Deserialize, Serialize, schemars::JsonSchema)]
#[serde(rename_all = "camelCase")]
pub struct GatherArgs {
    #[serde(skip_serializing_if = "Option::is_none")]
    pub agent: Option<String>,
    /// Item to end up with, e.g. "minecraft:oak_log" or "minecraft:cobblestone".
    pub item: String,
    /// Target count in the inventory (items already held count), default 1.
    #[serde(skip_serializing_if = "Option::is_none")]
    pub count: Option<u32>,
    /// Search radius around the agent, default 24 (max 48).
    #[serde(skip_serializing_if = "Option::is_none")]
    pub radius: Option<u32>,
    /// Seconds to wait for the job before returning a still-running job (default 60, max 600).
    #[serde(skip_serializing_if = "Option::is_none")]
    pub wait_seconds: Option<u64>,
}

#[derive(Debug, Deserialize, Serialize, schemars::JsonSchema)]
#[serde(rename_all = "camelCase")]
pub struct EquipArgs {
    #[serde(skip_serializing_if = "Option::is_none")]
    pub agent: Option<String>,
    /// Item id from the inventory, e.g. "minecraft:wooden_pickaxe".
    pub item: String,
    /// "mainhand" (default), "offhand", "head", "chest", "legs" or "feet".
    #[serde(skip_serializing_if = "Option::is_none")]
    pub slot: Option<String>,
}

#[derive(Debug, Deserialize, Serialize, schemars::JsonSchema)]
#[serde(rename_all = "camelCase")]
pub struct BuildArgs {
    #[serde(skip_serializing_if = "Option::is_none")]
    pub agent: Option<String>,
    /// Blueprint JSON (palette + layers). Give this, `name` or `schematic`.
    #[serde(skip_serializing_if = "Option::is_none")]
    pub blueprint: Option<Value>,
    /// Saved blueprint name.
    #[serde(skip_serializing_if = "Option::is_none")]
    pub name: Option<String>,
    /// WorldEdit schematic file name (needs WorldEdit).
    #[serde(skip_serializing_if = "Option::is_none")]
    pub schematic: Option<String>,
    /// World position of the blueprint's minimum corner.
    #[serde(skip_serializing_if = "Option::is_none")]
    pub origin: Option<[i32; 3]>,
    /// 0/90/180/270 clockwise from above.
    #[serde(skip_serializing_if = "Option::is_none")]
    pub rotation: Option<i32>,
    /// "none", "x" or "z".
    #[serde(skip_serializing_if = "Option::is_none")]
    pub mirror: Option<String>,
    /// First mine everything standing where the blueprint has air (terrain bumps, grass inside a
    /// house), top-down. Needs a blueprint that includes air. Default false.
    #[serde(skip_serializing_if = "Option::is_none")]
    pub clear_air: Option<bool>,
    /// Block to fill the gap under the blueprint's lowest blocks down to the ground with (a
    /// foundation on a slope), e.g. "minecraft:cobblestone". Counted in the materials.
    #[serde(skip_serializing_if = "Option::is_none")]
    pub fill_below: Option<String>,
    /// How deep the foundation may go (default 8, max 16).
    #[serde(skip_serializing_if = "Option::is_none")]
    pub fill_depth: Option<u32>,
    /// Seconds to wait for the job before returning a still-running job (default 60, max 600).
    #[serde(skip_serializing_if = "Option::is_none")]
    pub wait_seconds: Option<u64>,
}

#[derive(Debug, Deserialize, Serialize, schemars::JsonSchema)]
#[serde(rename_all = "camelCase")]
pub struct WatchArgs {
    /// Agent to watch, default "Agent".
    #[serde(skip_serializing_if = "Option::is_none")]
    pub agent: Option<String>,
    /// Real player who watches; default the first real player online.
    #[serde(skip_serializing_if = "Option::is_none")]
    pub player: Option<String>,
    /// true: stop watching, restore the player's game mode and position.
    #[serde(skip_serializing_if = "Option::is_none")]
    pub stop: Option<bool>,
}

#[derive(Debug, Deserialize, Serialize, schemars::JsonSchema)]
#[serde(rename_all = "camelCase")]
pub struct AttackArgs {
    #[serde(skip_serializing_if = "Option::is_none")]
    pub agent: Option<String>,
    /// Entity type to hunt, e.g. "minecraft:cow" or "minecraft:zombie"; default "hostile" (any hostile mob).
    #[serde(skip_serializing_if = "Option::is_none")]
    pub target: Option<String>,
    /// Exactly this entity (an id from agent_look) instead of `target`.
    #[serde(skip_serializing_if = "Option::is_none")]
    pub entity_id: Option<i32>,
    /// How many to kill (default 1).
    #[serde(skip_serializing_if = "Option::is_none")]
    pub count: Option<u32>,
    /// Search radius, default 16 (max 32). Only mobs in line of sight are picked.
    #[serde(skip_serializing_if = "Option::is_none")]
    pub radius: Option<f64>,
    /// Pick up the drops afterwards (default true).
    #[serde(skip_serializing_if = "Option::is_none")]
    pub collect: Option<bool>,
    /// Seconds to wait for the job before returning a still-running job (default 60, max 600).
    #[serde(skip_serializing_if = "Option::is_none")]
    pub wait_seconds: Option<u64>,
}

#[derive(Debug, Deserialize, Serialize, schemars::JsonSchema)]
#[serde(rename_all = "camelCase")]
pub struct EatArgs {
    #[serde(skip_serializing_if = "Option::is_none")]
    pub agent: Option<String>,
    /// Food item to eat. Default: the best-fitting food without side effects.
    #[serde(skip_serializing_if = "Option::is_none")]
    pub item: Option<String>,
    /// Eat at most this many items (default 16); stops when full anyway.
    #[serde(skip_serializing_if = "Option::is_none")]
    pub max: Option<u32>,
}

#[derive(Debug, Deserialize, Serialize, schemars::JsonSchema)]
#[serde(rename_all = "camelCase")]
pub struct SleepArgs {
    #[serde(skip_serializing_if = "Option::is_none")]
    pub agent: Option<String>,
    /// Bed position (either half). Default: the nearest free bed within 16 blocks.
    #[serde(skip_serializing_if = "Option::is_none")]
    pub pos: Option<[i32; 3]>,
    /// Seconds to wait for the job before returning a still-running job (default 60, max 600).
    #[serde(skip_serializing_if = "Option::is_none")]
    pub wait_seconds: Option<u64>,
}

#[derive(Debug, Deserialize, Serialize, schemars::JsonSchema)]
#[serde(rename_all = "camelCase")]
pub struct ContainerArgs {
    #[serde(skip_serializing_if = "Option::is_none")]
    pub agent: Option<String>,
    /// Container block: chest (double chests count as one), barrel, shulker box, furnace, hopper...
    pub pos: [i32; 3],
    /// "list" (default), "deposit" or "withdraw".
    #[serde(skip_serializing_if = "Option::is_none")]
    pub action: Option<String>,
    /// What to move: [{"item":"minecraft:cobblestone","count":32}] or plain ids ("minecraft:coal") for all of it.
    #[serde(skip_serializing_if = "Option::is_none")]
    pub items: Option<Vec<Value>>,
    /// Move everything instead (deposit keeps tools, weapons, armor and food).
    #[serde(skip_serializing_if = "Option::is_none")]
    pub all: Option<bool>,
}

#[derive(Debug, Deserialize, Serialize, schemars::JsonSchema)]
#[serde(rename_all = "camelCase")]
pub struct SmeltArgs {
    #[serde(skip_serializing_if = "Option::is_none")]
    pub agent: Option<String>,
    /// Furnace, smoker or blast furnace position.
    pub pos: [i32; 3],
    /// Input item, e.g. "minecraft:raw_iron".
    pub item: String,
    /// How many (default 1, max 64).
    #[serde(skip_serializing_if = "Option::is_none")]
    pub count: Option<u32>,
    /// Fuel item; default: coal/charcoal if it has some, else the longest-burning other fuel (not tools).
    #[serde(skip_serializing_if = "Option::is_none")]
    pub fuel: Option<String>,
    /// Wait for the output and take it (default true). 10 s per item in a furnace, 5 s in smoker/blast furnace.
    #[serde(skip_serializing_if = "Option::is_none")]
    pub wait: Option<bool>,
    /// Seconds to wait for the job before returning a still-running job (default 60, max 600).
    #[serde(skip_serializing_if = "Option::is_none")]
    pub wait_seconds: Option<u64>,
}

#[derive(Debug, Deserialize, Serialize, schemars::JsonSchema)]
#[serde(rename_all = "camelCase")]
pub struct LookArgs {
    #[serde(skip_serializing_if = "Option::is_none")]
    pub agent: Option<String>,
    /// How far to look, default 16 (4-32).
    #[serde(skip_serializing_if = "Option::is_none")]
    pub radius: Option<u32>,
    /// Only report these blocks, e.g. ["minecraft:iron_ore","minecraft:deepslate_iron_ore"]. Default: ores, logs,
    /// beds, workstations, chests, water, lava, sand, gravel, clay, crops.
    #[serde(skip_serializing_if = "Option::is_none")]
    pub blocks: Option<Vec<String>>,
}

#[derive(Debug, Deserialize, Serialize, schemars::JsonSchema)]
#[serde(rename_all = "camelCase")]
pub struct ReflexArgs {
    #[serde(skip_serializing_if = "Option::is_none")]
    pub agent: Option<String>,
    /// Hit back at mobs that attack it (default on).
    #[serde(skip_serializing_if = "Option::is_none")]
    pub auto_defend: Option<bool>,
    /// Eat when hungry (default on).
    #[serde(skip_serializing_if = "Option::is_none")]
    pub auto_eat: Option<bool>,
    /// Food level (0-19) at or below which it eats; default 14.
    #[serde(skip_serializing_if = "Option::is_none")]
    pub eat_below: Option<u32>,
    /// A running job stops (fails with a reason) when health drops to this or below while hostile
    /// mobs are close; default 6, 0 = never.
    #[serde(skip_serializing_if = "Option::is_none")]
    pub stop_jobs_below_health: Option<u32>,
}

#[derive(Debug, Deserialize, Serialize, schemars::JsonSchema)]
#[serde(rename_all = "camelCase")]
pub struct UseItemArgs {
    #[serde(skip_serializing_if = "Option::is_none")]
    pub agent: Option<String>,
    /// Item to hold first, e.g. "minecraft:iron_hoe", "minecraft:bucket", "minecraft:wheat". Default: what it holds.
    #[serde(skip_serializing_if = "Option::is_none")]
    pub item: Option<String>,
    /// Block to right-click [x, y, z] (with `face`). Omit both pos and entity to use the item in the air.
    #[serde(skip_serializing_if = "Option::is_none")]
    pub pos: Option<[i32; 3]>,
    /// Face of the block that is clicked: "up" (default), "down", "north", "south", "east", "west".
    #[serde(skip_serializing_if = "Option::is_none")]
    pub face: Option<String>,
    /// Entity id (from agent_look) to right-click.
    #[serde(skip_serializing_if = "Option::is_none")]
    pub entity_id: Option<i32>,
    /// Entity type instead of an id: the nearest one within 16 blocks (adults that can breed first),
    /// e.g. "minecraft:cow".
    #[serde(skip_serializing_if = "Option::is_none")]
    pub entity: Option<String>,
    /// Sneak while clicking (place against a chest without opening it, etc.). Default false.
    #[serde(skip_serializing_if = "Option::is_none")]
    pub sneak: Option<bool>,
    /// Seconds to wait for the job before returning a still-running job (default 60, max 600).
    #[serde(skip_serializing_if = "Option::is_none")]
    pub wait_seconds: Option<u64>,
}

#[derive(Debug, Deserialize, Serialize, schemars::JsonSchema)]
#[serde(rename_all = "camelCase")]
pub struct TunnelArgs {
    #[serde(skip_serializing_if = "Option::is_none")]
    pub agent: Option<String>,
    /// "north", "south", "east" or "west".
    pub direction: String,
    /// Steps (blocks forward), default 8, max 64.
    #[serde(skip_serializing_if = "Option::is_none")]
    pub length: Option<u32>,
    /// "level" (1x2 tunnel, default), "down" or "up" (a staircase, one block down/up per step).
    #[serde(skip_serializing_if = "Option::is_none")]
    pub mode: Option<String>,
    /// Fill holes in the floor with cobblestone, dirt and the like from the inventory (default true).
    #[serde(skip_serializing_if = "Option::is_none")]
    pub fill: Option<bool>,
    /// Mine ores next to the tunnel (and their veins, within reach) and pick up the drops (default true).
    #[serde(skip_serializing_if = "Option::is_none")]
    pub mine_ores: Option<bool>,
    /// Seconds to wait for the job before returning a still-running job (default 60, max 600).
    #[serde(skip_serializing_if = "Option::is_none")]
    pub wait_seconds: Option<u64>,
}

/// Forwards an agent job, waiting `waitSeconds` (taken out of the params) or the default.
fn split_wait(mut v: Value) -> (Value, Duration) {
    let wait = v
        .as_object_mut()
        .and_then(|o| o.remove("waitSeconds"))
        .and_then(|w| w.as_u64())
        .map(|s| Duration::from_secs(s.min(600)))
        .unwrap_or(AGENT_WAIT);
    (v, wait)
}

#[tool_router(router = agent_router, vis = "pub(super)")]
impl McServer {
    #[tool(description = "Survival agent: spawn a fake player that acts like a real one: it walks, mines with \
tools, picks up items, places blocks from its inventory and crafts. Use the agent_* tools to play survival without \
god-mode building tools. Spawning an existing agent just moves it; spawning a dead one revives it under the same \
name (at its bed if it slept in one, unless pos is given; dropped items stay where it died). It is placed on safe \
ground near pos (default: next to the first real player, not on tree tops). Returns its state.")]
    async fn agent_spawn(&self, Parameters(args): Parameters<SpawnArgs>) -> Result<CallToolResult, ErrorData> {
        Ok(self.forward("agent.spawn", params(&args)).await)
    }

    #[tool(description = "Survival agent: remove the agent from the world (its inventory is saved for next time).")]
    async fn agent_despawn(&self, Parameters(args): Parameters<AgentArgs>) -> Result<CallToolResult, ErrorData> {
        Ok(self.forward("agent.despawn", params(&args)).await)
    }

    #[tool(description = "Survival agent: position, health, food, game mode, held item, main inventory totals, \
equipment (armor, offhand), reflexes (what a reflex is doing or last gave up on), recentEvents (hurt by what, \
tools that broke, fights, deaths), lastDeath (cause, killer, place) and the job it is busy with. Works while dead.")]
    async fn agent_state(&self, Parameters(args): Parameters<AgentArgs>) -> Result<CallToolResult, ErrorData> {
        Ok(self.forward("agent.getState", params(&args)).await)
    }

    #[tool(description = "Survival agent: walk to a position using A* pathfinding (walks, jumps up 1 block, drops \
3 blocks, more when healthy (8 at full health), opens doors and fence gates, pushes through leaves; does not swim \
or build bridges; digs through other blocks only with dig: true, including down into caves). Far or hard goals \
are approached in stages. Fails with a reason and the closest reachable position. \
Example: {\"pos\":[120,64,-30],\"dig\":true}")]
    async fn agent_goto(&self, Parameters(args): Parameters<GotoArgs>) -> Result<CallToolResult, ErrorData> {
        Ok({ let (v, wait) = split_wait(params(&args)); self.forward_job_waiting("agent.goto", v, wait).await })
    }

    #[tool(description = "Survival agent: walk within reach of a block and break it with the best tool in the \
inventory, taking as long as a player would. Drops fall on the ground: follow with agent_collect. \
Warns if the block drops nothing without the right tool (e.g. stone without a pickaxe).")]
    async fn agent_mine(&self, Parameters(args): Parameters<PosArgs>) -> Result<CallToolResult, ErrorData> {
        Ok({ let (v, wait) = split_wait(params(&args)); self.forward_job_waiting("agent.mineBlock", v, wait).await })
    }

    #[tool(description = "Survival agent: walk to dropped items nearby and pick them up (dig: true digs a way \
to items it cannot walk to). Returns what was collected and how many items were unreachable.")]
    async fn agent_collect(&self, Parameters(args): Parameters<CollectArgs>) -> Result<CallToolResult, ErrorData> {
        Ok({ let (v, wait) = split_wait(params(&args)); self.forward_job_waiting("agent.collectItems", v, wait).await })
    }

    #[tool(description = "Survival agent: walk within reach and place one block from its inventory like a \
player: it sneaks and right-clicks a face of a neighbouring block so the game places it (beds and doors whole, a \
torch on a wall when it cannot stand). Needs a solid neighbour; the requested orientation is kept. \
Example: {\"pos\":[10,64,5],\"block\":\"minecraft:oak_door[facing=north,half=lower]\"}")]
    async fn agent_place_block(&self, Parameters(args): Parameters<PlaceArgs>) -> Result<CallToolResult, ErrorData> {
        Ok({ let (v, wait) = split_wait(params(&args)); self.forward_job_waiting("agent.placeBlock", v, wait).await })
    }

    #[tool(description = "Survival agent: craft an item from the inventory using the game's recipes (instant). \
Recipes bigger than 2x2 (e.g. pickaxes) need a crafting table within reach. Reports what is missing. \
Example: {\"item\":\"minecraft:oak_planks\",\"count\":12} (one log makes 4).")]
    async fn agent_craft(&self, Parameters(args): Parameters<ItemCountArgs>) -> Result<CallToolResult, ErrorData> {
        Ok(self.forward("agent.craft", params(&args)).await)
    }

    #[tool(description = "Survival agent: put an inventory item in the hand or an armor slot. Mining picks the best \
tool automatically, so this is mainly for armor or holding something specific.")]
    async fn agent_equip(&self, Parameters(args): Parameters<EquipArgs>) -> Result<CallToolResult, ErrorData> {
        Ok(self.forward("agent.equip", params(&args)).await)
    }

    #[tool(description = "Survival agent: get N of an item by finding nearby blocks that drop it (by the loot \
tables, with the agent's tools), mining them and collecting the drops (digging to drops it cannot walk to), until \
the inventory holds `count`. Skips blocks next to lava and gives up on a block (and its neighbours) after 30 s. \
E.g. oak_log from trees, cobblestone from stone (needs a pickaxe). Long-running: may return state \"running\"; \
poll job_status (result.step, recent, events show what it is doing). Keep the radius small in caves. \
Example: {\"item\":\"minecraft:cobblestone\",\"count\":10}")]
    async fn agent_gather(&self, Parameters(args): Parameters<GatherArgs>) -> Result<CallToolResult, ErrorData> {
        Ok({ let (v, wait) = split_wait(params(&args)); self.forward_job_waiting("agent.gather", v, wait).await })
    }

    #[tool(description = "Survival agent: build a blueprint (as in place_blueprint) by hand, block by block from the \
inventory, bottom-up, mining anything in the way. Blocks are placed like a player places them (right-clicking a \
neighbour, so beds and doors come out whole); blueprint air is skipped unless clearAir is set (then whatever stands \
there is mined first). fillBelow builds a foundation under it down to the ground on a slope. If materials are \
missing it fails immediately with the list of missing items and counts. Long: use waitSeconds or poll job_status.")]
    async fn agent_build(&self, Parameters(args): Parameters<BuildArgs>) -> Result<CallToolResult, ErrorData> {
        Ok({ let (v, wait) = split_wait(params(&args)); self.forward_job_waiting("agent.buildBlueprint", v, wait).await })
    }

    #[tool(description = "Let a real player watch the agent: puts them in spectator mode looking through the \
agent's eyes (vanilla spectating). Shift leaves the view; {\"stop\":true} restores their game mode and position (a \
spectator who did not start with agent_watch gets their previous game mode back, on safe ground where they are). \
Spectators do not count for sleeping, so the agent can sleep through the night alone.")]
    async fn agent_watch(&self, Parameters(args): Parameters<WatchArgs>) -> Result<CallToolResult, ErrorData> {
        Ok(self.forward("agent.watch", params(&args)).await)
    }

    #[tool(description = "Survival agent: what the agent itself can see, without x-ray: its senses (health, food, \
light, biome, block underfoot), time and weather, entities in line of sight (id, type, distance, hostile, \
targetingAgent; ids work with agent_attack), notable blocks that are actually visible (a few nearest positions \
per type), and the ground right around it. Use this instead of god-mode reads for fair survival play.")]
    async fn agent_look(&self, Parameters(args): Parameters<LookArgs>) -> Result<CallToolResult, ErrorData> {
        Ok(self.forward("agent.look", params(&args)).await)
    }

    #[tool(description = "Survival agent: hunt and kill mobs in melee with the best weapon (attack cooldown, reach \
and line of sight as for a player), then pick up the drops. Default target: the nearest hostile mob. Never \
attacks players. Example: {\"target\":\"minecraft:cow\",\"count\":2}")]
    async fn agent_attack(&self, Parameters(args): Parameters<AttackArgs>) -> Result<CallToolResult, ErrorData> {
        Ok({ let (v, wait) = split_wait(params(&args)); self.forward_job_waiting("agent.attack", v, wait).await })
    }

    #[tool(description = "Survival agent: eat until full (1.6 s per item). Without item it picks food with no side \
effects that wastes the least. The agent also eats by itself when hungry (see agent_reflexes).")]
    async fn agent_eat(&self, Parameters(args): Parameters<EatArgs>) -> Result<CallToolResult, ErrorData> {
        Ok({ let (v, wait) = split_wait(params(&args)); self.forward_job_waiting("agent.eat", v, wait).await })
    }

    #[tool(description = "Survival agent: walk to a bed and sleep (sets the respawn point). Works at night or in a \
thunderstorm with no monsters near; finishes when it wakes up in the morning. In multiplayer the night only \
passes when enough real players sleep too (spectators don't count).")]
    async fn agent_sleep(&self, Parameters(args): Parameters<SleepArgs>) -> Result<CallToolResult, ErrorData> {
        Ok({ let (v, wait) = split_wait(params(&args)); self.forward_job_waiting("agent.sleep", v, wait).await })
    }

    #[tool(description = "Survival agent: walk to a chest/barrel/shulker box/furnace and list, deposit or withdraw \
items. Returns what moved, the container contents and the agent's inventory. \
Example: {\"pos\":[10,64,5],\"action\":\"deposit\",\"all\":true}")]
    async fn agent_container(&self, Parameters(args): Parameters<ContainerArgs>) -> Result<CallToolResult, ErrorData> {
        Ok({ let (v, wait) = split_wait(params(&args)); self.forward_job_waiting("agent.container", v, wait).await })
    }

    #[tool(description = "Survival agent: smelt or cook in a furnace, smoker or blast furnace: puts in the input and \
just enough fuel, waits and takes the output (with experience). Long: may return state \"running\"; poll \
job_status. Example: {\"pos\":[10,64,5],\"item\":\"minecraft:raw_iron\",\"count\":8}")]
    async fn agent_smelt(&self, Parameters(args): Parameters<SmeltArgs>) -> Result<CallToolResult, ErrorData> {
        Ok({ let (v, wait) = split_wait(params(&args)); self.forward_job_waiting("agent.smelt", v, wait).await })
    }

    #[tool(description = "Survival agent: turn its reflexes on or off. With autoDefend it hits back at mobs that \
attack it (giving up after 2 s out of sight or 8 s without being able to hit it); with autoEat it eats when the \
food level drops to eatBelow. While a reflex acts, the running job pauses and then continues. A job also stops \
when health falls to stopJobsBelowHealth with hostile mobs close. Returns the settings.")]
    async fn agent_reflexes(&self, Parameters(args): Parameters<ReflexArgs>) -> Result<CallToolResult, ErrorData> {
        Ok(self.forward("agent.setReflexes", params(&args)).await)
    }

    #[tool(description = "Survival agent: right-click with an item like a player, using the game's own \
interaction (anything a player can do with a right-click). On a block (pos + face): a hoe tills dirt or grass \
(face up), an empty bucket scoops water or lava (pos = the source block), a full bucket pours (click the block \
next to the target cell, e.g. the floor below it with face up), flint and steel lights a fire or a nether portal, \
bone meal grows crops, seeds and saplings are planted, shears, levers, buttons, doors, crops... On an entity \
(entityId from agent_look, or entity = a type for the nearest): feed and breed animals (wheat for cows and sheep, \
seeds for chickens, carrots for pigs), shear sheep, milk a cow with a bucket, use a lead or name tag. Without \
either it uses the item in the air (e.g. throw an ender pearl). Walks within reach first. Returns the block \
before/after (and the cell in front of the face) and the hand item before/after; fails with a hint when nothing \
happened. Example: {\"item\":\"minecraft:wooden_hoe\",\"pos\":[10,63,5]}")]
    async fn agent_use_item(&self, Parameters(args): Parameters<UseItemArgs>) -> Result<CallToolResult, ErrorData> {
        let (v, wait) = split_wait(params(&args));
        Ok(self.forward_job_waiting("agent.useItem", v, wait).await)
    }

    #[tool(description = "Survival agent: dig a straight tunnel (1 wide, 2 high) or a staircase down/up from where \
it stands, like a player: breaks each step with the best tool, fills holes in the floor from the inventory and \
walks on. Mines the ores next to the tunnel as it passes (also when walking back through a tunnel already \
dug), following veins within reach, and picks up the drops; ores next to water or lava or needing a better \
pickaxe are left. Much faster than agent_goto with dig for straight lines. Stops early (not an error) before opening into \
water or lava or at a hole it cannot fill, with `stopped` saying why. Returns steps, blocks dug, the end position \
oresMined, and oresSeen (ores still in the walls, with positions and why each was left). Example: \
{\"direction\":\"north\",\"length\":20,\"mode\":\"down\"}")]
    async fn agent_tunnel(&self, Parameters(args): Parameters<TunnelArgs>) -> Result<CallToolResult, ErrorData> {
        let (v, wait) = split_wait(params(&args));
        Ok(self.forward_job_waiting("agent.tunnel", v, wait).await)
    }
}
