package dev.haochen.mcmcp.gametest;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.haochen.mcmcp.McMcpMod;
import dev.haochen.mcmcp.agent.AgentPlayer;
import dev.haochen.mcmcp.api.AgentApiAccess;
import dev.haochen.mcmcp.api.Json;
import dev.haochen.mcmcp.jobs.Job;
import net.fabricmc.fabric.api.gametest.v1.FabricGameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestAssertException;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.animal.Cow;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.BedBlock;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.WallTorchBlock;
import net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BedPart;
import net.minecraft.world.level.block.state.properties.DoorHingeSide;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.level.material.Fluids;

/** Survival play abilities added after the second real-play report (see decisions D36). */
public class AgentPlayGameTests implements FabricGameTest {
	private static final String EMPTY = FabricGameTest.EMPTY_STRUCTURE;

	@GameTest(template = EMPTY, batch = "agent_play_use", timeoutTicks = 600)
	public void useItemTillsScoopsAndPours(GameTestHelper helper) {
		// Ground at y = 0 with a dirt block and a one-block pond, like natural terrain.
		for (int x = 0; x <= 7; x++) {
			for (int z = 0; z <= 8; z++) {
				helper.setBlock(new BlockPos(x, 0, z), Blocks.STONE);
			}
		}
		helper.setBlock(new BlockPos(4, 0, 2), Blocks.DIRT);
		helper.setBlock(new BlockPos(4, 0, 6), Blocks.WATER);
		AgentPlayer a = spawn(helper, "UseAgent", new BlockPos(1, 1, 4));
		a.getInventory().add(new ItemStack(Items.WOODEN_HOE));
		a.getInventory().add(new ItemStack(Items.BUCKET));
		int[] job = new int[1];
		helper.startSequence()
				.thenExecute(() -> job[0] = start("agent.useItem", use("UseAgent", "minecraft:wooden_hoe", new BlockPos(4, 0, 2), helper)))
				.thenWaitUntil(() -> done(helper, job[0]))
				.thenExecute(() -> {
					helper.assertBlockPresent(Blocks.FARMLAND, new BlockPos(4, 0, 2));
					job[0] = start("agent.useItem", use("UseAgent", "minecraft:bucket", new BlockPos(4, 0, 6), helper));
				})
				.thenWaitUntil(() -> done(helper, job[0]))
				.thenExecute(() -> {
					helper.assertTrue(helper.getBlockState(new BlockPos(4, 0, 6)).getFluidState().isEmpty(), "scooped: " + result(job[0]));
					helper.assertTrue(a.getMainHandItem().is(Items.WATER_BUCKET), "holds a water bucket");
					// Pour it back: click the floor of the empty cell.
					job[0] = start("agent.useItem", use("UseAgent", "minecraft:water_bucket", new BlockPos(4, -1, 6), helper));
				})
				.thenWaitUntil(() -> done(helper, job[0]))
				.thenExecute(() -> {
					helper.assertTrue(helper.getBlockState(new BlockPos(4, 0, 6)).getFluidState().getType() == Fluids.WATER,
							"poured: " + result(job[0]));
					helper.assertTrue(a.getMainHandItem().is(Items.BUCKET), "the bucket is empty again");
					despawn("UseAgent");
				})
				.thenSucceed();
	}

