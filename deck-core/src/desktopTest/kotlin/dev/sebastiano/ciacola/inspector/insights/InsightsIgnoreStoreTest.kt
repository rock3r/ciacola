package dev.sebastiano.ciacola.inspector.insights

import java.io.ByteArrayInputStream
import java.io.InputStream
import java.nio.charset.StandardCharsets
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalPathApi::class)
class InsightsIgnoreStoreTest {

    @Test
    fun `canonical serialization matches issue schema sketch and formats deterministically`() {
        val doc = InsightsIgnoreDocument(
            format = 1,
            ignores = listOf(
                InsightsIgnoreEntry(
                    rule = "EMOJI_AS_ICON",
                    scope = InsightsIgnoreScope.Slide,
                    slideId = "s06",
                    note = "Demonstrates grapheme and emoji ZWJ rendering",
                ),
            ),
        )
        val printed = InsightsIgnoreCodec.print(doc)
        val expected = """
            {
              "format": 1,
              "ignores": [
                {
                  "rule": "EMOJI_AS_ICON",
                  "scope": "slide",
                  "slideId": "s06",
                  "note": "Demonstrates grapheme and emoji ZWJ rendering"
                }
              ]
            }
        """.trimIndent() + "\n"
        assertEquals(expected, printed)

        val decoded = InsightsIgnoreCodec.decode(printed)
        assertTrue(decoded is InsightsIgnoreDecodeResult.Loaded)
        assertEquals(doc, decoded.document)
        assertEquals(emptyList(), decoded.warnings)
    }

