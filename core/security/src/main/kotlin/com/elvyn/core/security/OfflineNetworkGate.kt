package com.elvyn.core.security

import com.elvyn.core.common.DownloadConsentToken
import com.elvyn.core.common.ElvynError
import com.elvyn.core.common.ElvynResult
import com.elvyn.core.common.OfflinePolicy
import java.net.HttpURLConnection
import java.net.URL

/**
 * Single centralized network boundary in the entire application.
 * Inference, memory, documents, and agent modules have NO reference to this class.
 * Only explicit user-initiated model download flows pass a DownloadConsentToken.
 */
class OfflineNetworkGate(private val offlinePolicy: OfflinePolicy) {
    fun openHttpsGet(
        urlString: String,
        token: DownloadConsentToken?,
        rangeStartBytes: Long = 0L,
        connectTimeoutMs: Int = 20_000,
        readTimeoutMs: Int = 30_000,
    ): ElvynResult<HttpURLConnection> {
        val url = try {
            URL(urlString)
        } catch (e: Exception) {
            return ElvynResult.Err(ElvynError.Validation("Invalid URL: $urlString", "url"))
        }
        if (!url.protocol.equals("https", ignoreCase = true)) {
            return ElvynResult.Err(ElvynError.PermissionDenied("Only HTTPS is allowed for user-initiated model downloads."))
        }
        val check = offlinePolicy.checkOutboundAllowed(url.host, token)
        if (check is ElvynResult.Err) return check

        return ElvynResult.catching(
            mapper = { ElvynError.NetworkError("Failed to open connection to ${url.host}: ${it.message}", cause = it) },
        ) {
            val conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                instanceFollowRedirects = false // Validate redirect host against consent policy!
                connectTimeout = connectTimeoutMs
                readTimeout = readTimeoutMs
                setRequestProperty("User-Agent", "CocoPocketAI-Android/0.1 (local-model-download)")
                if (rangeStartBytes > 0L) {
                    setRequestProperty("Range", "bytes=$rangeStartBytes-")
                }
            }
            conn
        }
    }

    /**
     * Checks whether a redirect target stays on the consented host or an explicitly allowlisted CDN host
     * (Hugging Face serves LFS weights via cas-bridge / cdn-lfs.hf.co).
     */
    fun isAllowedRedirectHost(originalHost: String, redirectHost: String): Boolean {
        val orig = originalHost.lowercase()
        val redir = redirectHost.lowercase()
        if (redir == orig) return true
        if (orig == "huggingface.co" || orig.endsWith(".huggingface.co")) {
            // Only names Hugging Face owns. Anyone can rent a cloudfront.net address (AUD-026).
            return redir.endsWith(".hf.co") || redir == "hf.co" || redir.endsWith(".huggingface.co")
        }
        return false
    }

    fun openRedirectHttpsGet(
        originalHost: String,
        redirectUrlString: String,
        token: DownloadConsentToken?,
        rangeStartBytes: Long = 0L,
        connectTimeoutMs: Int = 20_000,
        readTimeoutMs: Int = 30_000,
    ): ElvynResult<HttpURLConnection> {
        val url = try {
            URL(redirectUrlString)
        } catch (e: Exception) {
            return ElvynResult.Err(ElvynError.Validation("Invalid redirect URL: $redirectUrlString", "url"))
        }
        if (!url.protocol.equals("https", ignoreCase = true)) {
            return ElvynResult.Err(ElvynError.PermissionDenied("Redirect downgraded to non-HTTPS protocol; blocked."))
        }
        if (!isAllowedRedirectHost(originalHost, url.host)) {
            return ElvynResult.Err(ElvynError.OfflineBlocked("Redirect to unapproved host blocked: ${url.host}"))
        }
        val check = offlinePolicy.checkOutboundAllowed(originalHost, token)
        if (check is ElvynResult.Err) return check
        return ElvynResult.catching(
            mapper = { ElvynError.NetworkError("Redirect failed to ${url.host}: ${it.message}", cause = it) },
        ) {
            (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                instanceFollowRedirects = false
                connectTimeout = connectTimeoutMs
                readTimeout = readTimeoutMs
                setRequestProperty("User-Agent", "CocoPocketAI-Android/0.1 (local-model-download)")
                if (rangeStartBytes > 0L) setRequestProperty("Range", "bytes=$rangeStartBytes-")
            }
        }
    }
}
