package alanna.figma.api

/**
 * Root domain exception for all Figma Cloud API and network-related failures.
 *
 * Implements strict Fail-Fast semantics (FR-03, NFR-03) with clear, actionable diagnostics
 * suitable for direct presentation to developers in Android Studio terminal or CI logs.
 */
sealed class FigmaApiException(
    message: String,
    cause: Throwable? = null
) : RuntimeException(message, cause) {

    /**
     * Thrown when an API call is required (cache miss or --refresh) but no Figma API token is available.
     */
    class MissingTokenException(
        message: String = "Figma API token is missing. Please set the 'FIGMA_TOKEN' environment variable or provide a valid token."
    ) : FigmaApiException(message)

    /**
     * Thrown on HTTP 401 Unauthorized when the provided token is invalid, revoked, or expired.
     */
    class UnauthorizedException(
        val fileKey: String,
        val nodeId: String,
        message: String = "HTTP 401 Unauthorized: Invalid or expired Figma API token when querying file '$fileKey' (node: '$nodeId'). Please verify your 'FIGMA_TOKEN'."
    ) : FigmaApiException(message)

    /**
     * Thrown on HTTP 401 or 403 when Figma reports that the token has expired
     * (response body `{"status":403,"err":"Token expired"}`).
     *
     * Kept apart from [ForbiddenException], because the fix is a new token and not access to the file.
     */
    class TokenExpiredException(
        val fileKey: String,
        val nodeId: String,
        message: String = "Figma API token has expired (file '$fileKey', node '$nodeId'). Create a new personal access token in Figma (Settings > Security > Personal access tokens) and update 'FIGMA_TOKEN'."
    ) : FigmaApiException(message)

    /**
     * Thrown on HTTP 403 Forbidden when the token does not have permission to access the team or file.
     */
    class ForbiddenException(
        val fileKey: String,
        val nodeId: String,
        message: String = "HTTP 403 Forbidden: Access denied for Figma file '$fileKey' (node: '$nodeId'). Ensure your account has read access to this team/project."
    ) : FigmaApiException(message)

    /**
     * Thrown on HTTP 404 Not Found when the file key or target node ID does not exist in Figma.
     */
    class NotFoundException(
        val fileKey: String,
        val nodeId: String,
        message: String = "HTTP 404 Not Found: Figma file '$fileKey' or node '$nodeId' does not exist. Please check the URL or node ID."
    ) : FigmaApiException(message)

    /**
     * Thrown on HTTP 429 Too Many Requests when rate limits are exceeded.
     */
    class RateLimitExceededException(
        val fileKey: String,
        val retryAfterSeconds: Long? = null,
        message: String = "HTTP 429 Too Many Requests: Figma API rate limit exceeded when querying file '$fileKey'. Use cached designs or wait before retrying."
    ) : FigmaApiException(message)

    /**
     * Thrown on general I/O, DNS resolution, connection timeouts, or unexpected HTTP status codes.
     */
    class FigmaNetworkException(
        message: String,
        cause: Throwable? = null
    ) : FigmaApiException(message, cause)
}
