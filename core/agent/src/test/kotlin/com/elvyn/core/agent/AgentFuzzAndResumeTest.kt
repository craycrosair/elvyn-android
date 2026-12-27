package com.elvyn.core.agent

import com.elvyn.core.common.ActionReceipt
import com.elvyn.core.common.AgentStep
import com.elvyn.core.common.AgentTask
import com.elvyn.core.common.AgentTaskState
import com.elvyn.core.common.ApprovalRequest
import com.elvyn.core.common.ApprovalStatus
import com.elvyn.core.common.ElvynResult
import com.elvyn.core.common.RiskTier
import com.elvyn.core.common.ToolDefinition
import com.elvyn.core.common.ToolParameterSpec
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentFuzzAndResumeTest {
    private class FakeAgentPersist : AgentPersistence {
        val receipts = mutableMapOf<String, ActionReceipt>()
        val approvals = mutableListOf<ApprovalRequest>()
        override fun findReceipt(idempotencyKey: String) = receipts[idempotencyKey]
        override fun saveReceipt(receipt: ActionReceipt) { receipts[receipt.idempotencyKey] = receipt }
        override fun saveApproval(request: ApprovalRequest) {
            approvals.removeAll { it.id == request.id }
            approvals += request
        }
        override fun listApprovals(status: ApprovalStatus?) =
            if (status == null) approvals else approvals.filter { it.status == status }
    }

    private class FakeTaskStore : AgentTaskStore {
        val tasks = mutableMapOf<String, AgentTask>()
        val steps = mutableMapOf<String, MutableMap<String, AgentStep>>()
        override fun saveTask(task: AgentTask) { tasks[task.id] = task }
        override fun getTask(taskId: String) = tasks[taskId]
        override fun saveStep(step: AgentStep) {
            steps.getOrPut(step.taskId) { linkedMapOf() }[step.id] = step
        }
        override fun listSteps(taskId: String) = steps[taskId]?.values?.toList().orEmpty()
    }

    @Test
    fun validatorHandlesMalformedAndHostileJsonWithoutThrowing() {
        val def = ToolPolicyExecutor.calculatorTool().definition
        val hostile = listOf(
            "", "not json", "[]", "null", "123",
            """{"expression":123}""",
            """{"expression":null}""",
            """{"expression":"1+1","extra":1}""",
            """{"expression":"${"9".repeat(500)}"}""",
            """{"expression":{"nested":true}}""",
        )
        for (h in hostile) {
            val res = ToolArgumentValidator.validate(def, h)
            assertTrue("Expected rejection for: $h", res.isErr)
        }
    }

    @Test
    fun taskRunnerResumesAfterApprovalAndNeverDuplicatesSideEffects() = runTest {
        val persist = FakeAgentPersist()
        val store = FakeTaskStore()
        var calcCount = 0
        var deleteCount = 0

        val countedCalc = object : ToolHandler {
            override val definition = ToolPolicyExecutor.calculatorTool().definition
            override suspend fun execute(args: JsonObject, projectId: String?): ElvynResult<Pair<String, String?>> {
                calcCount++
                return ToolPolicyExecutor.calculatorTool().execute(args, projectId)
            }
        }
        val deleteTool = object : ToolHandler {
            override val definition = ToolDefinition(
                name = "delete_memory",
                description = "Delete a memory",
                riskTier = RiskTier.DESTRUCTIVE_LOCAL_WRITE,
                parameters = listOf(ToolParameterSpec("memoryId", "string", true, "ID")),
            )
            override suspend fun execute(args: JsonObject, projectId: String?): ElvynResult<Pair<String, String?>> {
                deleteCount++
                return ElvynResult.Ok("""{"deleted":true}""" to null)
            }
        }

        val executor = ToolPolicyExecutor(persist, mapOf("calculator" to countedCalc, "delete_memory" to deleteTool))
        store.saveTask(AgentTask("t1", null, null, "Compute and clean up", AgentTaskState.PENDING, 0, null, 1L, 1L))
        val plan = listOf(
            PlannedAgentStep(AgentStep("s0", "t1", 0, "Compute", "calculator", "idem_s0", "PENDING", updatedAtMs = 1L), """{"expression":"6*7"}"""),
            PlannedAgentStep(AgentStep("s1", "t1", 1, "Delete old", "delete_memory", "idem_s1", "PENDING", updatedAtMs = 1L), """{"memoryId":"mem_old"}"""),
        )

        // First run executes s0, pauses at s1 waiting for human approval
        val runner1 = AgentTaskRunner(store, executor)
        val paused = runner1.runOrResume("t1", plan)
        assertEquals(AgentTaskState.AWAITING_APPROVAL, paused.state)
        assertEquals(1, calcCount)
        assertEquals(0, deleteCount)

        // Approve pending request, simulate process restart with a NEW runner instance
        val pending = persist.approvals.first { it.status == ApprovalStatus.PENDING }
        persist.saveApproval(pending.copy(status = ApprovalStatus.APPROVED))
        val runner2 = AgentTaskRunner(store, executor)
        val finished = runner2.runOrResume("t1", plan, approvalsByStepId = mapOf("s1" to pending.id))
        assertEquals(AgentTaskState.COMPLETED, finished.state)
        assertEquals(1, calcCount) // NOT duplicated!
        assertEquals(1, deleteCount)

        // Re-running completed task does zero extra work
        val replay = runner2.runOrResume("t1", plan, approvalsByStepId = mapOf("s1" to pending.id))
        assertEquals(AgentTaskState.COMPLETED, replay.state)
        assertEquals(1, calcCount)
        assertEquals(1, deleteCount)
    }
}
