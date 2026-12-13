package app.vybra.tv.core

import coil.ImageLoader
import coil.decode.BitmapFactoryDecoder
import coil.decode.Decoder
import coil.decode.SvgDecoder
import coil.fetch.SourceResult
import coil.request.Options

/**
 * VYBRA: elección de decoder de logos por CONTENIDO, no por URL ni por el
 * mime que declare el servidor.
 *
 * El caso real: los logos de ESPN/TyC/Fox/TNT de la lista eran PNG de
 * Wikimedia con ".svg" en el medio de la URL
 * (`.../TyC_Sports_logo.svg/960px-TyC_Sports_logo.svg.png`). Si el decoder
 * se elige por extensión/mime, un PNG así puede caer en el decoder SVG y
 * fallar, dejando el placeholder de iniciales. Acá se miran los primeros
 * bytes: magia PNG/JPEG/GIF/WebP/BMP/AVIF va al decoder de bitmaps aunque
 * la URL o el mime digan svg, y un XML con `<svg` va al decoder SVG aunque
 * el servidor lo declare como otra cosa.
 */
internal enum class VybraImageKind { RASTER, SVG, UNKNOWN }

internal fun sniffVybraImageKind(header: ByteArray): VybraImageKind {
    fun startsWith(vararg bytes: Int): Boolean =
        header.size >= bytes.size && bytes.indices.all { header[it] == bytes[it].toByte() }

    fun asciiAt(offset: Int, text: String): Boolean =
        header.size >= offset + text.length &&
            text.indices.all { header[offset + it] == text[it].code.toByte() }

    val raster = startsWith(0x89, 0x50, 0x4E, 0x47) || // PNG
        startsWith(0xFF, 0xD8, 0xFF) || // JPEG
        asciiAt(0, "GIF8") || // GIF
        (asciiAt(0, "RIFF") && asciiAt(8, "WEBP")) || // WebP
        asciiAt(0, "BM") || // BMP
        asciiAt(4, "ftyp") // AVIF / HEIF
    if (raster) return VybraImageKind.RASTER

    // SVG es XML: puede arrancar con BOM, espacios, <?xml, <!DOCTYPE o <svg.
    val text = header.decodeToString().trimStart('\uFEFF', ' ', '\t', '\n', '\r')
    if (text.startsWith("<") && text.contains("<svg", ignoreCase = true)) {
        return VybraImageKind.SVG
    }
    return VybraImageKind.UNKNOWN
}

internal class VybraImageDecoderFactory : Decoder.Factory {
    override fun create(
        result: SourceResult,
        options: Options,
        imageLoader: ImageLoader,
    ): Decoder? {
        val header = runCatching {
            val peek = result.source.source().peek()
            peek.request(HEADER_BYTES.toLong())
            val available = minOf(HEADER_BYTES.toLong(), peek.buffer.size)
            peek.buffer.clone().readByteArray(available)
        }.getOrNull() ?: return null

        return when (sniffVybraImageKind(header)) {
            VybraImageKind.RASTER -> BitmapFactoryDecoder(result.source, options)
            VybraImageKind.SVG -> SvgDecoder(result.source, options)
            VybraImageKind.UNKNOWN ->
                // Sin magia reconocible, el mime declarado manda como antes.
                if (result.mimeType == "image/svg+xml") {
                    SvgDecoder(result.source, options)
                } else {
                    null
                }
        }
    }

    private companion object {
        const val HEADER_BYTES = 1024
    }
}
