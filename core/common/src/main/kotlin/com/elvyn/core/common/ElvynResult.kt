package com.elvyn.core.common

import kotlinx.serialization.Serializable

/**
 * Typed result container so domain and native errors are never swallowed or faked.
 */
sealed interface ElvynResult<out T> {
    data class Ok<T>(val value: T) : ElvynResult<T>
    data class Err(val error: ElvynError) : ElvynResult<Nothing>

    val isOk: Boolean get() = this is Ok
    val isErr: Boolean get() = this is Err

    fun getOrNull(): T? = (this as? Ok)?.value
    fun errorOrNull(): ElvynError? = (this as? Err)?.error

    fun <R> map(transform: (T) -> R): ElvynResult<R> = when (this) {
        is Ok -> Ok(transform(value))
        is Err -> this
    }

    fun <R> flatMap(transform: (T) -> ElvynResult<R>): ElvynResult<R> = when (this) {
        is Ok -> transform(value)
        is Err -> this
    }

    companion object {
        inline fun <T> catching(
            mapper: (Throwable) -> ElvynError = { ElvynError.Unknown(it.message ?: it::class.simpleName.orEmpty(), it) },
            block: () -> T,
        ): ElvynResult<T> = try {
            Ok(block())
        } catch (t: kotlinx.coroutines.CancellationException) {
            throw t
        } catch (t: Throwable) {
            Err(mapper(t))
        }
    }
}

sealed class ElvynError(
    open val code: String,
    open val message: String,
    open val cause: Throwable? = null,
    open val recoverable: Boolean = true,
) {
    data class Validation(
        override val message: String,
        val field: String? = null,
    ) : ElvynError("VALIDATION", message)

    data class NotFound(
        val entity: String,
        val id: String,
    ) : ElvynError("NOT_FOUND", "$entity not found: $id")

    data class StorageFull(
        val requiredBytes: Long,
        val availableBytes: Long,
    ) : ElvynError(
        "STORAGE_FULL",
        "There is not enough space on this phone: it needs ${sizeText(requiredBytes)}, and ${sizeText(availableBytes)} is free.",
    )

    data class CorruptModel(
        override val message: String,
        override val cause: Throwable? = null,
    ) : ElvynError("CORRUPT_MODEL", message, cause)

    data class UnsupportedArchitecture(
        val architecture: String,
        override val message: String = "This kind of model ('$architecture') does not work in this version of the app.",
    ) : ElvynError("UNSUPPORTED_ARCH", message)

    data class OutOfMemory(
        override val message: String,
        override val cause: Throwable? = null,
    ) : ElvynError("OOM", message, cause)

    data class Cancelled(
        override val message: String = "Operation cancelled",
    ) : ElvynError("CANCELLED", message)

    data class OfflineBlocked(
        override val message: String = "Blocked, because the app stays offline unless you approve a download.",
    ) : ElvynError("OFFLINE_BLOCKED", message)

    data class PermissionDenied(
        override val message: String,
    ) : ElvynError("PERMISSION_DENIED", message)

    data class ApprovalRequired(
        val approvalId: String,
        override val message: String,
    ) : ElvynError("APPROVAL_REQUIRED", message)

    data class DatabaseError(
        override val message: String,
        override val cause: Throwable? = null,
    ) : ElvynError("DB_ERROR", message, cause)

    data class ParseError(
        val status: DocumentParseStatus,
        override val message: String,
        override val cause: Throwable? = null,
    ) : ElvynError("PARSE_${status.name}", message, cause)

    data class NativeError(
        val nativeCode: Int,
        override val message: String,
    ) : ElvynError("NATIVE_$nativeCode", message)

    data class NetworkError(
        override val message: String,
        val httpStatus: Int? = null,
        override val cause: Throwable? = null,
    ) : ElvynError("NETWORK", message, cause)

    data class Conflict(
        override val message: String,
        val existingId: String? = null,
    ) : ElvynError("CONFLICT", message)

    data class ContextOverflow(
        val requiredTokens: Int,
        val maxTokens: Int,
    ) : ElvynError("CONTEXT_OVERFLOW", "This message is too long for the model: $requiredTokens tokens, and $maxTokens fit.")

    data class Unknown(
        override val message: String,
        override val cause: Throwable? = null,
    ) : ElvynError("UNKNOWN", message, cause)
}

/**
 * Returned only after a durable database transaction commits.
 * The assistant must never confirm persistence without a receipt.
 */
@Serializable
data class PersistenceReceipt(
    val entityType: String,
    val entityId: String,
    val revision: Int,
    val status: String,
    val timestampMs: Long,
)