	@GameTest(template = EMPTY, batch = "agent_play_feed", timeoutTicks = 600)
	public void feedsTwoCowsSoTheyBreed(GameTestHelper helper) {
		Cow c1 = helper.spawn(EntityType.COW, new BlockPos(5, 0, 2));
		Cow c2 = helper.spawn(EntityType.COW, new BlockPos(5, 0, 5));
		c1.setNoAi(true);
		c2.setNoAi(true);
		AgentPlayer a = spawn(helper, "FeedAgent", new BlockPos(1, 0, 3));
		a.getInventory().add(new ItemStack(Items.WHEAT, 2));
		JsonObject p = params("FeedAgent");
		p.addProperty("item", "minecraft:wheat");
		p.addProperty("entity", "minecraft:cow");
		int[] job = new int[1];
		helper.startSequence()
				.thenExecute(() -> job[0] = start("agent.useItem", p))
				.thenWaitUntil(() -> done(helper, job[0]))
				.thenExecute(() -> job[0] = start("agent.useItem", p))
				.thenWaitUntil(() -> done(helper, job[0]))
				.thenExecute(() -> {
					helper.assertTrue(c1.isInLove() && c2.isInLove(), "both cows are in love");
					helper.assertTrue(!a.getInventory().contains(new ItemStack(Items.WHEAT)), "the wheat was used");
					c1.discard();
					c2.discard();
					despawn("FeedAgent");
				})
				.thenSucceed();
	}

	@GameTest(template = EMPTY, batch = "agent_play_place", timeoutTicks = 800)
	public void placesBedsAndDoorsWholeAndTorchesOnWalls(GameTestHelper helper) {
		helper.setBlock(new BlockPos(5, 0, 6), Blocks.STONE);
		helper.setBlock(new BlockPos(5, 1, 6), Blocks.STONE);
		AgentPlayer a = spawn(helper, "PlaceAgent", new BlockPos(1, 0, 5));
		a.getInventory().add(new ItemStack(Items.RED_BED));
		a.getInventory().add(new ItemStack(Items.OAK_DOOR));
		a.getInventory().add(new ItemStack(Items.TORCH));
		BlockState bed = Blocks.RED_BED.defaultBlockState().setValue(BedBlock.FACING, Direction.NORTH).setValue(BedBlock.PART, BedPart.FOOT);
		BlockState door = Blocks.OAK_DOOR.defaultBlockState().setValue(DoorBlock.FACING, Direction.WEST)
				.setValue(DoorBlock.HINGE, DoorHingeSide.RIGHT).setValue(DoorBlock.HALF, DoubleBlockHalf.LOWER);
		int[] job = new int[1];
		helper.startSequence()
				// Asking for the head half places the whole bed from its foot, like the bed item.
				.thenExecute(() -> job[0] = start("agent.placeBlock", place("PlaceAgent", new BlockPos(3, 0, 2),
						Blocks.RED_BED.defaultBlockState().setValue(BedBlock.FACING, Direction.NORTH).setValue(BedBlock.PART, BedPart.HEAD), helper)))
				.thenWaitUntil(() -> done(helper, job[0]))
				.thenIdle(2)
				.thenExecute(() -> {
					helper.assertTrue(helper.getBlockState(new BlockPos(3, 0, 3)) == bed, "bed foot: " + helper.getBlockState(new BlockPos(3, 0, 3)));
					helper.assertTrue(helper.getBlockState(new BlockPos(3, 0, 2)) == bed.setValue(BedBlock.PART, BedPart.HEAD), "bed head");
					job[0] = start("agent.placeBlock", place("PlaceAgent", new BlockPos(6, 0, 3), door, helper));
				})
				.thenWaitUntil(() -> done(helper, job[0]))
				.thenIdle(2)
				.thenExecute(() -> {
					helper.assertTrue(helper.getBlockState(new BlockPos(6, 0, 3)) == door, "door lower: " + helper.getBlockState(new BlockPos(6, 0, 3)));
					helper.assertTrue(helper.getBlockState(new BlockPos(6, 1, 3)) == door.setValue(DoorBlock.HALF, DoubleBlockHalf.UPPER),
							"door upper: " + helper.getBlockState(new BlockPos(6, 1, 3)));
					// Nothing under (5,1,7): the torch goes on the stone wall to the north.
					job[0] = start("agent.placeBlock", place("PlaceAgent", new BlockPos(5, 1, 7), Blocks.TORCH.defaultBlockState(), helper));
				})
				.thenWaitUntil(() -> done(helper, job[0]))
				.thenExecute(() -> {
					BlockState t = helper.getBlockState(new BlockPos(5, 1, 7));
					helper.assertTrue(t.is(Blocks.WALL_TORCH) && !helper.getBlockState(new BlockPos(5, 1, 7)
							.relative(t.getValue(WallTorchBlock.FACING).getOpposite())).isAir(), "a torch on a wall: " + t);
					helper.assertTrue(a.getInventory().isEmpty(), "all items used");
					despawn("PlaceAgent");
				})
				.thenSucceed();
	}

