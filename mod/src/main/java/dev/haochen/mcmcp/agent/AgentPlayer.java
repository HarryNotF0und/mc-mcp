package dev.haochen.mcmcp.agent;

import com.mojang.authlib.GameProfile;
import net.minecraft.core.BlockPos;
import net.minecraft.core.UUIDUtil;
import net.minecraft.network.DisconnectionDetails;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.world.level.GameType;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

import java.util.List;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.haochen.mcmcp.api.Json;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.GameRules;

/**
 * A server-side player with no client, controlled by agent tasks. Unlike a real player (whose
 * client simulates movement), it runs its own movement physics every tick from the inputs set
 * by {@link #steer}. It joins like a normal player, so it is visible, takes damage, picks up
 * items and has its inventory saved.
 */
public final class AgentPlayer extends ServerPlayer {
	/** Remaining path waypoints (feet positions); empty when not moving. */
	private List<BlockPos> path = List.of();
	private int waypoint;
	private Reflexes reflexes = new Reflexes(new Reflexes.Settings());
	/** Recent things that happened to the agent (hurt, tool broke, died...), oldest first. */
	private final java.util.ArrayDeque<Event> events = new java.util.ArrayDeque<>();
	private long eventSeq;
	@Nullable
	private JsonObject lastDeath;
	private boolean revived;

	/** Something that happened, numbered so a job can report only its own. */
	public record Event(long seq, long gameTime, String text) {
	}

	private AgentPlayer(MinecraftServer server, ServerLevel level, GameProfile profile) {
		super(server, level, profile, ClientInformation.createDefault());
	}

	public static AgentPlayer spawn(MinecraftServer server, String name, ServerLevel level, @Nullable Vec3 pos, GameType mode,
			Reflexes.Settings settings) {
		GameProfile profile = new GameProfile(UUIDUtil.createOfflinePlayerUUID(name), name);
		AgentPlayer agent = new AgentPlayer(server, level, profile);
		agent.reflexes = new Reflexes(settings);
		server.getPlayerList().placeNewPlayer(new FakeConnection(), agent, new CommonListenerCookie(profile, 0, ClientInformation.createDefault(), false));
		if (agent.isDeadOrDying()) {
			agent.revived = true;
			// Saved while dead (vanilla keeps a dead player until the client respawns): come back
			// like a respawn, with full health and food and nothing burning.
			agent.setHealth(agent.getMaxHealth());
			agent.getFoodData().setFoodLevel(20);
			agent.getFoodData().setSaturation(5);
			agent.deathTime = 0;
			agent.clearFire();
			agent.fallDistance = 0;
			agent.removeAllEffects();
		}
		if (pos != null) {
			agent.teleportTo(level, pos.x, pos.y, pos.z, agent.getYRot(), agent.getXRot());
		}
		agent.setGameMode(mode);
		return agent;
	}

	public void despawn() {
		connection.onDisconnect(new DisconnectionDetails(Component.literal("agent despawned")));
	}

	@Override
	public void tick() {
		if (getServer().getTickCount() % 10 == 0) {
			// Real players do this when their movement packets arrive: keep chunks loaded around us.
			connection.resetPosition();
			serverLevel().getChunkSource().move(this);
		}
		reflexes.tick(this);
		if (getServer().getTickCount() % 20 == 0) {
			warnWorn();
		}
		super.tick();
		// Movement physics (what the client does for real players).
		doTick();
	}

	/** Stacks already reported as almost worn out (by identity). */
	private final java.util.Set<net.minecraft.world.item.ItemStack> warnedWorn = java.util.Collections.newSetFromMap(new java.util.WeakHashMap<>());

	/** An event when a tool or armor piece gets down to its last 10% (at most 10 uses for big ones). */
	private void warnWorn() {
		java.util.List<net.minecraft.world.item.ItemStack> all = new java.util.ArrayList<>(getInventory().items);
		all.addAll(getInventory().armor);
		all.addAll(getInventory().offhand);
		for (var s : all) {
			if (s.isEmpty() || !s.isDamageableItem() || warnedWorn.contains(s)) {
				continue;
			}
			int left = s.getMaxDamage() - s.getDamageValue();
			if (left <= Math.max(3, Math.min(10, s.getMaxDamage() / 10))) {
				warnedWorn.add(s);
				event(Inventories.id(s.getItem()) + " is almost worn out (" + left + " uses left); make a new one");
			}
		}
	}

	public Reflexes reflexes() {
		return reflexes;
	}

	// ---- what happened ----

	private final java.util.ArrayDeque<AgentView.Activity> activity = new java.util.ArrayDeque<>();
	private long activitySeq;

	/** A line for players watching the agent (what it is doing: crafting, chests...). */
	public void activity(net.minecraft.network.chat.Component text) {
		if (activity.size() >= 24) {
			activity.removeFirst();
		}
		activity.addLast(new AgentView.Activity(++activitySeq, text));
	}

	/** The last {@code max} activity lines, oldest first. */
	public java.util.List<AgentView.Activity> activity(int max) {
		var list = new java.util.ArrayList<>(activity);
		return list.subList(Math.max(0, list.size() - max), list.size());
	}

