package dev.haochen.mcmcp.api;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.haochen.mcmcp.McMcpMod;
import dev.haochen.mcmcp.Services;
import dev.haochen.mcmcp.agent.AgentManager;
import dev.haochen.mcmcp.agent.AgentPlayer;
import dev.haochen.mcmcp.agent.AttackTask;
import dev.haochen.mcmcp.agent.ContainerTask;
import dev.haochen.mcmcp.agent.EatTask;
import dev.haochen.mcmcp.agent.Perception;
import dev.haochen.mcmcp.agent.Reflexes;
import dev.haochen.mcmcp.agent.SleepTask;
import dev.haochen.mcmcp.agent.SmeltTask;
import dev.haochen.mcmcp.agent.BuildTask;
import dev.haochen.mcmcp.agent.CollectTask;
import dev.haochen.mcmcp.agent.Crafting;
import dev.haochen.mcmcp.agent.GatherTask;
import dev.haochen.mcmcp.agent.GotoTask;
import dev.haochen.mcmcp.agent.Inventories;
import dev.haochen.mcmcp.agent.MineTask;
import dev.haochen.mcmcp.agent.Pathfinder;
import dev.haochen.mcmcp.agent.PlaceTask;
import dev.haochen.mcmcp.net.RpcDispatcher;
import dev.haochen.mcmcp.net.RpcException;
import dev.haochen.mcmcp.world.Blocks;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * Survival-mode agent (stage 5): a fake player that walks, mines, collects, places and crafts
 * like a player. Long actions are parallel jobs; the agent's own state never uses god-mode tools.
 * All handlers run on the server thread. Every method takes {@code agent} (name, default "Agent").
 */
public final class AgentApi {
	private AgentApi() {
	}