	@GameTest(template = EMPTY, batch = "agent_play_tunnel", timeoutTicks = 2000)
	public void tunnelStopsBeforeWaterMinesOresAndMinesThemOnTheWayBack(GameTestHelper helper) {
		for (int x = 2; x <= 12; x++) {
			for (int y = 0; y <= 2; y++) {
				for (int z = 1; z <= 5; z++) {
					helper.setBlock(new BlockPos(x, y, z), Blocks.STONE);
				}
			}
		}
		helper.setBlock(new BlockPos(6, 1, 2), Blocks.COAL_ORE);     // in the wall
		helper.setBlock(new BlockPos(6, 1, 1), Blocks.COAL_ORE);     // the rest of its vein, deeper in
		helper.setBlock(new BlockPos(10, 1, 4), Blocks.WATER);
		helper.setBlock(new BlockPos(9, 0, 4), Blocks.DIAMOND_ORE);  // next to the water's cell? no: next to (9,1,4)
		helper.setBlock(new BlockPos(9, 1, 4), Blocks.STONE);
		helper.setBlock(new BlockPos(9, 2, 4), Blocks.STONE);
		helper.setBlock(new BlockPos(10, 0, 4), Blocks.STONE);
		AgentPlayer a = spawn(helper, "TunnelAgent", new BlockPos(1, 0, 3));
		a.getInventory().add(new ItemStack(Items.IRON_PICKAXE));
		JsonObject p = params("TunnelAgent");
		p.addProperty("direction", "east");
		p.addProperty("length", 20);
		JsonObject back = params("TunnelAgent");
		back.addProperty("direction", "west");
		back.addProperty("length", 6);
		int[] job = {start("agent.tunnel", p)};
		helper.startSequence()
				.thenWaitUntil(() -> done(helper, job[0]))
				.thenExecute(() -> {
					JsonObject r = result(job[0]);
					helper.assertTrue(r.get("steps").getAsInt() == 8 && r.get("stopped").getAsString().contains("water"), "stopped before the water: " + r);
					helper.assertTrue(a.blockPosition().equals(helper.absolutePos(new BlockPos(9, 0, 3))), "at the end: " + a.blockPosition());
					helper.assertTrue(helper.getBlockState(new BlockPos(10, 1, 4)).getFluidState().isSource(), "the water stayed put");
					helper.assertTrue(r.getAsJsonObject("oresMined").get("minecraft:coal_ore").getAsInt() == 2, "mined the coal vein: " + r);
					helper.assertTrue(r.getAsJsonObject("oresMined").get("minecraft:diamond_ore").getAsInt() == 1, "mined the diamond: " + r);
					helper.assertTrue(a.getInventory().countItem(Items.COAL) == 2 && a.getInventory().countItem(Items.DIAMOND) == 1, "picked up the drops");
					// Walking back through the tunnel: an ore that shows up in the wall is mined too.
					helper.setBlock(new BlockPos(5, 1, 4), Blocks.DIAMOND_ORE);
					job[0] = start("agent.tunnel", back);
				})
				.thenWaitUntil(() -> done(helper, job[0]))
				.thenExecute(() -> {
					JsonObject r = result(job[0]);
					helper.assertBlockNotPresent(Blocks.DIAMOND_ORE, new BlockPos(5, 1, 4));
					helper.assertTrue(a.getInventory().countItem(Items.DIAMOND) == 2, "second diamond: " + r);
					despawn("TunnelAgent");
				})
				.thenSucceed();
	}

