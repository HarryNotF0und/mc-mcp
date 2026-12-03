package dev.haochen.mcmcp.agent;

import com.google.gson.JsonObject;
import dev.haochen.mcmcp.api.Json;
import dev.haochen.mcmcp.world.Blocks;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

/**
 * "Right-click" like a player, with the held item (or {@code item}, put in the hand first): on a
 * block face (hoe tills, buckets scoop and pour, flint and steel lights, bone meal grows, seeds
 * plant, shears and many more), on an entity (feed and breed animals, shear sheep, milk cows,
 * leash, name), or in the air. Uses the game's own interaction code, so the outcome is exactly
 * what a player would get. Walks within reach first.
 */
public final class UseTask extends AgentTask {
	@Nullable
	private final Item item;
	@Nullable
	private final BlockPos pos;
	private final Direction face;
	private final int entityId;
	private final boolean sneak;
	private GotoTask approach;
	private int approaches;
	private boolean closer;

	public UseTask(AgentPlayer agent, @Nullable Item item, @Nullable BlockPos pos, @Nullable Direction face, int entityId, boolean sneak) {
		super(agent);
		this.item = item;
		this.pos = pos == null ? null : pos.immutable();
		this.face = face == null ? Direction.UP : face;
		this.entityId = entityId;
		this.sneak = sneak;
	}

	@Override
	public Status tick() {
		if (item != null && !Inventories.holdItem(agent.getInventory(), item)) {
			throw new Failure("the agent has no " + Inventories.id(item));
		}
		Entity entity = null;
		if (entityId >= 0) {
			entity = agent.serverLevel().getEntity(entityId);
			if (entity == null || !entity.isAlive()) {
				throw new Failure("entity " + entityId + " is gone");
			}
		}
		if (entity != null) {
			if (!Combat.inReach(agent, entity)) {
				if (approach == null || approach.tick() != Status.RUNNING) {
					if (++approaches > 4) {
						throw new Failure("could not get within reach of the " + type(entity));
					}
					approach = new GotoTask(agent, Pathfinder.near(entity.blockPosition(), 2), "the " + type(entity), false);
				}
				return Status.RUNNING;
			}
		} else if (pos != null) {
			if (approach == null) {
				approach = new GotoTask(agent, PlaceTask.clearOf(pos), "a spot within reach of " + pos.toShortString(), false);
			}
			if (approach.tick() == Status.RUNNING) {
				return Status.RUNNING;
			}
		}
		agent.stop();
		ItemStack before = agent.getMainHandItem().copy();
		result.add("held", stack(before));
		InteractionResult r;
		agent.setShiftKeyDown(sneak);
		try {
			if (entity != null) {
				Combat.lookAt(agent, entity);
				r = agent.interactOn(entity, InteractionHand.MAIN_HAND);
				result.addProperty("entity", type(entity));
			} else if (pos != null) {
				var level = agent.serverLevel();
				Vec3 hit = Vec3.atCenterOf(pos).add(Vec3.atLowerCornerOf(face.getNormal()).scale(0.5));
				lookAt(Vec3.atCenterOf(pos).add(Vec3.atLowerCornerOf(face.getNormal()).scale(0.45)));
				JsonObject blocks = new JsonObject();
				blocks.addProperty("before", Blocks.toString(level.getBlockState(pos)));
				blocks.addProperty("frontBefore", Blocks.toString(level.getBlockState(pos.relative(face))));
				r = agent.gameMode.useItemOn(agent, level, agent.getMainHandItem(), InteractionHand.MAIN_HAND,
						new BlockHitResult(hit, face, pos, false));
				if (!r.consumesAction()) {
					// Items that act on what the player looks at (buckets, boats...) cast their own ray:
					// look at a point of the face (or fluid surface) that the ray really hits.
					Vec3 aim = aim(pos);
					if (aim == null) {
						if (!closer) {
							closer = true;
							approach = new GotoTask(agent, Pathfinder.withinReach(pos, 2.2), "a spot closer to " + pos.toShortString(), false);
							return Status.RUNNING;
						}
						throw new Failure("cannot see the " + face.getName() + " face of " + Blocks.id(level.getBlockState(pos))
								+ " at " + pos.toShortString() + " (" + hint(agent.getMainHandItem()) + ")");
					}
					lookAt(aim);
					r = agent.gameMode.useItem(agent, level, agent.getMainHandItem(), InteractionHand.MAIN_HAND);
				}
				blocks.addProperty("after", Blocks.toString(level.getBlockState(pos)));
				blocks.addProperty("frontAfter", Blocks.toString(level.getBlockState(pos.relative(face))));
				result.add("pos", Json.blockPos(pos));
				result.addProperty("face", face.getName());
				result.add("blocks", blocks);
			} else {
				r = agent.gameMode.useItem(agent, agent.serverLevel(), agent.getMainHandItem(), InteractionHand.MAIN_HAND);
			}
		} finally {
			agent.setShiftKeyDown(false);
		}
		agent.swing(InteractionHand.MAIN_HAND);
		result.addProperty("outcome", r.consumesAction() ? "done" : "nothing happened");
		result.add("heldAfter", stack(agent.getMainHandItem()));
		if (r.consumesAction()) {
			agent.activity(net.minecraft.network.chat.Component.translatable("mcmcp.activity.used",
					before.isEmpty() ? net.minecraft.network.chat.Component.translatable("mcmcp.activity.empty_hand") : before.getHoverName(),
					entity != null ? entity.getName() : pos != null ? agent.serverLevel().getBlockState(pos).getBlock().getName()
							: net.minecraft.network.chat.Component.translatable("mcmcp.activity.air")));
		}
		if (!r.consumesAction()) {
			throw new Failure("nothing happened using " + (before.isEmpty() ? "an empty hand" : Inventories.id(before.getItem()))
					+ (entity != null ? " on the " + type(entity) : pos != null ? " on " + Blocks.id(agent.serverLevel().getBlockState(pos))
					+ " (" + face.getName() + " face) at " + pos.toShortString() : "")
					+ ": " + hint(before));
		}
		return Status.DONE;
	}

