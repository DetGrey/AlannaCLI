package alanna.penpot.api

/**
 * Root domain exception for all Penpot RPC API and network-related failures,
 * mirroring `FigmaApiException`.
 */
sealed class PenpotApiException(
    message: String,
    cause: Throwable? = null
) : RuntimeException(message, cause) {

    /**
     * Thrown when a remote Penpot API call is required but no access token is available.
     */
    class MissingTokenException(
        message: String = "Penpot access token is missing. Set the 'PENPOT_ACCESS_TOKEN' environment variable or pass '--token'."
    ) : PenpotApiException(message)

    /**
     * Thrown on HTTP 401 Unauthorized when the provided token is invalid or revoked.
     */
    class UnauthorizedException(
        val fileId: String,
        message: String = "HTTP 401 Unauthorized: Invalid or expired Penpot access token when querying file '$fileId'. Verify 'PENPOT_ACCESS_TOKEN'."
    ) : PenpotApiException(message)

    /**
     * Thrown on HTTP 403 Forbidden when the account lacks read access to the file.
     */
    class ForbiddenException(
        val fileId: String,
        message: String = "HTTP 403 Forbidden: Access denied for Penpot file '$fileId'. Ensure your account has read access."
    ) : PenpotApiException(message)

    /**
     * Thrown on HTTP 404 Not Found when the file, page, or board does not exist.
     */
    class NotFoundException(
        val fileId: String,
        val boardId: String? = null,
        message: String = "HTTP 404 Not Found: Penpot file '$fileId'${if (boardId != null) " or board '$boardId'" else ""} was not found."
    ) : PenpotApiException(message)

    /**
     * Thrown on HTTP 429 Too Many Requests when rate limits are exceeded.
     */
    class RateLimitExceededException(
        val fileId: String,
        message: String = "HTTP 429 Too Many Requests: Penpot API rate limit exceeded when querying file '$fileId'."
    ) : PenpotApiException(message)

    /**
     * Thrown on I/O, DNS, TLS, timeout, or unexpected HTTP status errors.
     */
    class PenpotNetworkException(
        message: String,
        cause: Throwable? = null
    ) : PenpotApiException(message, cause)
}
