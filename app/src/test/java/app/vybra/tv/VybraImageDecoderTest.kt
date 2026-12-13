package app.vybra.tv

import app.vybra.tv.core.VybraImageKind
import app.vybra.tv.core.sniffVybraImageKind
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * VYBRA: el decoder de logos se elige por los bytes, no por la URL. El caso
 * que rompía la home: PNG de Wikimedia con ".svg" en la URL
 * (`.../TyC_Sports_logo.svg/960px-TyC_Sports_logo.svg.png`).
 */
class VybraImageDecoderTest {

    @Test
    fun `un PNG se reconoce como raster aunque la URL diga svg`() {
        val pngHeader = byteArrayOf(
            0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
            0x00, 0x00, 0x00, 0x0D, 0x49, 0x48, 0x44, 0x52,
        )
        assertThat(sniffVybraImageKind(pngHeader)).isEqualTo(VybraImageKind.RASTER)
    }

    @Test
    fun `jpeg gif y webp tambien son raster`() {
        assertThat(
            sniffVybraImageKind(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte())),
        ).isEqualTo(VybraImageKind.RASTER)
        assertThat(sniffVybraImageKind("GIF89a".encodeToByteArray()))
            .isEqualTo(VybraImageKind.RASTER)
        assertThat(sniffVybraImageKind("RIFFxxxxWEBP".encodeToByteArray()))
            .isEqualTo(VybraImageKind.RASTER)
    }

    @Test
    fun `un SVG de verdad se reconoce como svg`() {
        assertThat(
            sniffVybraImageKind(
                """<?xml version="1.0"?><svg xmlns="http://www.w3.org/2000/svg"></svg>"""
                    .encodeToByteArray(),
            ),
        ).isEqualTo(VybraImageKind.SVG)
        assertThat(
            sniffVybraImageKind("  <svg viewBox=\"0 0 10 10\"></svg>".encodeToByteArray()),
        ).isEqualTo(VybraImageKind.SVG)
    }

    @Test
    fun `contenido desconocido no se fuerza a ningun decoder`() {
        assertThat(sniffVybraImageKind("esto no es una imagen".encodeToByteArray()))
            .isEqualTo(VybraImageKind.UNKNOWN)
        assertThat(sniffVybraImageKind(ByteArray(0))).isEqualTo(VybraImageKind.UNKNOWN)
    }
}