	private static String hint(ItemStack held) {
		String id = held.isEmpty() ? "" : BuiltInRegistries.ITEM.getKey(held.getItem()).getPath();
		if (id.endsWith("_hoe")) {
			return "hoes till dirt or grass with air above it (click its top face)";
		}
		if (id.equals("bucket")) {
			return "an empty bucket scoops a water or lava source block: use pos = the source";
		}
		if (id.endsWith("_bucket")) {
			return "pour by clicking the block next to the target cell (e.g. the block below it, face up)";
		}
		return "check the item, the block or animal (adult, not in love), and the face";
	}

	/**
	 * A point on the clicked face (or on the surface of a fluid at {@code pos}) that a ray from
	 * the eyes reaches first, as the item's own ray cast will be; null if none can be seen.
	 */
	@Nullable
	private Vec3 aim(BlockPos pos) {
		var level = agent.serverLevel();
		var fluid = level.getFluidState(pos);
		boolean emptyBucket = agent.getMainHandItem().is(net.minecraft.world.item.Items.BUCKET);
		var fluidMode = fluid.isEmpty() ? net.minecraft.world.level.ClipContext.Fluid.NONE
				: emptyBucket ? net.minecraft.world.level.ClipContext.Fluid.SOURCE_ONLY : net.minecraft.world.level.ClipContext.Fluid.ANY;
		Vec3 eye = agent.getEyePosition();
		double range = agent.blockInteractionRange();
		double[] grid = {0, -0.25, 0.25, -0.42, 0.42};
		for (double u : grid) {
			for (double v : grid) {
				Vec3 p;
				if (!fluid.isEmpty()) {
					p = new Vec3(pos.getX() + 0.5 + u, pos.getY() + fluid.getHeight(level, pos) - 0.02, pos.getZ() + 0.5 + v);
				} else {
					Vec3 c = Vec3.atCenterOf(pos).add(Vec3.atLowerCornerOf(face.getNormal()).scale(0.499));
					p = switch (face.getAxis()) {
						case X -> c.add(0, u, v);
						case Y -> c.add(u, 0, v);
						case Z -> c.add(u, v, 0);
					};
				}
				Vec3 end = eye.add(p.subtract(eye).normalize().scale(range));
				var hit = level.clip(new net.minecraft.world.level.ClipContext(eye, end, net.minecraft.world.level.ClipContext.Block.OUTLINE, fluidMode, agent));
				if (hit.getType() == net.minecraft.world.phys.HitResult.Type.BLOCK && hit.getBlockPos().equals(pos)
						&& (!fluid.isEmpty() || hit.getDirection() == face)) {
					return p;
				}
			}
		}
		return null;
	}

	private void lookAt(Vec3 p) {
		Vec3 eye = agent.getEyePosition();
		double dx = p.x - eye.x, dy = p.y - eye.y, dz = p.z - eye.z;
		float yaw = (float) Math.toDegrees(Math.atan2(-dx, dz));
		float pitch = (float) Math.toDegrees(-Math.atan2(dy, Math.sqrt(dx * dx + dz * dz)));
		agent.setYRot(yaw);
		agent.setYHeadRot(yaw);
		agent.setXRot(pitch);
	}

	private static String type(Entity e) {
		return BuiltInRegistries.ENTITY_TYPE.getKey(e.getType()).toString();
	}

	private static JsonObject stack(ItemStack s) {
		JsonObject o = new JsonObject();
		o.addProperty("item", Inventories.id(s.getItem()));
		o.addProperty("count", s.getCount());
		return o;
	}
}
