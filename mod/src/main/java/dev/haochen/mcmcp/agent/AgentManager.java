package dev.haochen.mcmcp.agent;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.haochen.mcmcp.api.Json;
import dev.haochen.mcmcp.api.Params;
import dev.haochen.mcmcp.jobs.JobManager;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.GameType;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

import java.util.HashMap;
import java.util.Map;

/** Agents by name and the one job each is running. Server thread. */
public final class AgentManager {
	public static final String DEFAULT_NAME = "Agent";

	private final Map<String, AgentPlayer> agents = new HashMap<>();
	private final Map<AgentPlayer, AgentJob> busy = new HashMap<>();
	private final Map<String, Reflexes.Settings> reflexSettings = new HashMap<>();
	private final Map<java.util.UUID, Watch> watchers = new HashMap<>();

	/** Agents in the world when the server stopped, brought back on the next start. */
	private static final String ROSTER = "mcmcp-agents.json";

	/**
	 * Remembers which agents are in the game (and their reflex settings). Their position,
	 * inventory, health and so on are saved by the game itself, like any player's.
	 */
	public void saveRoster(MinecraftServer server) {
		JsonArray list = new JsonArray();
		agents.forEach((name, a) -> {
			if (a.hasDisconnected()) {
				return;
			}
			JsonObject o = new JsonObject();
			o.addProperty("name", name);
			o.addProperty("gameMode", a.gameMode.getGameModeForPlayer().getName());
			o.add("reflexes", reflexSettings(name).toJson());
			list.add(o);
		});
		try {
			java.nio.file.Files.writeString(server.getWorldPath(net.minecraft.world.level.storage.LevelResource.ROOT).resolve(ROSTER), list.toString());
		} catch (java.io.IOException e) {
			dev.haochen.mcmcp.McMcpMod.LOGGER.warn("could not save the agent list", e);
		}
	}

	/** Brings back the agents saved by {@link #saveRoster} where they were (or alive at their bed if they had died). */
	public void restoreRoster(MinecraftServer server) {
		java.nio.file.Path file = server.getWorldPath(net.minecraft.world.level.storage.LevelResource.ROOT).resolve(ROSTER);
		if (!java.nio.file.Files.exists(file)) {
			return;
		}
		try {
			JsonArray list = com.google.gson.JsonParser.parseString(java.nio.file.Files.readString(file)).getAsJsonArray();
			for (var e : list) {
				JsonObject o = e.getAsJsonObject();
				String name = o.get("name").getAsString();
				if (agents.containsKey(name) || server.getPlayerList().getPlayerByName(name) != null) {
					continue;
				}
				if (o.has("reflexes")) {
					JsonObject r = o.getAsJsonObject("reflexes");
					Reflexes.Settings s = reflexSettings(name);
					s.autoDefend = r.has("autoDefend") ? r.get("autoDefend").getAsBoolean() : s.autoDefend;
					s.autoEat = r.has("autoEat") ? r.get("autoEat").getAsBoolean() : s.autoEat;
					s.eatBelow = r.has("eatBelow") ? r.get("eatBelow").getAsInt() : s.eatBelow;
					s.stopJobsBelowHealth = r.has("stopJobsBelowHealth") ? r.get("stopJobsBelowHealth").getAsInt() : s.stopJobsBelowHealth;
				}
				GameType mode = GameType.byName(o.has("gameMode") ? o.get("gameMode").getAsString() : "survival", GameType.SURVIVAL);
				AgentPlayer a = spawn(server, name, server.overworld(), null, false, mode);
				a.event("back after the server restarted");
			}
		} catch (RuntimeException | java.io.IOException ex) {
			dev.haochen.mcmcp.McMcpMod.LOGGER.warn("could not bring back the saved agents", ex);
		}
	}

	/** Where a watching player was before, to put them back. */
	private record Watch(GameType mode, net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level> dimension, Vec3 pos, float yRot, float xRot) {
	}

	/**
	 * Spawns, moves or revives an agent. A dead agent (vanilla keeps dead players around, removed
	 * from the world, until they respawn) is taken out and joins again with full health; without
	 * an explicit position it comes back at its bed if it has one. Positions are moved to a safe
	 * standing spot nearby (not mid-air, not on tree tops when placed next to a player).
	 */
	public AgentPlayer spawn(MinecraftServer server, String name, ServerLevel level, @Nullable Vec3 pos, boolean explicit, GameType mode) {
		AgentPlayer existing = agents.get(name);
		if (existing != null && !existing.hasDisconnected() && !existing.isDeadOrDying() && !existing.isRemoved()) {
			if (pos != null) {
				Vec3 at = safeFeet(level, pos, !explicit);
				existing.teleportTo(level, at.x, at.y, at.z, existing.getYRot(), existing.getXRot());
			}
			existing.setGameMode(mode);
			return existing;
		}
		JsonObject death = existing == null ? null : existing.lastDeath();
		if (existing != null) {
			despawn(existing);
		}
		var online = server.getPlayerList().getPlayerByName(name);
		if (online instanceof AgentPlayer orphan) {
			// Ours but no longer tracked (e.g. died and was dropped from the table): take it out.
			orphan.despawn();
		} else if (online != null) {
			throw Params.invalid("a real player named " + name + " is online; pick another agent name");
		}
		AgentPlayer agent = AgentPlayer.spawn(server, name, level, pos == null ? null : safeFeet(level, pos, !explicit), mode,
				reflexSettings(name));
		if (agent.revived() && !explicit && agent.getRespawnPosition() != null) {
			ServerLevel bedLevel = server.getLevel(agent.getRespawnDimension());
			if (bedLevel != null) {
				Vec3 at = safeFeet(bedLevel, Vec3.atBottomCenterOf(agent.getRespawnPosition()), false);
				agent.teleportTo(bedLevel, at.x, at.y, at.z, agent.getYRot(), agent.getXRot());
			}
		}
		agent.lastDeath(death);
		agents.put(name, agent);
		return agent;
	}

