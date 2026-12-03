package dev.haochen.mcmcp.gametest;

import com.google.gson.JsonObject;
import dev.haochen.mcmcp.McMcpMod;
import dev.haochen.mcmcp.agent.AgentPlayer;
import dev.haochen.mcmcp.api.AgentApiAccess;
import dev.haochen.mcmcp.api.Json;
import dev.haochen.mcmcp.jobs.Job;
import dev.haochen.mcmcp.net.RpcException;
import net.fabricmc.fabric.api.gametest.v1.FabricGameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestAssertException;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.Difficulty;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.monster.Husk;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;

/** Regression tests for problems found in a long real survival session (see decisions D35). */
public class AgentFeedbackGameTests implements FabricGameTest {
	private static final String EMPTY = FabricGameTest.EMPTY_STRUCTURE;

	@GameTest(template = EMPTY, batch = "agent_fb_death", timeoutTicks = 400)
	public void deadAgentReportsTheCauseAndRespawnsUnderItsName(GameTestHelper helper) {
		AgentPlayer a = spawn(helper, "DeadAgent", new BlockPos(1, 0, 1));
		Husk husk = helper.spawn(EntityType.HUSK, new BlockPos(6, 0, 6));
		husk.setNoAi(true);
		JsonObject go = params("DeadAgent");
		go.add("pos", Json.blockPos(helper.absolutePos(new BlockPos(6, 0, 1))));
		int[] jobs = new int[1];
		helper.startSequence()
				.thenIdle(65) // players cannot be hurt for 3 s after joining
				.thenExecute(() -> {
					jobs[0] = start("agent.goto", go);
					helper.assertTrue(a.hurt(helper.getLevel().damageSources().mobAttack(husk), 1000) && a.isDeadOrDying(), "killed");
				})
				.thenIdle(30) // vanilla removes a dead player from the world after 20 ticks
				.thenExecute(() -> {
					int job = jobs[0];
					husk.discard();
					Job j = McMcpMod.services().jobs().get(job);
					helper.assertTrue(j.state() == Job.State.FAILED && j.toJson().get("error").getAsString().contains("minecraft:husk"),
							"job names the killer: " + j.toJson());
					JsonObject state = AgentApiAccess.call("agent.getState", params("DeadAgent"));
					helper.assertTrue(state.get("dead").getAsBoolean() && state.getAsJsonObject("lastDeath").get("cause").getAsString().equals("mob"),
							"state shows the death: " + state);
					try {
						AgentApiAccess.call("agent.goto", go);
						throw new GameTestAssertException("expected 'is dead'");
					} catch (RpcException e) {
						helper.assertTrue(e.getMessage().contains("is dead") && e.getMessage().contains("agent_spawn"), e.getMessage());
					}
					JsonObject again = params("DeadAgent");
					again.add("pos", Json.blockPos(helper.absolutePos(new BlockPos(1, 0, 1))));
					JsonObject revived = AgentApiAccess.call("agent.spawn", again);
					helper.assertTrue(!revived.get("dead").getAsBoolean() && revived.get("health").getAsFloat() == 20, "revived: " + revived);
					helper.assertTrue(revived.has("lastDeath"), "the last death is still reported after respawn");
					AgentPlayer b = McMcpMod.services().agents().get("DeadAgent");
					helper.assertTrue(b != a && b.isAlive(), "a fresh agent under the same name");
					despawn("DeadAgent");
				})
				.thenSucceed();
	}

	@GameTest(template = EMPTY, batch = "agent_fb_giveup", timeoutTicks = 1200)
	public void reflexGivesUpOnAnUnreachableMobAndTheJobContinues(GameTestHelper helper) {
		var server = helper.getLevel().getServer();
		Difficulty before = server.getWorldData().getDifficulty();
		server.setDifficulty(Difficulty.NORMAL, true);
		for (int y = 0; y < 5; y++) {
			helper.setBlock(new BlockPos(4, y, 4), Blocks.STONE);
		}
		AgentPlayer a = spawn(helper, "GiveUpAgent", new BlockPos(2, 0, 2));
		reflexes("GiveUpAgent", true, false);
		Husk husk = helper.spawn(EntityType.HUSK, new BlockPos(4, 5, 4)); // on a 5-high pillar: in sight, out of reach
		husk.setNoAi(true);
		husk.setTarget(a);
		JsonObject go = params("GiveUpAgent");
		go.add("pos", Json.blockPos(helper.absolutePos(new BlockPos(7, 0, 1))));
		int[] job = {start("agent.goto", go)};
		boolean[] fought = {false};
		helper.startSequence()
				.thenWaitUntil(() -> {
					fought[0] |= a.reflexes().active();
					done(helper, job[0]);
				})
				.thenExecute(() -> {
					server.setDifficulty(before, true);
					JsonObject state = AgentApiAccess.call("agent.getState", params("GiveUpAgent"));
					helper.assertTrue(fought[0], "the reflex engaged first");
					helper.assertTrue(state.getAsJsonObject("reflexes").has("lastGaveUp") && !a.reflexes().active(),
							"gave up on the husk: " + state);
					husk.discard();
					despawn("GiveUpAgent");
				})
				.thenSucceed();
	}