	@GameTest(template = EMPTY, batch = "agent_play_lava_ore", timeoutTicks = 600)
	public void tunnelLeavesOresNextToLava(GameTestHelper helper) {
		// Sealed in stone (no water from other tests can flow in); the agent starts in a pocket at (1,1,3).
		for (int x = 0; x <= 6; x++) {
			for (int y = 0; y <= 4; y++) {
				for (int z = 0; z <= 6; z++) {
					helper.setBlock(new BlockPos(x, y, z), Blocks.STONE);
				}
			}
		}
		helper.setBlock(new BlockPos(1, 1, 3), Blocks.AIR);
		helper.setBlock(new BlockPos(1, 2, 3), Blocks.AIR);
		helper.setBlock(new BlockPos(3, 2, 2), Blocks.DIAMOND_ORE);
		helper.setBlock(new BlockPos(3, 2, 1), Blocks.LAVA);
		AgentPlayer a = spawn(helper, "LavaOreAgent", new BlockPos(1, 1, 3));
		a.getInventory().add(new ItemStack(Items.IRON_PICKAXE));
		JsonObject p = params("LavaOreAgent");
		p.addProperty("direction", "east");
		p.addProperty("length", 4);
		int[] job = {start("agent.tunnel", p)};
		helper.startSequence()
				.thenWaitUntil(() -> done(helper, job[0]))
				.thenExecute(() -> {
					JsonObject r = result(job[0]);
					helper.assertBlockPresent(Blocks.DIAMOND_ORE, new BlockPos(3, 2, 2));
					var seen = r.getAsJsonArray("oresSeen");
					helper.assertTrue(r.get("steps").getAsInt() == 4 && seen.size() == 1
							&& seen.get(0).getAsJsonObject().get("left").getAsString().contains("lava"), "reported: " + r);
					despawn("LavaOreAgent");
				})
				.thenSucceed();
	}

	@GameTest(template = EMPTY, batch = "agent_play_up_ore", timeoutTicks = 1200)
	public void upStaircaseMinesDiamondsItPasses(GameTestHelper helper) {
		// A solid hill; the staircase goes up east from (1,0,3). Diamonds beside the steps.
		for (int x = 2; x <= 7; x++) {
			for (int y = 0; y <= 6; y++) {
				for (int z = 1; z <= 5; z++) {
					helper.setBlock(new BlockPos(x, y, z), Blocks.STONE);
				}
			}
		}
		helper.setBlock(new BlockPos(3, 2, 4), Blocks.DIAMOND_ORE); // beside the head of the 2nd step
		helper.setBlock(new BlockPos(4, 4, 3), Blocks.DIAMOND_ORE); // in the ceiling of a later step
		AgentPlayer a = spawn(helper, "UpOreAgent", new BlockPos(1, 0, 3));
		a.getInventory().add(new ItemStack(Items.IRON_PICKAXE));
		JsonObject p = params("UpOreAgent");
		p.addProperty("direction", "east");
		p.addProperty("length", 4);
		p.addProperty("mode", "up");
		int[] job = {start("agent.tunnel", p)};
		helper.startSequence()
				.thenWaitUntil(() -> done(helper, job[0]))
				.thenExecute(() -> {
					JsonObject r = result(job[0]);
					helper.assertBlockNotPresent(Blocks.DIAMOND_ORE, new BlockPos(3, 2, 4));
					helper.assertBlockNotPresent(Blocks.DIAMOND_ORE, new BlockPos(4, 4, 3));
					helper.assertTrue(a.getInventory().countItem(Items.DIAMOND) == 2, "both diamonds picked up: " + r);
					despawn("UpOreAgent");
				})
				.thenSucceed();
	}