	public static void register(RpcDispatcher d) {
		d.onMainThread("agent.spawn", AgentApi::spawn);
		d.onMainThread("agent.despawn", (server, p) -> {
			AgentManager m = McMcpMod.services().agents();
			AgentPlayer a = m.find(name(p));
			if (a == null) {
				throw Params.invalid("no agent named " + name(p));
			}
			m.despawn(a);
			JsonObject o = new JsonObject();
			o.addProperty("despawned", name(p));
			return o;
		});
		d.onMainThread("agent.getState", (server, p) -> {
			AgentPlayer a = agents().find(name(p));
			if (a == null) {
				throw Params.invalid("no agent named " + name(p) + "; call agent_spawn first");
			}
			return agents().state(a);
		});
		d.onMainThread("agent.goto", (server, p) -> {
			BlockPos target = Params.pos(p, "pos");
			double range = Params.number(p, "range", 1);
			boolean dig = Params.bool(p, "dig", false);
			AgentPlayer a = agent(p);
			return start(a, "agent.goto", "go to " + target.toShortString(),
					new GotoTask(a, Pathfinder.near(target, range), target.toShortString(), dig), 300);
		});
		d.onMainThread("agent.mineBlock", (server, p) -> {
			BlockPos pos = Params.pos(p, "pos");
			AgentPlayer a = agent(p);
			return start(a, "agent.mineBlock", "mine " + pos.toShortString(), new MineTask(a, pos, Params.bool(p, "dig", true)), 120);
		});
		d.onMainThread("agent.collectItems", (server, p) -> {
			double radius = Math.min(32, Params.number(p, "radius", 8));
			AgentPlayer a = agent(p);
			return start(a, "agent.collectItems", "collect items within " + radius, new CollectTask(a, radius, new java.util.HashSet<>(), Params.bool(p, "dig", false)), 180);
		});
		d.onMainThread("agent.placeBlock", (server, p) -> {
			BlockPos pos = Params.pos(p, "pos");
			BlockState state = McMcpMod.services().guard().block(Params.string(p, "block"));
			AgentPlayer a = agent(p);
			if (Inventories.count(a.getInventory(), state.getBlock().asItem()) == 0) {
				throw Params.invalid("the agent has no " + Inventories.id(state.getBlock().asItem()));
			}
			return start(a, "agent.placeBlock", "place " + Blocks.id(state) + " at " + pos.toShortString(),
					new PlaceTask(a, pos, state), 120);
		});
		d.onMainThread("agent.craft", (server, p) -> {
			AgentPlayer a = agent(p);
			requireIdle(a);
			return Crafting.craft(a, Inventories.item(Params.string(p, "item")), Math.max(1, Params.integer(p, "count", 1)));
		});
		d.onMainThread("agent.equip", AgentApi::equip);
		d.onMainThread("agent.gather", (server, p) -> {
			Item item = Inventories.item(Params.string(p, "item"));
			int count = Math.max(1, Params.integer(p, "count", 1));
			int radius = Math.min(48, Math.max(4, Params.integer(p, "radius", 24)));
			AgentPlayer a = agent(p);
			return start(a, "agent.gather", "gather " + count + " " + Inventories.id(item),
					new GatherTask(a, item, count, radius), 1200);
		});
		d.onMainThread("agent.buildBlueprint", (server, p) -> {
			AgentPlayer a = agent(p);
			Plan plan = BlueprintApi.plan(server, p);
			BuildTask.Options options = new BuildTask.Options();
			options.clearAir = Params.bool(p, "clearAir", false);
			if (Params.has(p, "fillBelow")) {
				options.fillBelow = McMcpMod.services().guard().block(Params.string(p, "fillBelow"));
				options.fillDepth = Math.max(1, Math.min(16, Params.integer(p, "fillDepth", 8)));
			}
			Map<Item, Integer> missing = BuildTask.missingMaterials(a, plan.blocks(), options);
			if (!missing.isEmpty()) {
				JsonArray list = new JsonArray();
				missing.forEach((item, n) -> {
					JsonObject o = new JsonObject();
					o.addProperty("item", Inventories.id(item));
					o.addProperty("missing", n);
					list.add(o);
				});
				JsonObject data = new JsonObject();
				data.add("missing", list);
				throw new RpcException(RpcException.INVALID_PARAMS, "not enough materials in the agent's inventory", data);
			}
			return start(a, "agent.buildBlueprint", plan.description(), new BuildTask(a, plan.blocks(), options), 1800);
		});
		d.onMainThread("agent.attack", (server, p) -> {
			AgentPlayer a = agent(p);
			int entityId = Params.integer(p, "entityId", -1);
			EntityType<?> type = null;
			String target = Params.string(p, "target", "hostile");
			if (entityId < 0 && !target.equals("hostile")) {
				ResourceLocation rl = ResourceLocation.tryParse(target);
				type = rl == null ? null : BuiltInRegistries.ENTITY_TYPE.getOptional(rl).orElse(null);
				if (type == null) {
					throw Params.invalid("unknown entity type: " + target + " (use e.g. minecraft:zombie, minecraft:cow, or \"hostile\")");
				}
				if (type == EntityType.PLAYER) {
					throw Params.invalid("the agent does not attack players");
				}
			}
			int count = Math.max(1, Params.integer(p, "count", 1));
			double radius = Math.min(32, Math.max(2, Params.number(p, "radius", 16)));
			String what = entityId >= 0 ? "entity " + entityId : count + " " + target;
			return start(a, "agent.attack", "attack " + what,
					new AttackTask(a, type, entityId, count, radius, Params.bool(p, "collect", true)), 300);
		});
		d.onMainThread("agent.eat", (server, p) -> {
			AgentPlayer a = agent(p);
			Item item = Params.has(p, "item") ? Inventories.item(Params.string(p, "item")) : null;
			return start(a, "agent.eat", "eat", new EatTask(a, item, Math.max(1, Params.integer(p, "max", 16))), 120);
		});
		d.onMainThread("agent.sleep", (server, p) -> {
			AgentPlayer a = agent(p);
			BlockPos bed = Params.has(p, "pos") ? Params.pos(p, "pos") : null;
			return start(a, "agent.sleep", "sleep", new SleepTask(a, bed), 180);
		});
		d.onMainThread("agent.container", (server, p) -> {
			AgentPlayer a = agent(p);
			BlockPos pos = Params.pos(p, "pos");
			ContainerTask.Action action;
			try {
				action = ContainerTask.Action.valueOf(Params.string(p, "action", "list").toUpperCase(java.util.Locale.ROOT));
			} catch (IllegalArgumentException e) {
				throw Params.invalid("action must be list, deposit or withdraw");
			}
			boolean all = Params.bool(p, "all", false);
			Map<Item, Integer> items = new LinkedHashMap<>();
			if (Params.has(p, "items")) {
				for (var e : Params.array(p, "items")) {
					if (e.isJsonPrimitive()) {
						items.put(Inventories.item(e.getAsString()), -1);
					} else {
						JsonObject o = e.getAsJsonObject();
						items.put(Inventories.item(Params.string(o, "item")), Params.integer(o, "count", -1));
					}
				}
			}
			if (action != ContainerTask.Action.LIST && items.isEmpty() && !all) {
				throw Params.invalid("give items ([{\"item\":..., \"count\":...}] or item ids for all of each) or all: true");
			}
			return start(a, "agent.container", action.name().toLowerCase(java.util.Locale.ROOT) + " at " + pos.toShortString(),
					new ContainerTask(a, pos, action, items, all), 120);
		});
		d.onMainThread("agent.smelt", (server, p) -> {
			AgentPlayer a = agent(p);
			BlockPos pos = Params.pos(p, "pos");
			Item item = Inventories.item(Params.string(p, "item"));
			Item fuel = Params.has(p, "fuel") ? Inventories.item(Params.string(p, "fuel")) : null;
			int count = Math.max(1, Math.min(64, Params.integer(p, "count", 1)));
			return start(a, "agent.smelt", "smelt " + count + " " + Inventories.id(item),
					new SmeltTask(a, pos, item, count, fuel, Params.bool(p, "wait", true)), 900);
		});
		d.onMainThread("agent.tunnel", (server, p) -> {
			AgentPlayer a = agent(p);
			net.minecraft.core.Direction dir = net.minecraft.core.Direction.byName(Params.string(p, "direction", ""));
			if (dir == null || dir.getAxis().isVertical()) {
				throw Params.invalid("direction must be north, south, east or west");
			}
			dev.haochen.mcmcp.agent.TunnelTask.Mode mode;
			try {
				mode = dev.haochen.mcmcp.agent.TunnelTask.Mode.valueOf(Params.string(p, "mode", "level").toUpperCase(java.util.Locale.ROOT));
			} catch (IllegalArgumentException e) {
				throw Params.invalid("mode must be level, down or up");
			}
			int length = Math.max(1, Math.min(64, Params.integer(p, "length", 8)));
			return start(a, "agent.tunnel", "tunnel " + mode.name().toLowerCase(java.util.Locale.ROOT) + " " + length + " " + dir.getName(),
					new dev.haochen.mcmcp.agent.TunnelTask(a, dir, length, mode, Params.bool(p, "fill", true), Params.bool(p, "mineOres", true)), 60 + length * 30);
		});
		d.onMainThread("agent.useItem", (server, p) -> {
			AgentPlayer a = agent(p);
			Item item = Params.has(p, "item") ? Inventories.item(Params.string(p, "item")) : null;
			BlockPos pos = Params.has(p, "pos") ? Params.pos(p, "pos") : null;
			int entityId = Params.integer(p, "entityId", -1);
			if (entityId < 0 && Params.has(p, "entity")) {
				var type = net.minecraft.core.registries.BuiltInRegistries.ENTITY_TYPE.getOptional(
						net.minecraft.resources.ResourceLocation.tryParse(Params.string(p, "entity"))).orElse(null);
				if (type == null) {
					throw Params.invalid("unknown entity type: " + Params.string(p, "entity"));
				}
				// The nearest one, preferring adults that can still breed (for feeding).
				var found = a.serverLevel().getEntities(a, a.getBoundingBox().inflate(16), e -> e.getType() == type && e.isAlive())
						.stream().min(java.util.Comparator.comparingDouble((net.minecraft.world.entity.Entity e) ->
								e instanceof net.minecraft.world.entity.animal.Animal an && (an.isBaby() || an.isInLove()) ? 1 : 0)
								.thenComparingDouble(e -> e.distanceToSqr(a))).orElse(null);
				if (found == null) {
					throw Params.invalid("no " + Params.string(p, "entity") + " within 16 blocks");
				}
				entityId = found.getId();
			}
			if (pos != null && entityId >= 0) {
				throw Params.invalid("give pos (a block) or entityId (a mob), not both");
			}
			net.minecraft.core.Direction face = null;
			if (Params.has(p, "face")) {
				face = net.minecraft.core.Direction.byName(Params.string(p, "face"));
				if (face == null) {
					throw Params.invalid("face must be up, down, north, south, east or west");
				}
			}
			String what = (item != null ? Inventories.id(item) : "held item")
					+ (pos != null ? " on " + pos.toShortString() : entityId >= 0 ? " on entity " + entityId : "");
			return start(a, "agent.useItem", "use " + what,
					new dev.haochen.mcmcp.agent.UseTask(a, item, pos, face, entityId, Params.bool(p, "sneak", false)), 60);
		});
		d.onMainThread("agent.look", (server, p) -> {
			AgentPlayer a = agent(p);
			int radius = Math.min(32, Math.max(4, Params.integer(p, "radius", 16)));
			Set<Block> wanted = new HashSet<>();
			if (Params.has(p, "blocks")) {
				for (var e : Params.array(p, "blocks")) {
					ResourceLocation rl = ResourceLocation.tryParse(e.getAsString());
					Block b = rl == null ? null : BuiltInRegistries.BLOCK.getOptional(rl).orElse(null);
					if (b == null) {
						throw Params.invalid("unknown block: " + e.getAsString());
					}
					wanted.add(b);
				}
			}
			JsonObject o = Perception.look(a, radius, wanted);
			o.addProperty("agent", a.getGameProfile().getName());
			return o;
		});
		d.onMainThread("agent.setReflexes", (server, p) -> {
			Reflexes.Settings s = agents().reflexSettings(name(p));
			s.autoDefend = Params.bool(p, "autoDefend", s.autoDefend);
			s.autoEat = Params.bool(p, "autoEat", s.autoEat);
			s.eatBelow = Math.max(0, Math.min(19, Params.integer(p, "eatBelow", s.eatBelow)));
			s.stopJobsBelowHealth = Math.max(0, Math.min(19, Params.integer(p, "stopJobsBelowHealth", s.stopJobsBelowHealth)));
			JsonObject o = s.toJson();
			o.addProperty("agent", name(p));
			return o;
		});
		d.onMainThread("agent.watch", AgentApi::watch);
	}