	@GameTest(template = EMPTY, batch = "agent_fb_door", timeoutTicks = 600)
	public void opensDoorsInsteadOfBreakingThem(GameTestHelper helper) {
		// A wall across x = 4 with an oak door in the middle.
		for (int z = 0; z <= 8; z++) {
			for (int y = 0; y <= 2; y++) {
				helper.setBlock(new BlockPos(4, y, z), Blocks.STONE_BRICKS);
			}
		}
		BlockState door = Blocks.OAK_DOOR.defaultBlockState().setValue(DoorBlock.FACING, Direction.EAST);
		helper.setBlock(new BlockPos(4, 0, 4), door.setValue(DoorBlock.HALF, DoubleBlockHalf.LOWER));
		helper.setBlock(new BlockPos(4, 1, 4), door.setValue(DoorBlock.HALF, DoubleBlockHalf.UPPER));
		AgentPlayer a = spawn(helper, "DoorAgent", new BlockPos(1, 0, 4));
		a.getInventory().add(new ItemStack(Items.IRON_AXE));
		JsonObject go = params("DoorAgent");
		go.add("pos", Json.blockPos(helper.absolutePos(new BlockPos(7, 0, 4))));
		go.addProperty("dig", true); // even when digging is allowed, the door is opened, not broken
		int[] job = {start("agent.goto", go)};
		helper.startSequence()
				.thenWaitUntil(() -> done(helper, job[0]))
				.thenIdle(5)
				.thenExecute(() -> {
					helper.assertTrue(a.blockPosition().closerThan(helper.absolutePos(new BlockPos(7, 0, 4)), 1.5), "went through");
					BlockState after = helper.getBlockState(new BlockPos(4, 0, 4));
					helper.assertTrue(after.is(Blocks.OAK_DOOR), "the door is still there");
					helper.assertTrue(!after.getValue(DoorBlock.OPEN), "and closed again behind it");
					helper.assertTrue(result(job[0]).get("doorsOpened").getAsInt() == 1, "reported: " + result(job[0]));
					despawn("DoorAgent");
				})
				.thenSucceed();
	}

	@GameTest(template = EMPTY, batch = "agent_fb_cave", timeoutTicks = 800)
	public void digsDownIntoACaveBelow(GameTestHelper helper) {
		// A 5x5x5 stone block with a 3x3x3 hollow inside; the agent stands on top.
		for (int x = 2; x <= 6; x++) {
			for (int y = 0; y <= 4; y++) {
				for (int z = 2; z <= 6; z++) {
					boolean inside = x >= 3 && x <= 5 && y >= 1 && y <= 3 && z >= 3 && z <= 5;
					helper.setBlock(new BlockPos(x, y, z), inside ? Blocks.AIR : Blocks.STONE);
				}
			}
		}
		AgentPlayer a = spawn(helper, "CaveAgent", new BlockPos(4, 5, 4));
		a.getInventory().add(new ItemStack(Items.IRON_PICKAXE));
		JsonObject go = params("CaveAgent");
		go.add("pos", Json.blockPos(helper.absolutePos(new BlockPos(4, 1, 4))));
		go.addProperty("dig", true);
		int[] job = {start("agent.goto", go)};
		helper.startSequence()
				.thenWaitUntil(() -> done(helper, job[0]))
				.thenExecute(() -> {
					helper.assertTrue(a.blockPosition().getY() == helper.absolutePos(new BlockPos(4, 1, 4)).getY(), "in the cave: " + a.blockPosition());
					despawn("CaveAgent");
				})
				.thenSucceed();
	}