	public void despawn(AgentPlayer agent) {
		// A running job notices on its next tick and fails with "agent left the game".
		busy.remove(agent);
		agents.values().remove(agent);
		agent.despawn();
	}

	/** The agent, alive. Dead agents are reported with their cause of death. */
	public AgentPlayer get(String name) {
		AgentPlayer agent = agents.get(name);
		if (agent == null || agent.hasDisconnected()) {
			agents.remove(name);
			throw Params.invalid("no agent named " + name + "; call agent_spawn first");
		}
		if (agent.isDeadOrDying()) {
			JsonObject d = agent.lastDeath();
			throw Params.invalid("agent " + name + " is dead" + (d == null ? "" : " (" + d.get("by").getAsString() + " at "
					+ d.get("pos") + ")") + "; agent_spawn brings it back (same name, saved inventory)");
		}
		return agent;
	}

	/** The agent dead or alive (for agent_state). */
	@Nullable
	public AgentPlayer find(String name) {
		AgentPlayer agent = agents.get(name);
		return agent == null || agent.hasDisconnected() ? null : agent;
	}

	/**
	 * A safe place to stand near {@code pos}: feet and head free of blocks and fluids, solid
	 * non-hazard ground. Searches down first (so a spot in the air lands on the ground), then
	 * nearby columns. With {@code avoidLeaves} tree tops do not count as ground.
	 */
	public static Vec3 safeFeet(ServerLevel level, Vec3 pos, boolean avoidLeaves) {
		BlockPos start = BlockPos.containing(pos);
		for (int r = 0; r <= 4; r++) {
			for (int dx = -r; dx <= r; dx++) {
				for (int dz = -r; dz <= r; dz++) {
					if (Math.max(Math.abs(dx), Math.abs(dz)) != r) {
						continue;
					}
					// Here, then down (a spot in the air lands on the ground), then up (out of rock).
					for (int i = 0; i <= 80; i++) {
						int dy = i <= 40 ? -i : i - 40;
						BlockPos feet = start.offset(dx, dy, dz);
						if (feet.getY() <= level.getMinBuildHeight() || feet.getY() >= level.getMaxBuildHeight() - 2) {
							continue;
						}
						if (standable(level, feet, avoidLeaves)) {
							return r == 0 && dy == 0 ? pos : Vec3.atBottomCenterOf(feet);
						}
					}
				}
			}
		}
		return pos;
	}

	private static boolean standable(ServerLevel level, BlockPos feet, boolean avoidLeaves) {
		if (!level.isLoaded(feet)) {
			return false;
		}
		BlockPos below = feet.below();
		BlockState ground = level.getBlockState(below);
		if (!Pathfinder.ground(level, below) || avoidLeaves && ground.is(BlockTags.LEAVES)) {
			return false;
		}
		for (BlockPos p : new BlockPos[]{feet, feet.above()}) {
			BlockState s = level.getBlockState(p);
			if (!s.getCollisionShape(level, p).isEmpty() || !s.getFluidState().isEmpty() || Pathfinder.hazard(s)) {
				return false;
			}
		}
		return true;
	}

	/** Starts a task unless the agent is already doing something. */
	public JsonObject start(JobManager jobs, AgentPlayer agent, String kind, String description, AgentTask task, int maxSeconds) {
		AgentJob running = busy.get(agent);
		if (running != null) {
			throw Params.invalid("agent is busy with job " + running.id() + " (" + running.toJson().get("description").getAsString()
					+ "); wait for it or cancel_job");
		}
		AgentJob job = new AgentJob(this, agent, kind, description, task, maxSeconds * 20);
		busy.put(agent, job);
		jobs.submit(job);
		return job.toJson();
	}

