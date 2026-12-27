package com.elvyn.core.agent

import com.elvyn.core.common.AgentStep
import com.elvyn.core.common.AgentTask
import com.elvyn.core.common.AgentTaskState
import com.elvyn.core.common.Clock
import com.elvyn.core.common.ElvynError
import com.elvyn.core.common.ElvynResult
import com.elvyn.core.common.SystemClock
import com.elvyn.core.common.ToolCallRequest

data class PlannedAgentStep(
    val step: AgentStep,
    val argumentsJson: String,
    val origin: String = "MODEL_PROPOSAL",
)

interface AgentTaskStore {
    fun saveTask(task: AgentTask)
    fun getTask(taskId: String): AgentTask?
    fun saveStep(step: AgentStep)
    fun listSteps(taskId: String): List<AgentStep>
}

/**
 * Resumable, crash-safe agent task runner.
 * Persists task/step state before and after each step and relies on idempotencyKey receipts
 * in ToolPolicyExecutor so process death/restart never duplicates side effects.
 */
class AgentTaskRunner(
    private val taskStore: AgentTaskStore,
    private val executor: ToolPolicyExecutor,
    private val clock: Clock = SystemClock,
) {
    suspend fun runOrResume(
        taskId: String,
        plannedSteps: List<PlannedAgentStep>,
        approvalsByStepId: Map<String, String> = emptyMap(),
        cancelled: () -> Boolean = { false },
    ): AgentTask {
        var task = taskStore.getTask(taskId)
            ?: error("AgentTask not found: $taskId")
        if (task.state == AgentTaskState.COMPLETED || task.state == AgentTaskState.CANCELLED) {
            return task
        }

        val ordered = plannedSteps.sortedBy { it.step.stepIndex }
        task = task.copy(state = AgentTaskState.EXECUTING, errorMessage = null, updatedAtMs = clock.nowMs())
        taskStore.saveTask(task)

        for (planned in ordered) {
            if (cancelled()) {
                val stopped = task.copy(state = AgentTaskState.CANCELLED, updatedAtMs = clock.nowMs())
                taskStore.saveTask(stopped)
                return stopped
            }
            val existingStep = taskStore.listSteps(taskId).find { it.id == planned.step.id }
            if (existingStep?.status == "DONE") {
                continue
            }
            val toolName = planned.step.toolName
            if (toolName == null) {
                taskStore.saveStep(planned.step.copy(status = "DONE", updatedAtMs = clock.nowMs()))
                task = task.copy(currentStepIndex = planned.step.stepIndex + 1, updatedAtMs = clock.nowMs())
                taskStore.saveTask(task)
                continue
            }

            val req = ToolCallRequest(
                callId = "${taskId}_call_${planned.step.stepIndex}",
                taskId = taskId,
                idempotencyKey = planned.step.idempotencyKey,
                toolName = toolName,
                argumentsJson = planned.argumentsJson,
                projectId = task.projectId,
                origin = planned.origin,
            )

            when (val res = executor.invoke(req, explicitApprovalId = approvalsByStepId[planned.step.id])) {
                is ElvynResult.Ok -> {
                    val receipt = res.value
                    taskStore.saveStep(
                        planned.step.copy(
                            status = "DONE",
                            outputSummary = receipt.summary,
                            receiptId = receipt.id,
                            updatedAtMs = clock.nowMs(),
                        ),
                    )
                    task = task.copy(currentStepIndex = planned.step.stepIndex + 1, updatedAtMs = clock.nowMs())
                    taskStore.saveTask(task)
                }
                is ElvynResult.Err -> {
                    val err = res.error
                    if (err is ElvynError.ApprovalRequired) {
                        taskStore.saveStep(planned.step.copy(status = "AWAITING_APPROVAL", outputSummary = err.message, updatedAtMs = clock.nowMs()))
                        val paused = task.copy(state = AgentTaskState.AWAITING_APPROVAL, currentStepIndex = planned.step.stepIndex, updatedAtMs = clock.nowMs())
                        taskStore.saveTask(paused)
                        return paused
                    }
                    taskStore.saveStep(planned.step.copy(status = "FAILED", outputSummary = err.message, updatedAtMs = clock.nowMs()))
                    val failed = task.copy(state = AgentTaskState.FAILED, currentStepIndex = planned.step.stepIndex, errorMessage = err.message, updatedAtMs = clock.nowMs())
                    taskStore.saveTask(failed)
                    return failed
                }
            }
        }

        val done = task.copy(state = AgentTaskState.COMPLETED, updatedAtMs = clock.nowMs())
        taskStore.saveTask(done)
        return done
    }
}