	@GameTest(template = EMPTY, batch = "agent_fb_canopy", timeoutTicks = 800)
	public void getsDownFromATreeTopWithoutDigging(GameTestHelper helper) {
		BlockState leaves = Blocks.OAK_LEAVES.defaultBlockState().setValue(LeavesBlock.PERSISTENT, true);
		for (int x = 3; x <= 5; x++) {
			for (int y = 0; y <= 5; y++) {
				for (int z = 3; z <= 5; z++) {
					helper.setBlock(new BlockPos(x, y, z), leaves);
				}
			}
		}
		AgentPlayer a = spawn(helper, "LeafAgent", new BlockPos(4, 6, 4));
		helper.assertTrue(a.blockPosition().equals(helper.absolutePos(new BlockPos(4, 6, 4))), "stands on the tree top: " + a.blockPosition());
		JsonObject go = params("LeafAgent");
		go.add("pos", Json.blockPos(helper.absolutePos(new BlockPos(1, 0, 1))));
		int[] job = {start("agent.goto", go)};
		helper.startSequence()
				.thenWaitUntil(() -> done(helper, job[0]))
				.thenExecute(() -> {
					helper.assertTrue(a.blockPosition().closerThan(helper.absolutePos(new BlockPos(1, 0, 1)), 1.5), "on the ground: " + a.blockPosition()
							+ " " + result(job[0]));
					helper.assertTrue(a.getHealth() > 10, "survived the way down: " + a.getHealth());
					despawn("LeafAgent");
				})
				.thenSucceed();
	}

	@GameTest(template = EMPTY, batch = "agent_fb_minor", timeoutTicks = 600)
	public void equipmentToolBreaksAndUnwatchingASpectator(GameTestHelper helper) {
		helper.setBlock(new BlockPos(4, 0, 4), Blocks.STONE);
		AgentPlayer a = spawn(helper, "MinorAgent", new BlockPos(1, 0, 1));
		a.getInventory().add(new ItemStack(Items.IRON_LEGGINGS));
		JsonObject eq = params("MinorAgent");
		eq.addProperty("item", "minecraft:iron_leggings");
		eq.addProperty("slot", "legs");
		JsonObject state = AgentApiAccess.call("agent.equip", eq);
		helper.assertTrue(a.getItemBySlot(EquipmentSlot.LEGS).is(Items.IRON_LEGGINGS)
				&& !state.getAsJsonArray("inventory").toString().contains("iron_leggings"), "worn, not listed twice: " + state);
		ItemStack worn = new ItemStack(Items.STONE_PICKAXE);
		worn.setDamageValue(worn.getMaxDamage() - 1);
		a.getInventory().add(worn);
		JsonObject mine = params("MinorAgent");
		mine.add("pos", Json.blockPos(helper.absolutePos(new BlockPos(4, 0, 4))));
		int[] job = {start("agent.mineBlock", mine)};
		AgentPlayer viewer = spawn(helper, "SpecAgent", new BlockPos(7, 0, 7));
		viewer.setGameMode(GameType.SPECTATOR); // spectating without agent_watch
		helper.startSequence()
				.thenWaitUntil(() -> done(helper, job[0]))
				.thenExecute(() -> {
					String events = McMcpMod.services().jobs().get(job[0]).toJson().toString();
					helper.assertTrue(events.contains("stone_pickaxe broke"), "the broken tool is reported: " + events);
					JsonObject stop = params("MinorAgent");
					stop.addProperty("player", "SpecAgent");
					stop.addProperty("stop", true);
					JsonObject r = AgentApiAccess.call("agent.watch", stop);
					helper.assertTrue(r.get("restored").getAsBoolean() && viewer.gameMode.getGameModeForPlayer() != GameType.SPECTATOR,
							"a spectator is restored even without agent_watch: " + r);
					despawn("MinorAgent");
					despawn("SpecAgent");
				})
				.thenSucceed();
	}

	// ---- helpers ----

	private static AgentPlayer spawn(GameTestHelper helper, String name, BlockPos at) {
		JsonObject p = params(name);
		p.add("pos", Json.blockPos(helper.absolutePos(at)));
		AgentApiAccess.call("agent.spawn", p);
		AgentPlayer a = McMcpMod.services().agents().get(name);
		a.getInventory().clearContent();
		a.setHealth(a.getMaxHealth());
		a.getFoodData().setFoodLevel(20);
		return a;
	}

	private static void reflexes(String name, boolean defend, boolean eat) {
		JsonObject p = params(name);
		p.addProperty("autoDefend", defend);
		p.addProperty("autoEat", eat);
		AgentApiAccess.call("agent.setReflexes", p);
	}

	private static void despawn(String name) {
		AgentApiAccess.call("agent.despawn", params(name));
	}

	private static JsonObject params(String agent) {
		JsonObject p = new JsonObject();
		p.addProperty("agent", agent);
		return p;
	}

	private static int start(String method, JsonObject params) {
		return AgentApiAccess.call(method, params).get("jobId").getAsInt();
	}

	private static JsonObject result(int id) {
		return McMcpMod.services().jobs().get(id).toJson().getAsJsonObject("result");
	}

	private static void done(GameTestHelper helper, int id) {
		Job j = McMcpMod.services().jobs().get(id);
		if (!j.state().finished()) {
			throw new GameTestAssertException("job " + id + " still " + j.state().id() + ": " + j.toJson());
		}
		helper.assertTrue(j.state() == Job.State.DONE, "job finished: " + j.toJson());
	}
}