	/**
	 * Puts a real player into spectator mode looking through the agent's eyes (vanilla
	 * spectating, as with /spectate), or with {@code stop} restores their game mode and position.
	 */
	private static JsonObject watch(MinecraftServer server, JsonObject p) {
		ServerPlayer viewer;
		if (Params.has(p, "player")) {
			viewer = server.getPlayerList().getPlayerByName(Params.string(p, "player"));
			if (viewer == null) {
				throw Params.invalid("no player named " + Params.string(p, "player") + " is online");
			}
		} else {
			viewer = server.getPlayerList().getPlayers().stream().filter(pl -> !(pl instanceof AgentPlayer)).findFirst()
					.orElseThrow(() -> Params.invalid("no real player is online to watch"));
		}
		JsonObject o = new JsonObject();
		o.addProperty("player", viewer.getGameProfile().getName());
		if (Params.bool(p, "stop", false)) {
			o.addProperty("restored", agents().unwatch(viewer));
			o.addProperty("gameMode", viewer.gameMode.getGameModeForPlayer().getName());
			return o;
		}
		AgentPlayer a = agent(p);
		if (a == viewer) {
			throw Params.invalid("an agent cannot watch itself");
		}
		agents().watch(viewer, a);
		o.addProperty("watching", a.getGameProfile().getName());
		o.addProperty("note", "the player is now a spectator seeing through the agent's eyes; Shift leaves the view, "
				+ "agent_watch with stop: true restores the game mode and position");
		return o;
	}

