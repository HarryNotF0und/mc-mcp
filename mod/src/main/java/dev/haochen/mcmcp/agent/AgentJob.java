package dev.haochen.mcmcp.agent;

import com.google.gson.JsonObject;
import dev.haochen.mcmcp.jobs.Job;
import dev.haochen.mcmcp.net.RpcException;
import net.minecraft.server.MinecraftServer;

/**
 * Runs an {@link AgentTask} as a parallel job, so it shows up in job.status, can be cancelled and
 * pushes job.finished. Fails with a clear reason if the agent dies, leaves, or runs out of time.
 */
public final class AgentJob extends Job {
	private final AgentManager manager;
	private final AgentPlayer agent;
	private final AgentTask task;
	private final int maxTicks;
	private int ticks;
	private boolean complete;
	private final long eventsFrom;
	private final String description;

	public AgentJob(AgentManager manager, AgentPlayer agent, String kind, String description, AgentTask task, int maxTicks) {
		super(kind, agent.getGameProfile().getName() + ": " + description, 0);
		this.manager = manager;
		this.agent = agent;
		this.task = task;
		this.maxTicks = maxTicks;
		this.eventsFrom = agent.eventSeq();
		this.description = description;
		agent.activity(net.minecraft.network.chat.Component.translatable("mcmcp.activity.job_started", description)
				.withStyle(net.minecraft.ChatFormatting.AQUA));
	}

	/** What it is doing, for spectators: the description and the current step if the task reports one. */
	public String label() {
		var r = task.result();
		return r.has("step") ? description + " — " + r.get("step").getAsString() : description;
	}

	@Override
	protected boolean parallel() {
		return true;
	}

	@Override
	protected int step(MinecraftServer server, int budget) {
		if (agent.isDeadOrDying()) {
			var d = agent.lastDeath();
			String by = d == null ? agent.getCombatTracker().getDeathMessage().getString() : d.get("by").getAsString();
			throw new RpcException(RpcException.INTERNAL_ERROR, "agent died at " + agent.blockPosition().toShortString()
					+ " (" + by + ")" + (d != null && d.get("keepInventory").getAsBoolean() ? "; it keeps its inventory (keepInventory)"
					: "; its items dropped there") + "; agent_spawn brings it back; agent_state shows lastDeath");
		}
		if (agent.isRemoved() || agent.hasDisconnected()) {
			throw new RpcException(RpcException.INTERNAL_ERROR, "agent left the game");
		}
		int stopBelow = agent.reflexes().settings().stopJobsBelowHealth;
		if (agent.getHealth() <= stopBelow && Reflexes.threatCount(agent) > 0) {
			throw new RpcException(RpcException.INTERNAL_ERROR, String.format("stopped: health is low (%.1f) with %d hostile mob(s) close; "
					+ "eat, retreat (agent_goto away) or fight (agent_attack) before continuing", agent.getHealth(), Reflexes.threatCount(agent)));
		}
		if (agent.reflexes().active()) {
			// A reflex (fighting back, eating) has the agent; the task waits and the clock stops.
			return 1;
		}
		if (++ticks > maxTicks) {
			throw new RpcException(RpcException.INTERNAL_ERROR, "timed out after " + maxTicks / 20 + " s");
		}
		try {
			complete = task.tick() == AgentTask.Status.DONE;
		} catch (AgentTask.Failure f) {
			throw new RpcException(RpcException.INTERNAL_ERROR, f.getMessage());
		}
		done = ticks;
		return 1;
	}

	@Override
	protected boolean isComplete() {
		return complete;
	}

	@Override
	protected void onDone(MinecraftServer server) {
		agent.stop();
	}

	@Override
	protected void onAborted(MinecraftServer server) {
		task.abort();
	}

	@Override
	protected void onFinished() {
		manager.finished(agent, this);
		if (state() == State.DONE) {
			agent.activity(net.minecraft.network.chat.Component.translatable("mcmcp.activity.job_done", description)
					.withStyle(net.minecraft.ChatFormatting.GREEN));
		} else {
			agent.activity(net.minecraft.network.chat.Component.translatable("mcmcp.activity.job_failed", description,
					error() == null ? state().id() : error()).withStyle(net.minecraft.ChatFormatting.RED));
		}
	}

	@Override
	protected void describe(JsonObject out) {
		out.addProperty("agent", agent.getGameProfile().getName());
		out.add("result", task.result());
		out.add("agentPos", dev.haochen.mcmcp.api.Json.blockPos(agent.blockPosition()));
		out.addProperty("agentHealth", agent.getHealth());
		var events = agent.events(eventsFrom, 10);
		if (!events.isEmpty()) {
			out.add("events", events);
		}
	}
}
