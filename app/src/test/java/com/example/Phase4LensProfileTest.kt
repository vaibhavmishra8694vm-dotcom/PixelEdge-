package com.example

import com.example.core.common.AppResult
import com.example.core.graph.EditGraph
import com.example.core.graph.EditNodeKind
import com.example.core.graph.NodeParamValue
import com.example.core.graph.PxeRecipeCodec
import com.example.core.imaging.lens.LensDistortionEntry
import com.example.core.imaging.lens.LensDistortionModel
import com.example.core.imaging.lens.LensMatchQuery
import com.example.core.imaging.lens.LensProfileEntry
import com.example.core.imaging.lens.LensProfileMatcher
import com.example.core.imaging.lens.LensProfileSource
import com.example.core.imaging.lens.LensTcaEntry
import com.example.core.imaging.lens.LensTcaModel
import com.example.core.imaging.lens.LensVignettingEntry
import com.example.core.imaging.lens.LensfunDatabase
import com.example.core.imaging.lens.LensfunXmlParser
import com.example.core.imaging.raw.DngFixVignetteRadial
import com.example.core.imaging.raw.DngLensProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.zip.GZIPInputStream

class Phase4LensProfileTest {

    private fun assetsRoot(): File {
        val fromModule = File("src/main/assets")
        if (fromModule.isDirectory) return fromModule
        val fromRepoRoot = File("app/src/main/assets")
        if (fromRepoRoot.isDirectory) return fromRepoRoot
        error("Could not locate app/src/main/assets from ${File(".").absolutePath}")
    }

    private fun resRoot(): File {
        val fromModule = File("src/main/res")
        if (fromModule.isDirectory) return fromModule
        val fromRepoRoot = File("app/src/main/res")
        if (fromRepoRoot.isDirectory) return fromRepoRoot
        error("Could not locate app/src/main/res from ${File(".").absolutePath}")
    }

    @Test
    fun bundledLensfunDatabaseMatchesPinnedSizeSha256AndParsesCleanly() {
        val dbFile = File(assetsRoot(), LensfunDatabase.BUNDLED_ASSET_PATH)
        assertTrue("Missing bundled Lensfun database: ${dbFile.path}", dbFile.isFile)
        val gzBytes = dbFile.readBytes()
        assertEquals(LensfunDatabase.BUNDLED_EXPECTED_BYTES, gzBytes.size.toLong())
        assertEquals(LensfunDatabase.BUNDLED_SHA256, LensfunXmlParser.sha256Hex(gzBytes))

        val parsed = GZIPInputStream(gzBytes.inputStream()).use { stream ->
            LensfunXmlParser.parseStream(stream, source = LensProfileSource.LENSFUN_BUNDLED)
        }
        assertTrue("Bundled Lensfun DB failed to parse: ${parsed.exceptionOrNull()}", parsed.isSuccess)
        val db = parsed.getOrThrow()
        assertEquals(52, db.mounts.size)
        assertEquals(1062, db.cameras.size)
        assertEquals(1583, db.lenses.size)

        // Real lookup against bundled official entries
        val match = LensProfileMatcher.resolve(
            query = LensMatchQuery(
                cameraMake = "Sony",
                cameraModel = "ILCE-7M3",
                lensModel = "FE 24-70mm f/2.8 GM",
                focalLengthMm = 35f,
                apertureFNumber = 2.8f,
                imageAspect = 1.5f
            ),
            embeddedDngProfile = null,
            userDatabases = emptyList(),
            bundledDatabase = db
        )
        assertEquals(LensProfileSource.LENSFUN_BUNDLED, match.activeSource)
        assertNotNull("Expected real Sony FE 24-70mm match", match.bestMatch)
        assertTrue(match.bestMatch!!.lens.hasApplicableCorrections)
    }