	/** Makes {@code viewer} a spectator looking through the agent's eyes. */
	public void watch(net.minecraft.server.level.ServerPlayer viewer, AgentPlayer agent) {
		watchers.computeIfAbsent(viewer.getUUID(), u -> new Watch(viewer.gameMode.getGameModeForPlayer(),
				viewer.level().dimension(), viewer.position(), viewer.getYRot(), viewer.getXRot()));
		if (viewer.gameMode.getGameModeForPlayer() != GameType.SPECTATOR) {
			viewer.setGameMode(GameType.SPECTATOR);
		}
		if (viewer.level() != agent.level()) {
			viewer.teleportTo(agent.serverLevel(), agent.getX(), agent.getY(), agent.getZ(), agent.getYRot(), agent.getXRot());
		}
		viewer.setCamera(agent);
	}

	/** Ends watching and restores the game mode and position; false if the player was not watching. */
	public boolean unwatch(net.minecraft.server.level.ServerPlayer viewer) {
		viewer.setCamera(viewer);
		Watch w = watchers.remove(viewer.getUUID());
		if (w == null) {
			if (viewer.gameMode.getGameModeForPlayer() != GameType.SPECTATOR) {
				return false;
			}
			// Spectating, but not started by agent_watch (or the server restarted): back to the
			// previous game mode, standing safely where they are (a spectator may be inside rock).
			GameType previous = viewer.gameMode.getPreviousGameModeForPlayer();
			if (previous == null || previous == GameType.SPECTATOR) {
				previous = viewer.server.getDefaultGameType() == GameType.SPECTATOR ? GameType.SURVIVAL : viewer.server.getDefaultGameType();
			}
			Vec3 at = safeFeet(viewer.serverLevel(), viewer.position(), false);
			viewer.teleportTo(viewer.serverLevel(), at.x, at.y, at.z, viewer.getYRot(), viewer.getXRot());
			viewer.setGameMode(previous);
			return true;
		}
		ServerLevel level = viewer.server.getLevel(w.dimension());
		if (level != null) {
			viewer.teleportTo(level, w.pos().x, w.pos().y, w.pos().z, w.yRot(), w.xRot());
		}
		viewer.setGameMode(w.mode());
		return true;
	}

	public boolean watching(net.minecraft.server.level.ServerPlayer viewer) {
		return watchers.containsKey(viewer.getUUID());
	}

	/** Reflex settings for an agent name (kept across respawns). */
	public Reflexes.Settings reflexSettings(String name) {
		return reflexSettings.computeIfAbsent(name, n -> new Reflexes.Settings());
	}

	@Nullable
	public AgentJob job(AgentPlayer agent) {
		return busy.get(agent);
	}

	void finished(AgentPlayer agent, AgentJob job) {
		busy.remove(agent, job);
	}

	public JsonObject state(AgentPlayer a) {
		JsonObject o = new JsonObject();
		o.addProperty("agent", a.getGameProfile().getName());
		o.addProperty("dimension", a.level().dimension().location().toString());
		JsonArray pos = new JsonArray();
		pos.add(Math.round(a.getX() * 100) / 100.0);
		pos.add(Math.round(a.getY() * 100) / 100.0);
		pos.add(Math.round(a.getZ() * 100) / 100.0);
		o.add("pos", pos);
		o.add("blockPos", Json.blockPos(a.blockPosition()));
		o.addProperty("dead", a.isDeadOrDying());
		o.addProperty("health", a.getHealth());
		o.addProperty("food", a.getFoodData().getFoodLevel());
		o.addProperty("gameMode", a.gameMode.getGameModeForPlayer().getName());
		o.addProperty("mainHand", Inventories.id(a.getMainHandItem().getItem()));
		o.add("inventory", Inventories.summary(a.getInventory()));
		// Tools, weapons and armor wear out: uses left of each.
		JsonArray tools = new JsonArray();
		java.util.List<ItemStack> wearing = new java.util.ArrayList<>(a.getInventory().items);
		wearing.addAll(a.getInventory().armor);
		wearing.addAll(a.getInventory().offhand);
		for (ItemStack s : wearing) {
			if (!s.isEmpty() && s.isDamageableItem()) {
				JsonObject t = new JsonObject();
				t.addProperty("item", Inventories.id(s.getItem()));
				t.addProperty("usesLeft", s.getMaxDamage() - s.getDamageValue());
				t.addProperty("max", s.getMaxDamage());
				tools.add(t);
			}
		}
		o.add("durability", tools);
		JsonObject armor = new JsonObject();
		for (EquipmentSlot slot : new EquipmentSlot[]{EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS, EquipmentSlot.FEET, EquipmentSlot.OFFHAND}) {
			ItemStack s = a.getItemBySlot(slot);
			if (!s.isEmpty()) {
				armor.addProperty(slot.getName(), BuiltInRegistries.ITEM.getKey(s.getItem()).toString());
			}
		}
		o.add("equipment", armor);
		o.add("reflexes", a.reflexes().toJson());
		if (a.lastDeath() != null) {
			o.add("lastDeath", a.lastDeath());
		}
		o.add("recentEvents", a.events(0, 8));
		AgentJob job = busy.get(a);
		if (job != null) {
			o.addProperty("busyWithJob", job.id());
		}
		return o;
	}
}
