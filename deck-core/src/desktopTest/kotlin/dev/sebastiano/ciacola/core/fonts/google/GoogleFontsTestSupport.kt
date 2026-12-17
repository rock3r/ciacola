package dev.sebastiano.ciacola.core.fonts.google

import dev.sebastiano.ciacola.core.fonts.SyntheticTtfBuilder
import dev.sebastiano.ciacola.core.fonts.catalog.GoogleFontCategory
import dev.sebastiano.ciacola.core.fonts.catalog.GoogleFontFamily
import dev.sebastiano.ciacola.core.fonts.catalog.GoogleFontLicense
import java.io.IOException

/** A fixed commit, so the URLs in the tests are the ones a pinned catalog produces. */
internal const val TEST_REVISION = "0123456789abcdef0123456789abcdef01234567"

/**
 * A [GoogleFontsTransport] that serves [files] by URL and records every request. A URL in
 * [failing] throws a network error; a URL in [statuses] answers with that HTTP status; any other
 * unknown URL answers 404.
 */
internal class FakeTransport(
    val files: MutableMap<String, ByteArray> = mutableMapOf(),
    val failing: MutableSet<String> = mutableSetOf(),
    val statuses: MutableMap<String, Int> = mutableMapOf(),
) : GoogleFontsTransport {
    val requests = mutableListOf<String>()
    val warmUps = java.util.concurrent.atomic.AtomicInteger()

    val preconnects: MutableList<String> = java.util.Collections.synchronizedList(mutableListOf())

    override fun warmUp() {
        warmUps.incrementAndGet()
    }

    override fun preconnect(url: String) {
        preconnects += url
    }

    override fun get(url: String, maxBytes: Long): ByteArray {
        requests += url
        if (url in failing) throw IOException("Connection reset")
        statuses[url]?.let { throw GoogleFontsHttpStatusException(url, it) }
        val bytes = files[url] ?: throw GoogleFontsHttpStatusException(url, 404)
        if (bytes.size > maxBytes) throw IOException("too large")
        return bytes
    }
}

/** A family of the repository: its catalog entry and the files the fake hosts serve. */
internal class FakeFamily(
    val family: GoogleFontFamily,
    val metadata: String,
    val fonts: Map<String, ByteArray>,
    val licenseName: String,
    val license: ByteArray,
) {
    /** Serves every file of this family from [host] (`jsdelivr` or `raw`). */
    fun serveFrom(transport: FakeTransport, host: String) {
        val probe = GoogleFontsSource(transport, TEST_REVISION)
        fun url(file: String) = if (host == "jsdelivr") probe.jsDelivrUrl(family.repoDir, file) else probe.rawUrl(family.repoDir, file)
        transport.files[url("METADATA.pb")] = metadata.toByteArray()
        fonts.forEach { (name, bytes) -> transport.files[url(name)] = bytes }
        transport.files[url(licenseName)] = license
    }
}

internal fun catalogFamily(name: String, repoDir: String, license: GoogleFontLicense = GoogleFontLicense.Ofl): GoogleFontFamily =
    GoogleFontFamily(
        family = name,
        repoDir = repoDir,
        license = license,
        categories = listOf(GoogleFontCategory.Serif),
        subStyle = null,
        popularityRank = 10,
        weights = listOf(400),
        hasUpright = true,
        hasItalicStyle = true,
        axes = emptyList(),
        xHeightRatio = null,
        capWidthRatio = null,
        contrastRatio = null,
        serifScore = null,
        isMono = null,
        hasLatinCoverage = true,
        subsets = listOf("latin"),
    )

/** A variable family with an upright and an italic `wght` file, like most of `google/fonts`. */
internal fun variableFamily(name: String = "Test Serif", slug: String = "testserif"): FakeFamily {
    val upright = "${name.replace(" ", "")}[wght].ttf"
    val italic = "${name.replace(" ", "")}-Italic[wght].ttf"
    val wght = listOf(SyntheticTtfBuilder.AxisSpec("wght", 100f, 400f, 900f))
    return FakeFamily(
        family = catalogFamily(name, "ofl/$slug"),
        metadata = """
            name: "$name"
            designer: "Someone {with braces}"
            license: "OFL"
            # A comment with fonts { inside }
            fonts {
              name: "$name"
              style: "italic"
              weight: 400
              filename: "$italic"
              copyright: "Copyright 2020 \"Quoted\" {braces}"
            }
            fonts {
              name: "$name"
              style: "normal"
              weight: 400
              filename: "$upright"
            }
            axes {
              tag: "wght"
              min_value: 100.0
              max_value: 900.0
            }
        """.trimIndent(),
        fonts = mapOf(
            upright to SyntheticTtfBuilder.buildTtf(familyName = name, axes = wght),
            italic to SyntheticTtfBuilder.buildTtf(familyName = name, axes = wght, os2IsItalic = true),
        ),
        licenseName = "OFL.txt",
        license = "Copyright 2020 The $name Project Authors\n\nSIL OPEN FONT LICENSE Version 1.1\n".toByteArray(),
    )
}

/** A static family with a Regular and a Bold Italic file. */
internal fun staticFamily(name: String = "Test Mono", slug: String = "testmono"): FakeFamily {
    val regular = "${name.replace(" ", "")}-Regular.ttf"
    val boldItalic = "${name.replace(" ", "")}-BoldItalic.ttf"
    return FakeFamily(
        family = catalogFamily(name, "apache/$slug", GoogleFontLicense.Apache),
        metadata = """
            name: "$name"
            fonts {
              style: "normal"
              weight: 400
              filename: "$regular"
            }
            fonts {
              style: "italic"
              weight: 700
              filename: "$boldItalic"
            }
        """.trimIndent(),
        fonts = mapOf(
            regular to SyntheticTtfBuilder.buildTtf(familyName = name, os2WeightClass = 400),
            boldItalic to SyntheticTtfBuilder.buildTtf(familyName = name, os2WeightClass = 700, os2IsItalic = true),
        ),
        licenseName = "LICENSE.txt",
        license = "Apache License\nVersion 2.0, January 2004\n".toByteArray(),
    )
}