    @Test
    fun parsesPoly3Poly5PtlensTcaAndVignettingWithCorrectSignConventions() {
        val sampleXml = """
            <lensdatabase version="2">
                <camera>
                    <maker>TestCam</maker>
                    <model>M1</model>
                    <mount>TestMount</mount>
                    <cropfactor>1.0</cropfactor>
                </camera>
                <lens>
                    <maker>TestOptics</maker>
                    <model>24-70mm f/2.8</model>
                    <mount>TestMount</mount>
                    <cropfactor>1.0</cropfactor>
                    <calibration>
                        <distortion model="ptlens" focal="24" a="0.001" b="-0.03" c="0.0"/>
                        <distortion model="ptlens" focal="70" a="0.0" b="0.02" c="0.0"/>
                        <tca model="linear" focal="24" kr="1.002" kb="0.998"/>
                        <tca model="poly3" focal="50" vr="1.001" cr="0.0" br="0.0005" vb="0.999" cb="0.0" bb="-0.0002"/>
                        <vignetting model="pa" focal="24" aperture="2.8" distance="1000" k1="-0.8" k2="0.2" k3="0.0"/>
                        <vignetting model="pa" focal="24" aperture="8.0" distance="1000" k1="-0.2" k2="0.0" k3="0.0"/>
                    </calibration>
                </lens>
                <lens>
                    <maker>PolyMaker</maker>
                    <model>Poly3 Prime 35mm</model>
                    <mount>TestMount</mount>
                    <cropfactor>1.5</cropfactor>
                    <calibration>
                        <distortion model="poly3" focal="35" k1="-0.02"/>
                    </calibration>
                </lens>
                <lens>
                    <maker>PolyMaker</maker>
                    <model>Poly5 Prime 50mm</model>
                    <mount>TestMount</mount>
                    <cropfactor>1.5</cropfactor>
                    <calibration>
                        <distortion model="poly5" focal="50" k1="0.015" k2="-0.002"/>
                    </calibration>
                </lens>
            </lensdatabase>
        """.trimIndent()

        val db = LensfunXmlParser.parseBytes(sampleXml.toByteArray(Charsets.UTF_8)).getOrThrow()
        assertEquals(3, db.lenses.size)

        val zoom = db.lenses[0]
        // Barrel distortion (b = -0.03) -> negative lensDistortion
        val corr24 = zoom.toOpticsCorrections(focalLengthMm = 24f, apertureFNumber = 2.8f, imageAspect = 1.5f)
        assertTrue("Expected negative distortion for barrel lens, got ${corr24.lensDistortion}", corr24.lensDistortion < 0f)
        // Darkened corners (k1 + k2 = -0.6, V=0.4) -> positive vignette brightening
        assertTrue("Expected positive vignette correction, got ${corr24.vignetteAmount}", corr24.vignetteAmount > 0f)
        // kr > 1 samples red outward (+), kb < 1 samples blue inward (-)
        assertTrue("Expected positive R/C shift, got ${corr24.redCyanShift}", corr24.redCyanShift > 0f)
        assertTrue("Expected negative B/Y shift, got ${corr24.blueYellowShift}", corr24.blueYellowShift < 0f)

        // Pincushion distortion at 70mm (b = +0.02) -> positive lensDistortion
        val corr70 = zoom.toOpticsCorrections(focalLengthMm = 70f, apertureFNumber = 8f, imageAspect = 1.5f)
        assertTrue("Expected positive distortion for pincushion lens, got ${corr70.lensDistortion}", corr70.lensDistortion > 0f)
        // Stopped down f/8 vignetting must be smaller than wide-open f/2.8
        assertTrue("Expected less vignetting at f/8 than f/2.8", corr70.vignetteAmount < corr24.vignetteAmount)

        // Poly3 negative k1 -> negative lensDistortion; Poly5 positive k1 -> positive lensDistortion
        val poly3Corr = db.lenses[1].toOpticsCorrections(focalLengthMm = 35f, imageAspect = 1.5f)
        val poly5Corr = db.lenses[2].toOpticsCorrections(focalLengthMm = 50f, imageAspect = 1.5f)
        assertTrue(poly3Corr.lensDistortion < 0f)
        assertTrue(poly5Corr.lensDistortion > 0f)
    }

