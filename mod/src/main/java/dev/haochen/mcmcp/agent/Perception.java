package dev.haochen.mcmcp.agent;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.haochen.mcmcp.api.Json;
import dev.haochen.mcmcp.world.Blocks;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * What the agent itself can see (fair play, no x-ray): its senses, the entities in line of sight,
 * and notable blocks with an exposed face that a ray from its eyes actually reaches. All looking
 * directions count, as if it turned around.
 */
public final class Perception {
	private static final int PER_TYPE = 6;

	private Perception() {
	}

	/** Blocks reported without being asked for: resources, workstations, dangers. */
	private static boolean notable(BlockState s) {
		Block b = s.getBlock();
		String path = BuiltInRegistries.BLOCK.getKey(b).getPath();
		return path.endsWith("_ore") || b == net.minecraft.world.level.block.Blocks.ANCIENT_DEBRIS
				|| s.is(BlockTags.LOGS) || s.is(BlockTags.BEDS)
				|| b == net.minecraft.world.level.block.Blocks.CRAFTING_TABLE || b == net.minecraft.world.level.block.Blocks.FURNACE
				|| b == net.minecraft.world.level.block.Blocks.CHEST || b == net.minecraft.world.level.block.Blocks.BARREL
				|| b == net.minecraft.world.level.block.Blocks.LAVA || b == net.minecraft.world.level.block.Blocks.WATER
				|| b == net.minecraft.world.level.block.Blocks.SAND || b == net.minecraft.world.level.block.Blocks.GRAVEL
				|| b == net.minecraft.world.level.block.Blocks.CLAY || b == net.minecraft.world.level.block.Blocks.SUGAR_CANE
				|| b == net.minecraft.world.level.block.Blocks.WHEAT || b == net.minecraft.world.level.block.Blocks.SWEET_BERRY_BUSH;
	}