	public void event(String text) {
		long now = serverLevel().getGameTime();
		Event last = events.peekLast();
		// Merge repeats ("hurt by zombie") within a second so the log stays readable.
		if (last != null && now - last.gameTime() < 20 && last.text().equals(text)) {
			return;
		}
		if (events.size() >= 32) {
			events.removeFirst();
		}
		events.addLast(new Event(++eventSeq, now, text));
		activity(net.minecraft.network.chat.Component.literal(text).withStyle(net.minecraft.ChatFormatting.GRAY));
	}

	public long eventSeq() {
		return eventSeq;
	}

	/** Events after {@code afterSeq}, most recent last, at most {@code max}. */
	public JsonArray events(long afterSeq, int max) {
		JsonArray a = new JsonArray();
		long now = serverLevel().getGameTime();
		List<Event> list = events.stream().filter(e -> e.seq() > afterSeq).toList();
		for (Event e : list.subList(Math.max(0, list.size() - max), list.size())) {
			a.add((now - e.gameTime()) / 20 + "s ago: " + e.text());
		}
		return a;
	}

	/** Came back from a death in this spawn (so it should appear at its bed). */
	public boolean revived() {
		return revived;
	}

	void lastDeath(@Nullable JsonObject d) {
		if (d != null) {
			lastDeath = d;
		}
	}

	@Nullable
	public JsonObject lastDeath() {
		return lastDeath;
	}

	@Override
	public boolean hurt(DamageSource source, float amount) {
		float before = getHealth();
		boolean hurt = super.hurt(source, amount);
		if (hurt && getHealth() < before) {
			event("hurt by " + describe(source) + String.format(" (-%.1f, health %.1f)", before - getHealth(), getHealth()));
		}
		return hurt;
	}

	@Override
	public void die(DamageSource source) {
		// Record the cause now: the combat tracker is reset right after death.
		JsonObject d = new JsonObject();
		d.addProperty("cause", source.getMsgId());
		d.addProperty("by", describe(source));
		d.addProperty("message", getCombatTracker().getDeathMessage().getString());
		d.add("pos", Json.blockPos(blockPosition()));
		d.addProperty("dimension", level().dimension().location().toString());
		d.addProperty("keepInventory", serverLevel().getGameRules().getBoolean(GameRules.RULE_KEEPINVENTORY));
		d.add("recentEvents", events(0, 6));
		lastDeath = d;
		event("died: " + describe(source) + " at " + blockPosition().toShortString());
		super.die(source);
	}

	@Override
	public void onEquippedItemBroken(Item item, EquipmentSlot slot) {
		event(BuiltInRegistries.ITEM.getKey(item) + " broke (worn out)");
		super.onEquippedItemBroken(item, slot);
	}

	/** "fall", "lava", "minecraft:zombie (mob)", ... independent of the game language. */
	public static String describe(DamageSource source) {
		Entity by = source.getEntity();
		if (by != null) {
			String who = by instanceof Player p ? "player " + p.getGameProfile().getName()
					: BuiltInRegistries.ENTITY_TYPE.getKey(by.getType()).toString();
			return who + " (" + source.getMsgId() + ")";
		}
		return source.getMsgId();
	}

	// ---- movement ----

	public void setPath(List<BlockPos> path) {
		this.path = path;
		this.waypoint = 0;
	}

	/** Index of the waypoint being walked to. */
	public int waypointIndex() {
		return waypoint;
	}

	public void stop() {
		path = List.of();
		waypoint = 0;
		zza = 0;
		xxa = 0;
		setJumping(false);
	}

	/**
	 * Walks towards the current waypoint. Call once per tick before the agent ticks; returns false
	 * when the path is finished.
	 */
	public boolean steer() {
		while (waypoint < path.size()) {
			BlockPos target = path.get(waypoint);
			double dx = target.getX() + 0.5 - getX(), dz = target.getZ() + 0.5 - getZ();
			double horizontal = Math.sqrt(dx * dx + dz * dz);
			double dy = target.getY() - getY();
			if (horizontal < 0.35 && Math.abs(dy) < 0.6 && (onGround() || isInWater())) {
				waypoint++;
				continue;
			}
			float yaw = (float) Math.toDegrees(Math.atan2(-dx, dz));
			setYRot(yaw);
			setYHeadRot(yaw);
			setXRot(0);
			// Slow down near the waypoint so we don't overshoot narrow ledges.
			zza = (float) Math.min(1.0, 0.3 + horizontal);
			xxa = 0;
			setJumping((dy > 0.5 && horizontal < 1.6) || isInWater());
			return true;
		}
		stop();
		return false;
	}

	/** Faces a block (for mining or placing). */
	public void lookAt(BlockPos pos) {
		Vec3 eye = getEyePosition();
		double dx = pos.getX() + 0.5 - eye.x, dy = pos.getY() + 0.5 - eye.y, dz = pos.getZ() + 0.5 - eye.z;
		float yaw = (float) Math.toDegrees(Math.atan2(-dx, dz));
		float pitch = (float) Math.toDegrees(-Math.atan2(dy, Math.sqrt(dx * dx + dz * dz)));
		setYRot(yaw);
		setYHeadRot(yaw);
		setXRot(pitch);
	}
}