    @Test
    fun priorityOrderFavorsEmbeddedDngOverUserXmlOverBundledDb() {
        val lensXml = LensProfileEntry(
            id = "lensfun_bundled:sony_50",
            maker = "Sony",
            model = "FE 50mm f/1.8",
            mounts = listOf("Sony E"),
            cropFactor = 1f,
            source = LensProfileSource.LENSFUN_BUNDLED,
            distortions = listOf(LensDistortionEntry(LensDistortionModel.POLY3, 50f, k1 = -0.01f))
        )
        val userXml = lensXml.copy(
            id = "lensfun_user:sony_50",
            source = LensProfileSource.LENSFUN_USER_IMPORTED,
            distortions = listOf(LensDistortionEntry(LensDistortionModel.POLY3, 50f, k1 = -0.02f))
        )
        val bundledDb = LensfunDatabase(lenses = listOf(lensXml))
        val userDb = LensfunDatabase(lenses = listOf(userXml))
        val query = LensMatchQuery(cameraMake = "Sony", lensModel = "FE 50mm f/1.8", focalLengthMm = 50f)

        // 1. Embedded DNG wins when present
        val dngProfile = DngLensProfile(
            fixVignetteRadial = DngFixVignetteRadial(
                k0 = 0.5,
                k1 = 0.0,
                k2 = 0.0,
                k3 = 0.0,
                k4 = 0.0,
                centerX = 0.5,
                centerY = 0.5,
                sourceTag = 51022
            )
        )
        val withDng = LensProfileMatcher.resolve(query, dngProfile, listOf(userDb), bundledDb)
        assertEquals(LensProfileSource.EMBEDDED_DNG, withDng.activeSource)

        // 2. User-imported XML wins over bundled DB
        val withUser = LensProfileMatcher.resolve(query, null, listOf(userDb), bundledDb)
        assertEquals(LensProfileSource.LENSFUN_USER_IMPORTED, withUser.activeSource)
        assertEquals(userXml.id, withUser.bestMatch?.lens?.id)

        // 3. Bundled DB used when neither DNG nor user XML matches
        val bundledOnly = LensProfileMatcher.resolve(query, null, emptyList(), bundledDb)
        assertEquals(LensProfileSource.LENSFUN_BUNDLED, bundledOnly.activeSource)
        assertEquals(lensXml.id, bundledOnly.bestMatch?.lens?.id)
    }

    @Test
    fun rejectsDoctypeXxeAndMalformedXml() {
        val xxe = """
            <!DOCTYPE lensdatabase [<!ENTITY xxe SYSTEM "file:///etc/passwd">]>
            <lensdatabase><lens><maker>&xxe;</maker><model>Bad</model></lens></lensdatabase>
        """.trimIndent()
        assertTrue(LensfunXmlParser.parseBytes(xxe.toByteArray(Charsets.UTF_8)).isFailure)
        assertTrue(LensfunXmlParser.parseBytes("<not-lensfun/>".toByteArray(Charsets.UTF_8)).isFailure)
        assertTrue(LensfunXmlParser.parseBytes(ByteArray(0)).isFailure)
        assertFalse(LensfunXmlParser.parseBytes("not xml at all".toByteArray(Charsets.UTF_8)).isSuccess)
    }

    @Test
    fun pxeRecipesV1ThroughV8RemainCompatibleAndPersistLensProfileMetadata() {
        val baseGraph = EditGraph.defaultStudioGraph("content://media/photo/42")
        val caNode = EditGraph.defaultNodeForKind(EditNodeKind.CHROMATIC_ABERRATION, com.example.core.graph.EditNodeId("node_ca"))
            .let { n ->
                n.copy(
                    parameters = n.parameters + mapOf(
                        EditGraph.PARAM_OPTICS_PROFILE_ENABLED to NodeParamValue.BoolValue(true),
                        EditGraph.PARAM_OPTICS_PROFILE_ID to NodeParamValue.StringValue("lensfun_bundled:sony_fe_24_70"),
                        EditGraph.PARAM_OPTICS_PROFILE_SOURCE to NodeParamValue.StringValue(LensProfileSource.LENSFUN_BUNDLED.code),
                        EditGraph.PARAM_OPTICS_PROFILE_LABEL to NodeParamValue.StringValue("Sony FE 24-70mm f/2.8 GM")
                    )
                )
            }
        val graph = baseGraph.copy(nodes = baseGraph.nodes + caNode)
        val encoded = PxeRecipeCodec.encode(graph, emptyList(), pretty = false)
        assertTrue(encoded.contains("\"schemaVersion\":8"))

        val decodedRes = PxeRecipeCodec.decode(encoded)
        assertTrue(decodedRes is AppResult.Success)
        val decodedCa = (decodedRes as AppResult.Success).data.graph.nodes
            .first { it.kind == EditNodeKind.CHROMATIC_ABERRATION }
        assertEquals("lensfun_bundled:sony_fe_24_70", decodedCa.stringParam(EditGraph.PARAM_OPTICS_PROFILE_ID))
        assertEquals(LensProfileSource.LENSFUN_BUNDLED.code, decodedCa.stringParam(EditGraph.PARAM_OPTICS_PROFILE_SOURCE))
        assertEquals("Sony FE 24-70mm f/2.8 GM", decodedCa.stringParam(EditGraph.PARAM_OPTICS_PROFILE_LABEL))

        for (ver in 1..8) {
            val legacyJson = encoded.replace("\"schemaVersion\":8", "\"schemaVersion\":$ver")
            val res = PxeRecipeCodec.decode(legacyJson)
            assertTrue("Expected v$ver recipe to decode cleanly", res is AppResult.Success)
            assertEquals(ver, (res as AppResult.Success).data.schemaVersion)
        }
    }