	public static JsonObject look(AgentPlayer agent, int radius, Set<Block> wanted) {
		ServerLevel level = agent.serverLevel();
		JsonObject o = new JsonObject();
		BlockPos feet = agent.blockPosition();
		Vec3 eye = agent.getEyePosition();

		JsonObject self = new JsonObject();
		self.add("blockPos", Json.blockPos(feet));
		self.addProperty("facing", agent.getDirection().getName());
		self.addProperty("health", agent.getHealth());
		self.addProperty("food", agent.getFoodData().getFoodLevel());
		self.addProperty("standingOn", Blocks.id(level.getBlockState(feet.below())));
		self.addProperty("inWater", agent.isInWater());
		self.addProperty("light", level.getMaxLocalRawBrightness(feet));
		self.addProperty("skyLight", level.getBrightness(LightLayer.SKY, feet));
		self.addProperty("biome", level.getBiome(feet).unwrapKey().map(k -> k.location().toString()).orElse("?"));
		o.add("self", self);

		JsonObject world = new JsonObject();
		long time = level.getDayTime() % 24000;
		world.addProperty("timeOfDay", time);
		world.addProperty("day", level.isDay());
		world.addProperty("raining", level.isRaining());
		world.addProperty("thundering", level.isThundering());
		o.add("world", world);

		// Entities in sight.
		JsonArray entities = new JsonArray();
		JsonArray threats = new JsonArray();
		List<Entity> seen = level.getEntities(agent, agent.getBoundingBox().inflate(radius),
				e -> e.isAlive() && agent.hasLineOfSight(e) && !(e instanceof Player p && p.isSpectator()));
		seen.sort(Comparator.comparingDouble(e -> e.distanceToSqr(agent)));
		int items = 0;
		for (Entity e : seen) {
			if (e instanceof ItemEntity && ++items > 12) {
				continue;
			}
			JsonObject eo = new JsonObject();
			eo.addProperty("id", e.getId());
			eo.addProperty("type", BuiltInRegistries.ENTITY_TYPE.getKey(e.getType()).toString());
			if (e instanceof ItemEntity ie) {
				eo.addProperty("item", Inventories.id(ie.getItem().getItem()));
				eo.addProperty("count", ie.getItem().getCount());
			}
			if (e instanceof Player p) {
				eo.addProperty("name", p.getGameProfile().getName());
			}
			eo.add("pos", Json.blockPos(e.blockPosition()));
			eo.addProperty("distance", Math.round(e.distanceTo(agent) * 10) / 10.0);
			if (e instanceof LivingEntity l) {
				eo.addProperty("health", Math.round(l.getHealth() * 10) / 10.0);
				boolean hostile = Combat.hostile(e);
				if (hostile) {
					eo.addProperty("hostile", true);
				}
				if (e instanceof Mob m && m.getTarget() == agent) {
					eo.addProperty("targetingAgent", true);
				}
				if (hostile || Combat.threatens(agent, e)) {
					threats.add(eo.get("id"));
				}
			}
			entities.add(eo);
		}
		o.add("entities", entities);
		o.add("threats", threats);

		// Visible notable blocks, nearest first, a few per type.
		Map<Block, List<BlockPos>> found = new LinkedHashMap<>();
		Map<Block, Integer> counts = new LinkedHashMap<>();
		Map<Block, Integer> attempts = new java.util.HashMap<>();
		List<BlockPos> candidates = new ArrayList<>();
		BlockPos.MutableBlockPos m = new BlockPos.MutableBlockPos();
		for (int dx = -radius; dx <= radius; dx++) {
			for (int dy = -radius; dy <= radius; dy++) {
				for (int dz = -radius; dz <= radius; dz++) {
					if (dx * dx + dy * dy + dz * dz > radius * radius) {
						continue;
					}
					m.set(feet.getX() + dx, feet.getY() + dy, feet.getZ() + dz);
					if (!level.isLoaded(m)) {
						continue;
					}
					BlockState s = level.getBlockState(m);
					if (s.isAir() || !(wanted.isEmpty() ? notable(s) : wanted.contains(s.getBlock()))) {
						continue;
					}
					if (s.getBlock() == net.minecraft.world.level.block.Blocks.WATER && !s.getFluidState().isSource()) {
						continue;
					}
					if (exposed(level, m)) {
						candidates.add(m.immutable());
					}
				}
			}
		}
		candidates.sort(Comparator.comparingDouble(p -> p.distToCenterSqr(eye)));
		for (BlockPos p : candidates) {
			Block b = level.getBlockState(p).getBlock();
			List<BlockPos> list = found.computeIfAbsent(b, k -> new ArrayList<>());
			// Bound the ray casts (an ocean has thousands of water sources); counts are then lower bounds.
			if (counts.getOrDefault(b, 0) >= 64 || attempts.merge(b, 1, Integer::sum) > 256) {
				continue;
			}
			if (!visible(agent, level, eye, p)) {
				continue;
			}
			counts.merge(b, 1, Integer::sum);
			if (list.size() < PER_TYPE) {
				list.add(p);
			}
		}
		JsonArray blocks = new JsonArray();
		found.forEach((b, list) -> {
			if (list.isEmpty()) {
				return;
			}
			JsonObject bo = new JsonObject();
			bo.addProperty("block", BuiltInRegistries.BLOCK.getKey(b).toString());
			bo.addProperty("visible", counts.get(b));
			if (attempts.getOrDefault(b, 0) > 256 || counts.get(b) >= 64) {
				bo.addProperty("more", true);
			}
			JsonArray at = new JsonArray();
			list.forEach(p -> at.add(Json.blockPos(p)));
			bo.add("nearest", at);
			blocks.add(bo);
		});
		o.add("blocks", blocks);

		// What is right around it: the eight horizontal neighbours' ground step (for walking).
		JsonObject around = new JsonObject();
		for (Direction d : Direction.Plane.HORIZONTAL) {
			BlockPos n = feet.relative(d);
			BlockState body = level.getBlockState(n);
			BlockState head = level.getBlockState(n.above());
			String what;
			if (!body.getCollisionShape(level, n).isEmpty()) {
				what = head.getCollisionShape(level, n.above()).isEmpty() ? "step up (" + Blocks.id(body) + ")" : "wall (" + Blocks.id(body) + ")";
			} else if (!body.getFluidState().isEmpty()) {
				what = "fluid (" + Blocks.id(body) + ")";
			} else {
				int drop = 0;
				BlockPos g = n.below();
				while (drop < 6 && level.getBlockState(g).getCollisionShape(level, g).isEmpty() && level.getBlockState(g).getFluidState().isEmpty()) {
					drop++;
					g = g.below();
				}
				what = drop == 0 ? "flat" : drop >= 6 ? "drop 6+" : "drop " + drop;
			}
			around.addProperty(d.getName(), what);
		}
		o.add("around", around);
		return o;
	}

	private static boolean exposed(ServerLevel level, BlockPos p) {
		for (Direction d : Direction.values()) {
			BlockPos n = p.relative(d);
			BlockState s = level.getBlockState(n);
			if (!s.isSolidRender(level, n)) {
				return true;
			}
		}
		return false;
	}

	/** A ray from the eyes to some point of the block reaches that block first. */
	private static boolean visible(AgentPlayer agent, ServerLevel level, Vec3 eye, BlockPos p) {
		Vec3 c = Vec3.atCenterOf(p);
		ClipContext.Fluid fluid = level.getFluidState(p).isEmpty() ? ClipContext.Fluid.NONE : ClipContext.Fluid.SOURCE_ONLY;
		Vec3[] targets = {c, c.add(0, 0.45, 0), c.add(0, -0.45, 0), c.add(0.45, 0, 0), c.add(-0.45, 0, 0), c.add(0, 0, 0.45), c.add(0, 0, -0.45)};
		for (Vec3 t : targets) {
			BlockHitResult hit = level.clip(new ClipContext(eye, t, ClipContext.Block.VISUAL, fluid, agent));
			if (hit.getType() == HitResult.Type.MISS || hit.getBlockPos().equals(p)) {
				return true;
			}
		}
		return false;
	}
}
