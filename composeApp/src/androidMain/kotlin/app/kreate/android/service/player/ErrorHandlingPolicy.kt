package app.kreate.android.service.player

import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import java.io.IOException

private const val MAX_403_RETRIES = 2

@UnstableApi
class ErrorHandlingPolicy(
    private val onStaleUrl: ((songId: String) -> Unit)? = null
) : DefaultLoadErrorHandlingPolicy() {

    // TODO: Inspect error to determine eligibility
    override fun isEligibleForFallback( exception: IOException ): Boolean = true

    /**
     * On HTTP 403 mid-playback (stream URL expired or rotated by YouTube CDN):
     *   1. Invoke [onStaleUrl] so the caller can evict the cached URL for [songId].
     *   2. Return a 1-second delay so ExoPlayer retries; the resolver will then call
     *      [getPlayableUrl] which, finding no cache, fetches a fresh player token.
     * Retries are capped at [MAX_403_RETRIES] to avoid infinite loops on genuine blocks.
     */
    override fun getRetryDelayMsFor(
        loadErrorInfo: LoadErrorHandlingPolicy.LoadErrorInfo
    ): Long {
        val error = loadErrorInfo.exception
        if (error is HttpDataSource.InvalidResponseCodeException &&
            error.responseCode == 403 &&
            loadErrorInfo.errorCount <= MAX_403_RETRIES
        ) {
            val songId = loadErrorInfo.mediaLoadData.mediaItem
                ?.mediaId
                ?.takeIf { it.isNotEmpty() }
            if (songId != null && onStaleUrl != null) {
                onStaleUrl.invoke(songId)
                return 1_000L
            }
        }
        return super.getRetryDelayMsFor(loadErrorInfo)
    }
}