	private static JsonObject spawn(MinecraftServer server, JsonObject p) {
		String name = name(p);
		if (!name.matches("[A-Za-z0-9_]{3,16}")) {
			throw Params.invalid("agent names are 3-16 letters, digits or _");
		}
		ServerLevel level = WorldApi.level(server, p);
		Vec3 pos = null;
		if (Params.has(p, "pos")) {
			pos = Params.vec3(p, "pos");
		} else if (!Params.has(p, "dimension")) {
			// Next to the first real player, if any.
			for (ServerPlayer player : server.getPlayerList().getPlayers()) {
				// Next to a playing player (a spectator may be flying or inside rock; the spot is
				// moved to the ground below anyway).
				if (!(player instanceof AgentPlayer)) {
					level = player.serverLevel();
					pos = player.position().add(1.5, 0, 0);
					break;
				}
			}
		}
		GameType mode = GameType.byName(Params.string(p, "gameMode", "survival"), null);
		if (mode == null) {
			throw Params.invalid("gameMode must be survival, creative, adventure or spectator");
		}
		AgentPlayer agent = agents().spawn(server, name, level, pos, Params.has(p, "pos"), mode);
		return agents().state(agent);
	}

	private static JsonObject equip(MinecraftServer server, JsonObject p) {
		AgentPlayer a = agent(p);
		requireIdle(a);
		Item item = Inventories.item(Params.string(p, "item"));
		String slotName = Params.string(p, "slot", "mainhand");
		var inv = a.getInventory();
		if (slotName.equals("mainhand")) {
			if (!Inventories.holdItem(inv, item)) {
				throw Params.invalid("the agent has no " + Inventories.id(item));
			}
		} else {
			EquipmentSlot slot;
			try {
				slot = EquipmentSlot.byName(slotName);
			} catch (IllegalArgumentException e) {
				throw Params.invalid("slot must be mainhand, offhand, head, chest, legs or feet");
			}
			int from = -1;
			for (int i = 0; i < inv.items.size(); i++) {
				if (inv.items.get(i).is(item)) {
					from = i;
					break;
				}
			}
			if (from < 0) {
				throw Params.invalid("the agent has no " + Inventories.id(item));
			}
			ItemStack stack = inv.items.get(from);
			ItemStack old = a.getItemBySlot(slot);
			a.setItemSlot(slot, stack);
			inv.items.set(from, old);
		}
		a.activity(net.minecraft.network.chat.Component.translatable("mcmcp.activity.equipped", item.getDescription(), slotName));
		return agents().state(a);
	}

	private static JsonObject start(AgentPlayer a, String kind, String description, dev.haochen.mcmcp.agent.AgentTask task, int maxSeconds) {
		Services s = McMcpMod.services();
		return s.agents().start(s.jobs(), a, kind, description, task, maxSeconds);
	}

	private static void requireIdle(AgentPlayer a) {
		JsonObject state = agents().state(a);
		if (state.has("busyWithJob")) {
			throw Params.invalid("agent is busy with job " + state.get("busyWithJob").getAsInt());
		}
	}

	private static AgentManager agents() {
		return McMcpMod.services().agents();
	}

	private static String name(JsonObject p) {
		return Params.string(p, "agent", AgentManager.DEFAULT_NAME);
	}

	private static AgentPlayer agent(JsonObject p) {
		return agents().get(name(p));
	}
}