	@GameTest(template = EMPTY, batch = "agent_play_wade", timeoutTicks = 600)
	public void wadesThroughShallowWater(GameTestHelper helper) {
		// A platform at y = 0 with a pool across it (x 4..6) and walls along both sides: no way around.
		for (int x = 0; x <= 7; x++) {
			for (int z = 0; z <= 8; z++) {
				boolean pool = x >= 4 && x <= 6 && z >= 1 && z <= 7;
				helper.setBlock(new BlockPos(x, 0, z), pool ? Blocks.WATER : Blocks.STONE);
				if (z == 0 || z == 8) {
					helper.setBlock(new BlockPos(x, 1, z), Blocks.STONE);
					helper.setBlock(new BlockPos(x, 2, z), Blocks.STONE);
				}
			}
		}
		AgentPlayer a = spawn(helper, "WadeAgent", new BlockPos(1, 1, 4));
		JsonObject go = params("WadeAgent");
		go.add("pos", Json.blockPos(helper.absolutePos(new BlockPos(7, 1, 4))));
		int[] job = new int[1];
		helper.startSequence()
				.thenIdle(5)
				.thenExecute(() -> job[0] = start("agent.goto", go))
				.thenWaitUntil(() -> done(helper, job[0]))
				.thenExecute(() -> {
					helper.assertTrue(a.blockPosition().closerThan(helper.absolutePos(new BlockPos(7, 1, 4)), 1.5), "crossed: " + a.blockPosition());
					despawn("WadeAgent");
				})
				.thenSucceed();
	}

	@GameTest(template = EMPTY, batch = "agent_play_build", timeoutTicks = 1200)
	public void buildClearsAirAndFillsAFoundation(GameTestHelper helper) {
		helper.setBlock(new BlockPos(3, 2, 3), Blocks.DIRT); // a bump where the blueprint has air
		AgentPlayer a = spawn(helper, "FoundAgent", new BlockPos(1, 0, 1));
		a.getInventory().add(new ItemStack(Items.OAK_PLANKS, 4));
		a.getInventory().add(new ItemStack(Items.COBBLESTONE, 4));
		JsonObject build = params("FoundAgent");
		build.add("blueprint", JsonParser.parseString(
				"{\"palette\":{\"P\":\"minecraft:oak_planks\",\".\":\"minecraft:air\"},\"layers\":[[\"PP\",\"PP\"],[\"..\",\"..\"]]}"));
		build.add("origin", Json.blockPos(helper.absolutePos(new BlockPos(3, 1, 3))));
		build.addProperty("clearAir", true);
		build.addProperty("fillBelow", "minecraft:cobblestone");
		int[] job = {start("agent.buildBlueprint", build)};
		helper.startSequence()
				.thenWaitUntil(() -> done(helper, job[0]))
				.thenExecute(() -> {
					JsonObject r = result(job[0]);
					helper.assertTrue(r.get("cleared").getAsInt() == 1 && r.get("foundationBlocks").getAsInt() == 4, "result: " + r);
					helper.assertBlockNotPresent(Blocks.DIRT, new BlockPos(3, 2, 3));
					for (int x = 3; x <= 4; x++) {
						for (int z = 3; z <= 4; z++) {
							helper.assertBlockPresent(Blocks.COBBLESTONE, new BlockPos(x, 0, z));
							helper.assertBlockPresent(Blocks.OAK_PLANKS, new BlockPos(x, 1, z));
						}
					}
					despawn("FoundAgent");
				})
				.thenSucceed();
	}

