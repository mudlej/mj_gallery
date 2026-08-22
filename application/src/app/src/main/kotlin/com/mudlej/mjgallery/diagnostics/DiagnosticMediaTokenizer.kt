package com.mudlej.mjgallery.diagnostics

import com.mudlej.mjgallery.domain.diagnostics.DiagnosticTokenEpoch
import com.mudlej.mjgallery.domain.diagnostics.MediaDiagnosticToken
import com.mudlej.mjgallery.domain.diagnostics.MediaKeyTokenizer
import com.mudlej.mjgallery.domain.diagnostics.OpaqueMediaToken
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKeyCodec
import java.util.Base64
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

internal class DiagnosticMediaTokenizer(
    private val metadata: DiagnosticMetadata,
    private val mediaKeyCodec: MediaKeyCodec,
) : MediaKeyTokenizer {
    override fun tokenize(mediaKey: MediaKey): MediaDiagnosticToken {
        val mac = Mac.getInstance(ALGORITHM)
        mac.init(SecretKeySpec(metadata.hmacKey, ALGORITHM))
        val token = mac.doFinal(mediaKeyCodec.encode(mediaKey)).copyOf(TOKEN_BYTES)
        val encoded = Base64.getUrlEncoder().withoutPadding().encodeToString(token)
        val opaque = OpaqueMediaToken.create(encoded).fold(
            { error("Generated media token violated the 128-bit token invariant: $it") },
            { it },
        )
        return MediaDiagnosticToken(DiagnosticTokenEpoch(metadata.tokenEpoch), opaque)
    }

    companion object {
        const val TOKEN_BYTES = 16
        private const val ALGORITHM = "HmacSHA256"
    }
}
