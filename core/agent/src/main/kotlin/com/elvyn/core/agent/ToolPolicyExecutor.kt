package com.elvyn.core.agent

import com.elvyn.core.common.ActionReceipt
import com.elvyn.core.common.ApprovalRequest
import com.elvyn.core.common.ApprovalStatus
import com.elvyn.core.common.Clock
import com.elvyn.core.common.ElvynError
import com.elvyn.core.common.ElvynResult
import com.elvyn.core.common.IdGenerator
import com.elvyn.core.common.RiskTier
import com.elvyn.core.common.SystemClock
import com.elvyn.core.common.ToolCallRequest
import com.elvyn.core.common.ToolDefinition
import com.elvyn.core.common.ToolParameterSpec
import com.elvyn.core.common.UuidIdGenerator
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

interface AgentPersistence {
    fun findReceipt(idempotencyKey: String): ActionReceipt?
    fun saveReceipt(receipt: ActionReceipt)
    fun saveApproval(request: ApprovalRequest)
    fun listApprovals(status: ApprovalStatus? = null): List<ApprovalRequest>
}

interface ToolHandler {
    val definition: ToolDefinition
    suspend fun execute(args: JsonObject, projectId: String?): ElvynResult<Pair<String, String?>> // (resultJson, undoPayloadJson)
}

/**
 * Typed tool registry + Kotlin-enforced permission/approval policy.
 * No shell, no bash, no raw SQL, no unrestricted filesystem, no root, no accessibility automation.
 */
class ToolPolicyExecutor(
    private val persistence: AgentPersistence,
    private val handlers: Map<String, ToolHandler>,
    private val clock: Clock = SystemClock,
    private val idGenerator: IdGenerator = UuidIdGenerator,
) {
    fun listDefinitions(): List<ToolDefinition> = handlers.values.map { it.definition }.sortedBy { it.name }

    suspend fun invoke(
        request: ToolCallRequest,
        explicitApprovalId: String? = null,
    ): ElvynResult<ActionReceipt> {
        // 1. Idempotency check FIRST: prevents duplicate side effects on resume after process death!
        persistence.findReceipt(request.idempotencyKey)?.let { existing ->
            return ElvynResult.Ok(existing)
        }

        // 2. Reject calls originating directly from untrusted document/tool data.
        if (request.origin == "UNTRUSTED_DATA") {
            return ElvynResult.Err(ElvynError.PermissionDenied("Untrusted data cannot initiate tool calls."))
        }

        val handler = handlers[request.toolName]
            ?: return ElvynResult.Err(ElvynError.PermissionDenied("Tool '${request.toolName}' is not registered or permitted."))

        // 3. Validate JSON arguments strictly against typed schema.
        val argsRes = ToolArgumentValidator.validate(handler.definition, request.argumentsJson)
        if (argsRes is ElvynResult.Err) return argsRes
        val args = (argsRes as ElvynResult.Ok).value

        // 4. Risk-tier policy gate (enforced in Kotlin, never by the LLM).
        val tier = handler.definition.riskTier
        if (tier.requiresExplicitApprovalByDefault) {
            val approved = explicitApprovalId != null && persistence.listApprovals(ApprovalStatus.APPROVED)
                .any { it.id == explicitApprovalId && it.covers(request) }
            if (!approved) {
                val approval = ApprovalRequest(
                    id = idGenerator.newId("apr"),
                    taskId = request.taskId,
                    toolName = request.toolName,
                    riskTier = tier,
                    summary = "${request.toolName} (${tier.name}): ${request.argumentsJson.take(180)}",
                    argumentsJson = request.argumentsJson,
                    idempotencyKey = request.idempotencyKey,
                    status = ApprovalStatus.PENDING,
                    createdAtMs = clock.nowMs(),
                    projectId = request.projectId,
                )
                persistence.saveApproval(approval)
                return ElvynResult.Err(
                    ElvynError.ApprovalRequired(
                        approval.id,
                        "Explicit owner approval required before running ${request.toolName} (${tier.name}).",
                    ),
                )
            }
        }

        // 5. Execute bounded tool and persist receipt atomically.
        val execRes = handler.execute(args, request.projectId)
        if (execRes is ElvynResult.Err) return execRes
        val (resultJson, undoPayload) = (execRes as ElvynResult.Ok).value
        val receipt = ActionReceipt(
            id = idGenerator.newId("rcpt"),
            idempotencyKey = request.idempotencyKey,
            toolName = request.toolName,
            riskTier = tier,
            summary = "${request.toolName} completed",
            resultJson = resultJson,
            undoPayloadJson = undoPayload,
            executedAtMs = clock.nowMs(),
        )
        persistence.saveReceipt(receipt)
        return ElvynResult.Ok(receipt)
    }

    /** The owner approved one exact step. Another tool, other arguments or another project need a new approval (AUD-013). */
    private fun ApprovalRequest.covers(request: ToolCallRequest): Boolean =
        idempotencyKey == request.idempotencyKey && toolName == request.toolName &&
            argumentsJson == request.argumentsJson && projectId == request.projectId

    companion object {
        fun calculatorTool(): ToolHandler = object : ToolHandler {
            override val definition = ToolDefinition(
                name = "calculator",
                description = "Evaluate a safe arithmetic expression (+, -, *, /, %, ^, parentheses).",
                riskTier = RiskTier.READ_ONLY_LOCAL,
                parameters = listOf(
                    ToolParameterSpec("expression", "string", required = true, description = "Arithmetic expression", maxLength = 200),
                ),
            )

            override suspend fun execute(args: JsonObject, projectId: String?): ElvynResult<Pair<String, String?>> {
                val expr = args["expression"]?.jsonPrimitive?.contentOrNull.orEmpty()
                return SafeCalculator.evaluate(expr).map { result ->
                    val formatted = if (result == result.toLong().toDouble()) result.toLong().toString() else result.toString()
                    """{"expression":${escape(expr)},"result":$formatted}""" to null
                }
            }
        }

        fun dateTimeTool(): ToolHandler = object : ToolHandler {
            override val definition = ToolDefinition(
                name = "date_time",
                description = "Return current local date, time, day of week, and timezone offset.",
                riskTier = RiskTier.READ_ONLY_LOCAL,
                parameters = listOf(
                    ToolParameterSpec("zone", "string", required = false, description = "Optional IANA timezone ID", maxLength = 64),
                ),
            )

            override suspend fun execute(args: JsonObject, projectId: String?): ElvynResult<Pair<String, String?>> {
                val zoneName = args["zone"]?.jsonPrimitive?.contentOrNull
                val zone = try {
                    if (zoneName.isNullOrBlank()) ZoneId.systemDefault() else ZoneId.of(zoneName)
                } catch (_: Exception) {
                    return ElvynResult.Err(ElvynError.Validation("Unknown timezone ID: $zoneName", "zone"))
                }
                val now = ZonedDateTime.now(zone)
                val iso = now.format(DateTimeFormatter.ISO_OFFSET_DATE_TIME)
                val dow = now.dayOfWeek.name
                return ElvynResult.Ok("""{"iso":${escape(iso)},"zone":${escape(zone.id)},"dayOfWeek":${escape(dow)}}""" to null)
            }
        }

        private fun escape(s: String): String = "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n") + "\""
    }
}