	@GameTest(template = EMPTY, batch = "agent_play_furnace", timeoutTicks = 400)
	public void fuelGoesIntoTheFuelSlotOfABusyFurnace(GameTestHelper helper) {
		helper.setBlock(new BlockPos(3, 0, 3), Blocks.FURNACE);
		var furnace = (AbstractFurnaceBlockEntity) helper.getBlockEntity(new BlockPos(3, 0, 3));
		furnace.setItem(0, new ItemStack(Items.RAW_IRON, 8));
		AgentPlayer a = spawn(helper, "FuelAgent", new BlockPos(1, 0, 3));
		a.getInventory().add(new ItemStack(Items.COAL, 3));
		JsonObject p = params("FuelAgent");
		p.add("pos", Json.blockPos(helper.absolutePos(new BlockPos(3, 0, 3))));
		p.addProperty("action", "deposit");
		JsonArray items = new JsonArray();
		items.add("minecraft:coal");
		p.add("items", items);
		int[] job = {start("agent.container", p)};
		helper.startSequence()
				.thenWaitUntil(() -> done(helper, job[0]))
				.thenExecute(() -> {
					// The furnace starts burning at once; what is left of the coal is in the fuel slot.
					helper.assertTrue(furnace.getItem(0).is(Items.RAW_IRON) && (furnace.getItem(1).is(Items.COAL) || furnace.getItem(1).isEmpty()),
							"fuel slot, not the input: " + furnace.getItem(0) + " / " + furnace.getItem(1));
					helper.assertTrue(!a.getInventory().contains(new ItemStack(Items.COAL)), "all coal went in");
					despawn("FuelAgent");
				})
				.thenSucceed();
	}

	@GameTest(template = EMPTY, batch = "agent_play_view", timeoutTicks = 200)
	public void spectatorViewCarriesInventoryAndCraftingFeed(GameTestHelper helper) {
		AgentPlayer a = spawn(helper, "ViewAgent", new BlockPos(1, 0, 1));
		a.getInventory().add(new ItemStack(Items.OAK_LOG, 2));
		JsonObject craft = params("ViewAgent");
		craft.addProperty("item", "minecraft:oak_planks");
		craft.addProperty("count", 4);
		AgentApiAccess.call("agent.craft", craft);
		var acts = a.activity(12);
		var last = acts.get(acts.size() - 1).text();
		helper.assertTrue(last.getContents() instanceof net.minecraft.network.chat.contents.TranslatableContents t
				&& t.getKey().equals("mcmcp.activity.crafted"), "crafting shows in the feed: " + last);
		// The payload survives the network codec.
		var items = new java.util.ArrayList<ItemStack>(a.getInventory().items);
		var payload = new dev.haochen.mcmcp.agent.AgentView.Payload(a.getId(), "ViewAgent", 20, 20, 20, 0, items, "", acts);
		var buf = new net.minecraft.network.RegistryFriendlyByteBuf(io.netty.buffer.Unpooled.buffer(), helper.getLevel().registryAccess());
		dev.haochen.mcmcp.agent.AgentView.Payload.CODEC.encode(buf, payload);
		var back = dev.haochen.mcmcp.agent.AgentView.Payload.CODEC.decode(buf);
		helper.assertTrue(back.items().size() == 36, "36 slots");
		helper.assertTrue(back.items().stream().anyMatch(st -> st.is(Items.OAK_PLANKS) && st.getCount() == 4), "planks: " + back.items());
		helper.assertTrue(back.activity().size() == acts.size() && back.activity().get(acts.size() - 1).text().getString().equals(last.getString()),
				"feed: " + back.activity());
		despawn("ViewAgent");
		helper.succeed();
	}

	private static JsonObject use(String agent, String item, BlockPos pos, GameTestHelper helper) {
		JsonObject p = params(agent);
		p.addProperty("item", item);
		p.add("pos", Json.blockPos(helper.absolutePos(pos)));
		p.addProperty("face", "up");
		return p;
	}

	private static JsonObject place(String agent, BlockPos pos, BlockState state, GameTestHelper helper) {
		JsonObject p = params(agent);
		p.add("pos", Json.blockPos(helper.absolutePos(pos)));
		p.addProperty("block", dev.haochen.mcmcp.world.Blocks.toString(state));
		return p;
	}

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