    @Test
    fun `add and restore round-trips persist deterministically and coalesce updates`() {
        val dir = Files.createTempDirectory("ciacola-insights-ignores-")
        try {
            val deckFile = dir.resolve("my-talk.deck.json")
            val sidecarPath = InsightsIgnoreStore.sidecarPathForDeckFile(deckFile)
            assertEquals(dir.resolve("my-talk.insights-ignores.json").toAbsolutePath().normalize(), sidecarPath)

            val store = InsightsIgnoreStore.forDeckFile(deckFile)
            assertFalse(store.isReadOnly)
            assertEquals(InsightsIgnoreDocument.Empty, store.load())
            assertFalse(Files.exists(sidecarPath), "Loading absent sidecar must not create a file")

            // Saving empty when file does not exist must not clutter directory.
            assertTrue(store.save(InsightsIgnoreDocument.Empty))
            assertFalse(Files.exists(sidecarPath))

            val slideEntry = InsightsIgnoreEntry(
                rule = "EMOJI_AS_ICON",
                scope = InsightsIgnoreScope.Slide,
                slideId = "s06",
                note = "Demonstrates grapheme and emoji ZWJ rendering",
            )
            val elementEntry = InsightsIgnoreEntry(
                rule = "CARDITIS",
                scope = InsightsIgnoreScope.Element,
                slideId = "s02",
                nodeId = "s02:card-1",
                note = "Intentional comparison card",
            )
            val deckEntry = InsightsIgnoreEntry(
                rule = "DECORATIVE_EYEBROW",
                scope = InsightsIgnoreScope.Deck,
            )

            // Add in arbitrary order -> stored deterministically sorted.
            assertTrue(store.addIgnore(slideEntry))
            assertTrue(store.addIgnore(deckEntry))
            assertTrue(store.addIgnore(elementEntry))
            assertTrue(Files.isRegularFile(sidecarPath))

            val loaded = store.load()
            assertEquals(
                listOf("CARDITIS", "DECORATIVE_EYEBROW", "EMOJI_AS_ICON"),
                loaded.ignores.map { it.rule },
            )
            assertTrue(store.isIgnored("EMOJI_AS_ICON", slideId = "s06", nodeId = "anything"))
            assertTrue(store.isIgnored("CARDITIS", slideId = "s02", nodeId = "s02:card-1"))
            assertFalse(store.isIgnored("CARDITIS", slideId = "s02", nodeId = "s02:card-2"))
            assertTrue(store.isIgnored("DECORATIVE_EYEBROW", slideId = "s99", nodeId = null))

            // Updating an existing key replaces note instead of duplicating entry.
            assertTrue(store.addIgnore(elementEntry.copy(note = "Updated rationale")))
            val afterUpdate = store.load()
            assertEquals(3, afterUpdate.ignores.size)
            assertEquals(
                "Updated rationale",
                afterUpdate.findMatchingIgnore("CARDITIS", "s02", "s02:card-1")?.note,
            )

            // Writing the same set in reverse order produces byte-identical JSON.
            val bytesBefore = Files.readString(sidecarPath, StandardCharsets.UTF_8)
            assertTrue(store.save(InsightsIgnoreDocument(ignores = afterUpdate.ignores.reversed())))
            val bytesAfter = Files.readString(sidecarPath, StandardCharsets.UTF_8)
            assertEquals(bytesBefore, bytesAfter)

            // Restoring removes exact entry and updates file cleanly.
            assertTrue(store.restoreIgnore(elementEntry))
            assertFalse(store.isIgnored("CARDITIS", slideId = "s02", nodeId = "s02:card-1"))
            assertFalse(store.restoreIgnore(elementEntry), "Second restore of missing entry returns false")
            assertEquals(2, store.load().ignores.size)

            // Restoring remaining entries updates existing file to canonical empty document (or deletes if requested).
            assertTrue(store.restoreWhere { true })
            assertEquals(InsightsIgnoreDocument.Empty, store.load())
            assertEquals("{\n  \"format\": 1,\n  \"ignores\": []\n}\n", Files.readString(sidecarPath, StandardCharsets.UTF_8))

            // Add and restore with deleteWhenEmpty = true removes the file cleanly.
            assertTrue(store.addIgnore(slideEntry))
            assertTrue(store.restoreIgnore(slideEntry, deleteWhenEmpty = true))
            assertFalse(Files.exists(sidecarPath))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `missing, blank, malformed, wrong-type, or newer-format files fall back cleanly without crashing`() {
        val dir = Files.createTempDirectory("ciacola-insights-malformed-")
        try {
            val sidecar = dir.resolve("broken.insights-ignores.json")
            val warnings = mutableListOf<String>()
            val store = InsightsIgnoreStore(sidecar, warn = warnings::add)

            // 1. Missing file -> empty, no warnings.
            assertEquals(InsightsIgnoreDocument.Empty, store.load())
            assertNull(store.lastLoadWarning)
            assertTrue(warnings.isEmpty())

            // 2. Malformed JSON -> empty + warning.
            Files.writeString(sidecar, "{ not valid json", StandardCharsets.UTF_8)
            assertEquals(InsightsIgnoreDocument.Empty, store.load())
            assertNotNull(store.lastLoadWarning)
            assertTrue(warnings.isNotEmpty())

            // 3. Root array instead of object -> empty + warning.
            warnings.clear()
            Files.writeString(sidecar, "[]", StandardCharsets.UTF_8)
            assertEquals(InsightsIgnoreDocument.Empty, store.load())
            assertNotNull(store.lastLoadWarning)

            // 4. Newer format version -> empty + warning.
            warnings.clear()
            Files.writeString(sidecar, """{"format": 99, "ignores": []}""", StandardCharsets.UTF_8)
            assertEquals(InsightsIgnoreDocument.Empty, store.load())
            assertTrue(store.lastLoadWarning?.contains("newer") == true)

            // 5. Non-integer format version -> empty + warning.
            warnings.clear()
            Files.writeString(sidecar, """{"format": 1.5, "ignores": []}""", StandardCharsets.UTF_8)
            assertEquals(InsightsIgnoreDocument.Empty, store.load())
            assertNotNull(store.lastLoadWarning)

            // 6. Unknown scope value -> empty + warning.
            warnings.clear()
            Files.writeString(
                sidecar,
                """{"format":1,"ignores":[{"rule":"X","scope":"universe"}]}""",
                StandardCharsets.UTF_8,
            )
            assertEquals(InsightsIgnoreDocument.Empty, store.load())
            assertNotNull(store.lastLoadWarning)

            // 7. Partially invalid entries -> invalid entries skipped with warning while valid entries survive.
            warnings.clear()
            Files.writeString(
                sidecar,
                """
                {
                  "format": 1,
                  "ignores": [
                    {"rule": "EMOJI_AS_ICON", "scope": "element", "slideId": "s01"},
                    {"rule": "CARDITIS", "scope": "slide", "slideId": "s02", "note": "Valid"}
                  ]
                }
                """.trimIndent(),
                StandardCharsets.UTF_8,
            )
            val partial = store.load()
            assertEquals(1, partial.ignores.size)
            assertEquals("CARDITIS", partial.ignores.single().rule)
            assertNotNull(store.lastLoadWarning)

            // 8. Directory instead of regular file -> empty + warning, no crash.
            warnings.clear()
            val dirSidecar = dir.resolve("dir.insights-ignores.json")
            Files.createDirectory(dirSidecar)
            val dirStore = InsightsIgnoreStore(dirSidecar, warn = warnings::add)
            assertEquals(InsightsIgnoreDocument.Empty, dirStore.load())
            assertNotNull(dirStore.lastLoadWarning)
            assertFalse(dirStore.save(InsightsIgnoreDocument(ignores = listOf(InsightsIgnoreEntry("R", InsightsIgnoreScope.Deck)))))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `atomic temp-file write falls back on AtomicMoveNotSupportedException and cleans up temp files on failure`() {
        val dir = Files.createTempDirectory("ciacola-insights-atomic-")
        try {
            val sidecar = dir.resolve("atomic.insights-ignores.json")
            val store = InsightsIgnoreStore(sidecar)
            Files.writeString(sidecar, """{"format":1,"ignores":[{"rule":"OLD","scope":"deck"}]}""", StandardCharsets.UTF_8)

            val newContent = InsightsIgnoreCodec.print(
                InsightsIgnoreDocument(
                    ignores = listOf(InsightsIgnoreEntry(rule = "NEW", scope = InsightsIgnoreScope.Deck)),
                ),
            )

            // Fallback path when ATOMIC_MOVE is unsupported: replaces target cleanly and removes tmp file.
            var fallbackInvoked = false
            store.writeAtomically(
                targetFile = sidecar,
                content = newContent,
                atomicMove = { _, _ -> throw AtomicMoveNotSupportedException("a", "b", "simulated") },
                fallbackMove = { from, to ->
                    fallbackInvoked = true
                    Files.move(from, to, java.nio.file.StandardCopyOption.REPLACE_EXISTING)
                },
            )
            assertTrue(fallbackInvoked)
            assertEquals(newContent, Files.readString(sidecar, StandardCharsets.UTF_8))
            assertEquals(listOf("atomic.insights-ignores.json"), listFileNames(dir))

            // Failed move preserves original file contents and leaves zero stray .tmp files behind.
            var writeExceptionCaught = false
            try {
                store.writeAtomically(
                    targetFile = sidecar,
                    content = """{"format":1,"ignores":[]}""",
                    atomicMove = { _, _ -> throw java.io.IOException("simulated disk error") },
                )
            } catch (_: java.io.IOException) {
                writeExceptionCaught = true
            }
            assertTrue(writeExceptionCaught)
            assertEquals(newContent, Files.readString(sidecar, StandardCharsets.UTF_8))
            assertEquals(listOf("atomic.insights-ignores.json"), listFileNames(dir))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `bundled classpath decks read sidecar if present and refuse persistence writes gracefully`() {
        val sidecarJson = """
            {
              "format": 1,
              "ignores": [
                {
                  "rule": "EMOJI_AS_ICON",
                  "scope": "slide",
                  "slideId": "s06",
                  "note": "Bundled design exception"
                }
              ]
            }
        """.trimIndent()
        val classLoader = object : ClassLoader(this::class.java.classLoader) {
            override fun getResourceAsStream(name: String): InputStream? {
                if (name == "decks/bundled-demo.insights-ignores.json") {
                    return ByteArrayInputStream(sidecarJson.toByteArray(StandardCharsets.UTF_8))
                }
                return super.getResourceAsStream(name)
            }
        }

        val presentStore = InsightsIgnoreStore.forClasspathDeck(
            deckResourcePath = "decks/bundled-demo.deck.json",
            classLoader = classLoader,
        )
        assertTrue(presentStore.isReadOnly)
        val loaded = presentStore.load()
        assertEquals(1, loaded.ignores.size)
        assertTrue(presentStore.isIgnored("EMOJI_AS_ICON", slideId = "s06", nodeId = "s06:title"))
        assertFalse(presentStore.isIgnored("EMOJI_AS_ICON", slideId = "s01", nodeId = "s01:title"))

        // All write mutations return false / no-op without throwing on classpath decks.
        val extra = InsightsIgnoreEntry(rule = "CARDITIS", scope = InsightsIgnoreScope.Deck)
        assertFalse(presentStore.addIgnore(extra))
        assertFalse(presentStore.restoreIgnore(loaded.ignores.single()))
        assertFalse(presentStore.restoreWhere { true })
        assertFalse(presentStore.save(InsightsIgnoreDocument(ignores = listOf(extra))))
        val writeRes = presentStore.saveWithResult(InsightsIgnoreDocument(ignores = listOf(extra)))
        assertTrue(writeRes is InsightsIgnoreWriteResult.ReadOnly)
        val updateRes = presentStore.update { InsightsIgnoreDocument.Empty }
        assertTrue(updateRes is InsightsIgnoreUpdateResult.ReadOnly)
        assertEquals(loaded, presentStore.load())

        // Missing bundled sidecar returns Empty gracefully and stays read-only.
        val missingStore = InsightsIgnoreStore.forClasspathDeck(
            deckResourcePath = "decks/nonexistent-deck.deck.json",
            classLoader = classLoader,
        )
        assertTrue(missingStore.isReadOnly)
        assertEquals(InsightsIgnoreDocument.Empty, missingStore.load())
        assertFalse(missingStore.addIgnore(extra))
    }

    @Test
    fun `read-modify-write mutations reject malformed or newer-format files without overwriting them`() {
        val dir = Files.createTempDirectory("ciacola-insights-protect-")
        try {
            val sidecar = dir.resolve("protected.insights-ignores.json")
            val store = InsightsIgnoreStore(sidecar)
            val entry = InsightsIgnoreEntry(rule = "NEW_RULE", scope = InsightsIgnoreScope.Deck)

            // Malformed JSON: load() still falls back to Empty for read/filtering,
            // but addIgnore / restoreIgnore / restoreWhere / update refuse to overwrite disk.
            val brokenPayload = "{ not valid json"
            Files.writeString(sidecar, brokenPayload, StandardCharsets.UTF_8)
            assertEquals(InsightsIgnoreDocument.Empty, store.load())
            assertTrue(store.loadWithResult() is InsightsIgnoreDecodeResult.FallbackEmpty)
            assertFalse(store.addIgnore(entry))
            assertFalse(store.restoreIgnore(entry))
            assertFalse(store.restoreWhere { true })
            val malformedUpdate = store.update { current -> current.copy(ignores = current.ignores + entry) }
            assertTrue(malformedUpdate is InsightsIgnoreUpdateResult.LoadFailed)
            assertEquals(brokenPayload, Files.readString(sidecar, StandardCharsets.UTF_8))

            // Newer format version: existing file must remain untouched on add/restore/update.
            val newerPayload = """
                {
                  "format": 99,
                  "ignores": [
                    {
                      "rule": "FUTURE_RULE",
                      "scope": "deck",
                      "note": "Written by newer app"
                    }
                  ]
                }
            """.trimIndent() + "\n"
            Files.writeString(sidecar, newerPayload, StandardCharsets.UTF_8)
            assertEquals(InsightsIgnoreDocument.Empty, store.load())
            assertTrue(store.loadWithResult() is InsightsIgnoreDecodeResult.FallbackEmpty)
            assertFalse(store.addIgnore(entry))
            assertFalse(store.restoreIgnore(InsightsIgnoreEntry(rule = "FUTURE_RULE", scope = InsightsIgnoreScope.Deck)))
            assertFalse(store.restoreWhere { true })
            val newerUpdate = store.update { current -> current.copy(ignores = current.ignores + entry) }
            assertTrue(newerUpdate is InsightsIgnoreUpdateResult.LoadFailed)
            assertEquals(newerPayload, Files.readString(sidecar, StandardCharsets.UTF_8))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `update propagates persistence failures and rejected format versions`() {
        val dir = Files.createTempDirectory("ciacola-insights-update-fail-")
        try {
            val sidecar = dir.resolve("update.insights-ignores.json")
            val store = InsightsIgnoreStore(sidecar)
            val initial = InsightsIgnoreEntry(rule = "OLD_RULE", scope = InsightsIgnoreScope.Deck)
            assertTrue(store.addIgnore(initial))
            val beforeText = Files.readString(sidecar, StandardCharsets.UTF_8)

            // Persistence failure after writability check -> SaveFailed, file untouched.
            val next = InsightsIgnoreEntry(rule = "NEW_RULE", scope = InsightsIgnoreScope.Deck)
            val saveFailed = store.updateInternal(
                writer = { _, _ -> throw java.io.IOException("simulated disk full") },
            ) { current ->
                current.copy(ignores = current.ignores + next)
            }
            assertTrue(saveFailed is InsightsIgnoreUpdateResult.SaveFailed)
            assertEquals(beforeText, Files.readString(sidecar, StandardCharsets.UTF_8))
            assertEquals(listOf(initial), store.load().ignores)

            // Unsupported format version -> Rejected, file untouched.
            val rejected = store.update { current ->
                current.copy(format = 2, ignores = current.ignores + next)
            }
            assertTrue(rejected is InsightsIgnoreUpdateResult.Rejected)
            assertEquals(beforeText, Files.readString(sidecar, StandardCharsets.UTF_8))
            assertEquals(listOf(initial), store.load().ignores)

            // Valid update -> Updated and persisted.
            val succeeded = store.update { current ->
                current.copy(ignores = current.ignores + next)
            }
            assertTrue(succeeded is InsightsIgnoreUpdateResult.Updated)
            assertEquals(2, succeeded.document.ignores.size)
            assertEquals(succeeded.document, store.load())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `filterUnignored suppresses matching findings and leaves unrelated findings intact`() {
        val dir = Files.createTempDirectory("ciacola-insights-filter-")
        try {
            val store = InsightsIgnoreStore.forDeckFile(dir.resolve("demo.deck.json"))
            store.addIgnore(
                InsightsIgnoreEntry(
                    rule = "EMOJI_AS_ICON",
                    scope = InsightsIgnoreScope.Slide,
                    slideId = "s06",
                    note = "Allowed on emoji slide",
                ),
            )
            store.addIgnore(
                InsightsIgnoreEntry(
                    rule = "CARDITIS",
                    scope = InsightsIgnoreScope.Element,
                    slideId = "s02",
                    nodeId = "s02:hero-card",
                ),
            )

            data class Finding(val rule: String, val slideId: String?, val nodeId: String?)

            val findings = listOf(
                Finding("EMOJI_AS_ICON", "s06", "s06:title"),
                Finding("EMOJI_AS_ICON", "s07", "s07:title"),
                Finding("CARDITIS", "s02", "s02:hero-card"),
                Finding("CARDITIS", "s02", "s02:other-card"),
            )
            val remaining = store.filterUnignored(
                items = findings,
                ruleOf = { it.rule },
                slideIdOf = { it.slideId },
                nodeIdOf = { it.nodeId },
            )
            assertEquals(
                listOf(
                    Finding("EMOJI_AS_ICON", "s07", "s07:title"),
                    Finding("CARDITIS", "s02", "s02:other-card"),
                ),
                remaining,
            )
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `sidecar path helpers preserve stem and deck id conventions`() {
        val dir = Path.of("/tmp/decks").toAbsolutePath().normalize()
        assertEquals(
            dir.resolve("foundation.insights-ignores.json"),
            InsightsIgnoreStore.sidecarPathForDeckFile(dir.resolve("foundation.deck.json")),
        )
        assertEquals(
            dir.resolve("custom.insights-ignores.json"),
            InsightsIgnoreStore.sidecarPathForDeckId(dir, "custom"),
        )
        assertEquals(
            "decks/foundation.insights-ignores.json",
            InsightsIgnoreStore.sidecarResourcePathForDeckResource("decks/foundation.deck.json"),
        )
        assertEquals(
            "decks/custom.insights-ignores.json",
            InsightsIgnoreStore.sidecarResourcePathForDeckResource("/decks/custom.deck.json"),
        )
    }

    @Test
    fun `non-writable file path reports ReadOnly and disables persistence writes gracefully`() {
        val dir = Files.createTempDirectory("ciacola-insights-ro-")
        try {
            val sidecar = dir.resolve("readonly.insights-ignores.json")
            val validJson = InsightsIgnoreCodec.print(
                InsightsIgnoreDocument(
                    ignores = listOf(
                        InsightsIgnoreEntry(
                            rule = "CARDITIS",
                            scope = InsightsIgnoreScope.Deck,
                            note = "Read-only fixture",
                        ),
                    ),
                ),
            )
            Files.writeString(sidecar, validJson, StandardCharsets.UTF_8)
            val writableSet = sidecar.toFile().setReadOnly()
            if (writableSet && !Files.isWritable(sidecar)) {
                val store = InsightsIgnoreStore(sidecar)
                assertTrue(store.isReadOnly)
                assertTrue(store.isIgnored("CARDITIS", slideId = "s01", nodeId = null))
                assertFalse(store.addIgnore(InsightsIgnoreEntry("NEW_RULE", InsightsIgnoreScope.Deck)))
                assertFalse(store.restoreIgnore(InsightsIgnoreEntry("CARDITIS", InsightsIgnoreScope.Deck)))
                val res = store.saveWithResult(InsightsIgnoreDocument.Empty)
                assertTrue(res is InsightsIgnoreWriteResult.ReadOnly)
                assertEquals(validJson, Files.readString(sidecar, StandardCharsets.UTF_8))
            }
        } finally {
            dir.resolve("readonly.insights-ignores.json").toFile().setWritable(true)
            dir.deleteRecursively()
        }
    }

    @Test
    fun `decode handles format zero, string format, non-canonical field order, and extra keys resiliently`() {
        val zeroFormat = InsightsIgnoreCodec.decode("""{"format": 0, "ignores": []}""")
        assertTrue(zeroFormat is InsightsIgnoreDecodeResult.FallbackEmpty)

        val stringFormat = InsightsIgnoreCodec.decode("""{"format": "1", "ignores": []}""")
        assertTrue(stringFormat is InsightsIgnoreDecodeResult.FallbackEmpty)

        val nonCanonical = """
            {
              "ignores": [
                {
                  "note": "Kept despite extra key",
                  "unknownField": 123,
                  "scope": "deck",
                  "rule": "COPY_PASTED_ANIMATION"
                }
              ],
              "format": 1,
              "extraRootKey": true
            }
        """.trimIndent()
        val decoded = InsightsIgnoreCodec.decode(nonCanonical)
        assertTrue(decoded is InsightsIgnoreDecodeResult.Loaded)
        assertEquals(1, decoded.document.ignores.size)
        assertEquals("COPY_PASTED_ANIMATION", decoded.document.ignores.single().rule)
        assertEquals("Kept despite extra key", decoded.document.ignores.single().note)
    }

    @Test
    fun `the ignore list can be read by others like any new file and keeps the permissions it is given`() {
        val dir = Files.createTempDirectory("ciacola-insights-permissions-")
        try {
            if ("posix" !in dir.fileSystem.supportedFileAttributeViews()) return
            fun permissionsOf(file: Path) = PosixFilePermissions.toString(Files.getPosixFilePermissions(file))
            val sidecar = dir.resolve("talk.insights-ignores.json")
            val store = InsightsIgnoreStore(sidecar)

            assertTrue(store.addIgnore(InsightsIgnoreEntry("CARDITIS", InsightsIgnoreScope.Deck)))
            assertEquals(permissionsOf(Files.createFile(dir.resolve("any-new-file"))), permissionsOf(sidecar))

            Files.setPosixFilePermissions(sidecar, PosixFilePermissions.fromString("rw-rw-r--"))
            assertTrue(store.addIgnore(InsightsIgnoreEntry("EMOJI_AS_ICON", InsightsIgnoreScope.Deck)))
            assertEquals("rw-rw-r--", permissionsOf(sidecar))
        } finally {
            dir.deleteRecursively()
        }
    }

    private fun listFileNames(dir: Path): List<String> =
        Files.list(dir).use { stream -> stream.map { it.fileName.toString() }.sorted().toList() }

    @Test
    fun `an ignore list that cannot be read is never quoted in the warning`() {
        for (unreadable in listOf(
            """{"format": 1, "ignores": [{"rule": "X", "scope": "deck", "note": "placeholder note" "x": 1}]}""",
            """{"format": 1, "ignores": [{"rule": "X", "scope": "placeholder note"}]}""",
        )) {
            val result = InsightsIgnoreCodec.decode(unreadable)
            assertTrue(result is InsightsIgnoreDecodeResult.FallbackEmpty)
            assertFalse("placeholder note" in result.reason, "The warning must not quote the file: ${result.reason}")
        }
    }
}