    @Test
    fun phase4OpticsStringsExistInBothEnglishAndHindi() {
        val en = File(resRoot(), "values/strings.xml").readText(Charsets.UTF_8)
        val hi = File(resRoot(), "values-hi/strings.xml").readText(Charsets.UTF_8)
        val keys = listOf(
            "editor_optics_profile_lensfun_bundled",
            "editor_optics_profile_lensfun_user",
            "editor_optics_profile_match_bundled",
            "editor_optics_profile_match_user",
            "editor_optics_profile_matching",
            "editor_optics_profile_no_auto_match",
            "editor_optics_db_ready_summary",
            "editor_optics_db_user_only_summary",
            "editor_optics_choose_lens",
            "editor_optics_import_xml",
            "editor_optics_remove_xml",
            "editor_optics_clear_profile",
            "editor_optics_picker_title",
            "editor_optics_picker_search_hint",
            "editor_optics_picker_clear_search",
            "editor_optics_picker_empty",
            "editor_optics_imported_files_label",
            "editor_optics_source_bundled_db",
            "editor_optics_source_user_xml",
            "editor_optics_lensfun_applied_msg",
            "editor_optics_import_success",
            "editor_optics_import_removed"
        )
        for (key in keys) {
            assertTrue("Missing EN string: $key", en.contains("name=\"$key\""))
            assertTrue("Missing HI string: $key", hi.contains("name=\"$key\""))
        }
    }

    @Test
    fun focalLengthInterpolationStaysMonotonic() {
        val entry = LensProfileEntry(
            id = "test:zoom",
            maker = "Test",
            model = "16-35mm",
            mounts = listOf("Test"),
            cropFactor = 1f,
            tcas = listOf(
                LensTcaEntry(LensTcaModel.LINEAR, 16f, kr = 1.000f, kb = 1.000f),
                LensTcaEntry(LensTcaModel.LINEAR, 35f, kr = 1.004f, kb = 0.996f)
            ),
            vignettings = listOf(
                LensVignettingEntry(16f, 2.8f, 10f, k1 = -0.7f),
                LensVignettingEntry(35f, 2.8f, 10f, k1 = -0.3f)
            )
        )
        val c16 = entry.toOpticsCorrections(focalLengthMm = 16f, apertureFNumber = 2.8f)
        val c25 = entry.toOpticsCorrections(focalLengthMm = 25.5f, apertureFNumber = 2.8f)
        val c35 = entry.toOpticsCorrections(focalLengthMm = 35f, apertureFNumber = 2.8f)
        assertTrue(c16.redCyanShift < c25.redCyanShift && c25.redCyanShift < c35.redCyanShift)
        assertTrue(c16.blueYellowShift > c25.blueYellowShift && c25.blueYellowShift > c35.blueYellowShift)
        assertTrue(c16.vignetteAmount > c25.vignetteAmount && c25.vignetteAmount > c35.vignetteAmount)
    }
}
