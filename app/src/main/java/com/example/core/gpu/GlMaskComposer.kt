package com.example.core.gpu

import android.opengl.GLES30
import com.example.core.imaging.MaskComponent
import com.example.core.imaging.MaskEngine
import com.example.core.imaging.NodeMaskStack
import com.example.core.imaging.SubjectMaskTarget
import java.nio.FloatBuffer
import kotlin.math.PI

/**
 * Shared GPU multi-component mask stack composer used by both [PixelEdgeGlRenderer] (preview)
 * and [OffscreenTileRenderer] (50MP tiled export), guaranteeing 1:1 identical mask compositing,
 * feathering, boolean combination, and zero tile seams.
 */
internal class GlMaskComposer(
    maxCachedMaskFbos: Int = 6,
    maxMemoryBytes: Long = 48L * 1024L * 1024L,
    maxMaskEntries: Int = 6,
    private var maxTextureEdgePx: Int = 512
) {
    private val maskFboPool = GlFramebufferPool(
        maxCapacity = maxCachedMaskFbos.coerceAtLeast(5),
        maxMemoryBytes = maxMemoryBytes.coerceAtLeast(4L * 1024L * 1024L)
    )
    private val brushTextureCache = GlMaskTextureCache(maxEntries = maxMaskEntries.coerceAtLeast(1))

    fun updateBudgets(
        maxFbos: Int,
        maxMemoryBytes: Long,
        maxMaskEntries: Int,
        maxTextureEdgePx: Int
    ) {
        maskFboPool.updateBudgets(maxFbos.coerceAtLeast(5), maxMemoryBytes)
        brushTextureCache.updateMaxEntries(maxMaskEntries.coerceAtLeast(1))
        this.maxTextureEdgePx = maxTextureEdgePx.coerceIn(128, 1024)
    }

    fun trimCaches(critical: Boolean) {
        if (critical) {
            releaseAll()
        } else {
            maskFboPool.trimToMemoryBudget(targetMaxEntries = 2, targetMaxBytes = 16L * 1024L * 1024L)
            brushTextureCache.trimToMaxEntries(targetMax = 2, clearScratch = true)
        }
    }

    fun fallbackWhiteTextureId(): Int = brushTextureCache.getFallbackWhiteTextureId()

    fun isTargetValid(target: GlFramebufferTarget): Boolean =
        target.textureId != 0 &&
            target.fboId != 0 &&
            maskFboPool.containsTarget(target)

    /**
     * Resolves the effective mask for a node on a common layer:
     * - If neither mask is active, returns `null`.
     * - If only one mask is active, returns its cached composed target (0 extra passes).
     * - If both are active, intersects them (`layerMask * nodeMask`) in one cached GPU pass.
     */
    fun composeEffectiveMask(
        program: GlShaderProgram,
        quadBuffer: FloatBuffer,
        nodeMask: MaskGpuPayload,
        layerMask: MaskGpuPayload?,
        sceneInputTextureId: Int,
        targetWidth: Int,
        targetHeight: Int,
        fullImageAspect: Float,
        preferHalfFloat: Boolean,
        uvLeft: Float = 0f,
        uvTop: Float = 0f,
        uvWidth: Float = 1f,
        uvHeight: Float = 1f
    ): GlFramebufferTarget? {
        val nodeStack = nodeMask.maskStack
        val layerStack = layerMask?.maskStack
        val hasNode = nodeMask.hasMaskStack && nodeStack != null
        val hasLayer = layerMask != null && layerMask.hasMaskStack && layerStack != null
        if (!hasNode && !hasLayer) return null

        val w = targetWidth.coerceAtLeast(1)
        val h = targetHeight.coerceAtLeast(1)
        val layerKey = if (layerStack != null && layerMask.hasMaskStack) {
            buildMaskFinalKey(layerMask.maskStackFingerprint, w, h, sceneInputTextureId, layerStack, uvLeft, uvTop, uvWidth, uvHeight)
        } else {
            ""
        }
        val nodeKey = if (nodeStack != null && nodeMask.hasMaskStack) {
            buildMaskFinalKey(nodeMask.maskStackFingerprint, w, h, sceneInputTextureId, nodeStack, uvLeft, uvTop, uvWidth, uvHeight)
        } else {
            ""
        }

        val layerTarget = if (layerStack != null && layerMask.hasMaskStack) {
            composeMask(
                program = program,
                quadBuffer = quadBuffer,
                stack = layerStack,
                stackFingerprint = layerMask.maskStackFingerprint,
                sceneInputTextureId = sceneInputTextureId,
                targetWidth = targetWidth,
                targetHeight = targetHeight,
                fullImageAspect = fullImageAspect,
                preferHalfFloat = preferHalfFloat,
                uvLeft = uvLeft,
                uvTop = uvTop,
                uvWidth = uvWidth,
                uvHeight = uvHeight
            )
        } else {
            null
        }
        val nodeTarget = if (nodeStack != null && nodeMask.hasMaskStack) {
            composeMask(
                program = program,
                quadBuffer = quadBuffer,
                stack = nodeStack,
                stackFingerprint = nodeMask.maskStackFingerprint,
                sceneInputTextureId = sceneInputTextureId,
                targetWidth = targetWidth,
                targetHeight = targetHeight,
                fullImageAspect = fullImageAspect,
                preferHalfFloat = preferHalfFloat,
                uvLeft = uvLeft,
                uvTop = uvTop,
                uvWidth = uvWidth,
                uvHeight = uvHeight,
                extraProtectedKeys = if (layerKey.isNotEmpty()) setOf(layerKey) else emptySet()
            )
        } else {
            null
        }

        if (layerTarget == null) return nodeTarget
        if (nodeTarget == null) return layerTarget

        val usesScene = listOfNotNull(layerMask?.maskStack, nodeMask.maskStack).any { st ->
            st.refinement.sanitized().needsSceneRefinePass() || st.components.any {
                it.isEnabled && (it is MaskComponent.LuminanceRange || it is MaskComponent.ColorRange)
            }
        }
        val effKey = buildString {
            append("mask_eff_")
            append(layerMask?.maskStackFingerprint ?: 0L)
            append('_')
            append(nodeMask.maskStackFingerprint)
            append('_')
            append(w)
            append('x')
            append(h)
            if (usesScene) {
                append("_s")
                append(sceneInputTextureId)
            }
            if (uvLeft != 0f || uvTop != 0f || uvWidth != 1f || uvHeight != 1f) {
                append("_t")
                append(uvLeft.toBits())
                append('_')
                append(uvTop.toBits())
                append('_')
                append(uvWidth.toBits())
                append('_')
                append(uvHeight.toBits())
            }
        }
        if (!usesScene) {
            maskFboPool.peekValid(effKey, w, h)?.let { return it }
        }

        // Compose layerTarget (uPrevMaskTex) INTERSECT nodeTarget (uBrushMaskTex)
        val outFbo = maskFboPool.acquireOrCreate(
            key = effKey,
            width = w,
            height = h,
            preferHalfFloat16Bit = preferHalfFloat,
            preferredPrecision = RenderTargetPrecision.R8_MASK,
            protectedKeys = setOf(KEY_SCRATCH_A, KEY_SCRATCH_B, effKey, layerKey, nodeKey)
        ) ?: return nodeTarget

        val whiteTex = brushTextureCache.getFallbackWhiteTextureId()
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, outFbo.fboId)
        GLES30.glViewport(0, 0, outFbo.width, outFbo.height)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)

        program.use()
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, layerTarget.textureId)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, nodeTarget.textureId)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE2)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, whiteTex)

        program.setInt("uPrevMaskTex", 0)
        program.setInt("uBrushMaskTex", 1)
        program.setInt("uSceneInputTex", 2)
        program.setVec4("uTileUvWindow", uvLeft, uvTop, uvWidth, uvHeight)
        program.setVec2("uTexelSize", 1f / outFbo.width.coerceAtLeast(1), 1f / outFbo.height.coerceAtLeast(1))
        program.setInt("uCompType", StudioMaskShaders.COMP_TYPE_BRUSH)
        program.setInt("uCombineMode", com.example.core.imaging.MaskCombineMode.INTERSECT.shaderId)
        program.setVec4("uCompParams0", 0f, 0f, 0f, 0f)
        program.setVec4("uCompParams1", 0f, 0f, fullImageAspect, 0f)
        program.setVec4("uCompMeta", 1f, 0f, 0f, 0f)
        drawQuad(quadBuffer)
        unbindSamplers()
        return outFbo
    }

    /**
     * Composes [stack] into a cached [GlFramebufferTarget] at `(targetWidth, targetHeight)`.
     * Returns `null` if [stack] has no active components or FBO allocation fails.
     */
    fun composeMask(
        program: GlShaderProgram,
        quadBuffer: FloatBuffer,
        stack: NodeMaskStack,
        stackFingerprint: Long,
        sceneInputTextureId: Int,
        targetWidth: Int,
        targetHeight: Int,
        fullImageAspect: Float,
        preferHalfFloat: Boolean,
        uvLeft: Float = 0f,
        uvTop: Float = 0f,
        uvWidth: Float = 1f,
        uvHeight: Float = 1f,
        extraProtectedKeys: Set<String> = emptySet()
    ): GlFramebufferTarget? {
        if (!stack.hasActiveMask) return null
        val w = targetWidth.coerceAtLeast(1)
        val h = targetHeight.coerceAtLeast(1)

        val ref = stack.refinement.sanitized()
        val usesSceneInput = ref.needsSceneRefinePass() || stack.components.any {
            it.isEnabled && (it is MaskComponent.LuminanceRange || it is MaskComponent.ColorRange)
        }
        val finalKey = buildMaskFinalKey(
            stackFingerprint = stackFingerprint,
            w = w,
            h = h,
            sceneInputTextureId = sceneInputTextureId,
            stack = stack,
            uvLeft = uvLeft,
            uvTop = uvTop,
            uvWidth = uvWidth,
            uvHeight = uvHeight
        )

        if (!usesSceneInput) {
            maskFboPool.peekValid(finalKey, w, h)?.let { return it }
        }

        val activeComps = stack.components.filter { comp ->
            comp.isEnabled && comp.opacity > 0.001f &&
                (comp !is MaskComponent.BrushLayer || comp.strokes.isNotEmpty()) &&
                (comp !is MaskComponent.Lasso || comp.points.size >= com.example.core.imaging.SelectionMaskEngine.MIN_LASSO_POINTS) &&
                (comp !is MaskComponent.MagicWand || comp.alphaB64.isNotBlank())
        }
        if (activeComps.isEmpty()) return null

        val scratchProtected = extraProtectedKeys + setOf(KEY_SCRATCH_A, KEY_SCRATCH_B)
        val pingA = maskFboPool.acquireOrCreate(
            key = KEY_SCRATCH_A,
            width = w,
            height = h,
            preferHalfFloat16Bit = preferHalfFloat,
            preferredPrecision = RenderTargetPrecision.R8_MASK,
            protectedKeys = scratchProtected
        ) ?: return null
        val pingB = maskFboPool.acquireOrCreate(
            key = KEY_SCRATCH_B,
            width = w,
            height = h,
            preferHalfFloat16Bit = preferHalfFloat,
            preferredPrecision = RenderTargetPrecision.R8_MASK,
            protectedKeys = scratchProtected
        ) ?: return null

        val whiteTex = brushTextureCache.getFallbackWhiteTextureId()
        var readFbo = pingA
        var writeFbo = pingB
        var isFirst = true

        for (comp in activeComps) {
            val isTile = uvWidth < 0.999f || uvHeight < 0.999f
            val cappedEdge = maxTextureEdgePx.coerceIn(128, 512)
            val brushTexId = when (comp) {
                is MaskComponent.BrushLayer -> {
                    val (bw, bh) = if (isTile) {
                        w.coerceAtMost(cappedEdge) to h.coerceAtMost(cappedEdge)
                    } else {
                        MaskEngine.computeBrushTextureSize(
                            fullImageAspect,
                            minOf(MaskEngine.DEFAULT_BRUSH_TEX_LONG_EDGE, cappedEdge)
                        )
                    }
                    brushTextureCache.acquireBrushTexture(
                        strokes = comp.strokes,
                        width = bw,
                        height = bh,
                        fullImageAspect = fullImageAspect,
                        preferHalfFloat = preferHalfFloat,
                        uvLeft = uvLeft,
                        uvTop = uvTop,
                        uvWidth = uvWidth,
                        uvHeight = uvHeight
                    )
                }
                is MaskComponent.SubjectSegmentation -> {
                    val (sw, sh) = if (isTile) {
                        w.coerceIn(64, cappedEdge) to h.coerceIn(64, cappedEdge)
                    } else {
                        MaskEngine.computeBrushTextureSize(fullImageAspect, cappedEdge)
                    }
                    brushTextureCache.acquireSubjectMaskTexture(
                        component = comp,
                        width = sw,
                        height = sh,
                        preferHalfFloat = preferHalfFloat,
                        uvLeft = uvLeft,
                        uvTop = uvTop,
                        uvWidth = uvWidth,
                        uvHeight = uvHeight
                    )
                }
                is MaskComponent.Lasso -> {
                    val (lw, lh) = if (isTile) {
                        w.coerceAtMost(cappedEdge) to h.coerceAtMost(cappedEdge)
                    } else {
                        MaskEngine.computeBrushTextureSize(fullImageAspect, cappedEdge)
                    }
                    brushTextureCache.acquireLassoMaskTexture(
                        component = comp,
                        width = lw,
                        height = lh,
                        fullImageAspect = fullImageAspect,
                        preferHalfFloat = preferHalfFloat,
                        uvLeft = uvLeft,
                        uvTop = uvTop,
                        uvWidth = uvWidth,
                        uvHeight = uvHeight
                    )
                }
                is MaskComponent.Shape -> {
                    val (sw, sh) = if (isTile) {
                        w.coerceAtMost(cappedEdge) to h.coerceAtMost(cappedEdge)
                    } else {
                        MaskEngine.computeBrushTextureSize(fullImageAspect, cappedEdge)
                    }
                    brushTextureCache.acquireShapeMaskTexture(
                        component = comp,
                        width = sw,
                        height = sh,
                        fullImageAspect = fullImageAspect,
                        preferHalfFloat = preferHalfFloat,
                        uvLeft = uvLeft,
                        uvTop = uvTop,
                        uvWidth = uvWidth,
                        uvHeight = uvHeight
                    )
                }
                is MaskComponent.MagicWand -> {
                    val (ww, wh) = if (isTile) {
                        w.coerceIn(64, cappedEdge) to h.coerceIn(64, cappedEdge)
                    } else {
                        MaskEngine.computeBrushTextureSize(fullImageAspect, cappedEdge)
                    }
                    brushTextureCache.acquireMagicWandMaskTexture(
                        component = comp,
                        width = ww,
                        height = wh,
                        preferHalfFloat = preferHalfFloat,
                        uvLeft = uvLeft,
                        uvTop = uvTop,
                        uvWidth = uvWidth,
                        uvHeight = uvHeight
                    )
                }
                else -> whiteTex
            }

            runMaskPass(
                program = program,
                quadBuffer = quadBuffer,
                prevTextureId = if (isFirst) whiteTex else readFbo.textureId,
                brushTextureId = brushTexId,
                sceneTextureId = if (sceneInputTextureId != 0) sceneInputTextureId else whiteTex,
                target = writeFbo,
                uvLeft = uvLeft,
                uvTop = uvTop,
                uvWidth = uvWidth,
                uvHeight = uvHeight,
                fullImageAspect = fullImageAspect,
                component = comp,
                isFirst = isFirst
            )

            val tmp = readFbo
            readFbo = writeFbo
            writeFbo = tmp
            isFirst = false
        }

        if (ref.needsSceneRefinePass()) {
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, writeFbo.fboId)
            GLES30.glViewport(0, 0, writeFbo.width, writeFbo.height)
            GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)

            program.use()
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, readFbo.textureId)
            GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, whiteTex)
            GLES30.glActiveTexture(GLES30.GL_TEXTURE2)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, if (sceneInputTextureId != 0) sceneInputTextureId else whiteTex)

            program.setInt("uPrevMaskTex", 0)
            program.setInt("uBrushMaskTex", 1)
            program.setInt("uSceneInputTex", 2)
            program.setVec4("uTileUvWindow", uvLeft, uvTop, uvWidth, uvHeight)
            program.setVec2("uTexelSize", 1f / writeFbo.width.coerceAtLeast(1), 1f / writeFbo.height.coerceAtLeast(1))
            program.setInt("uCompType", StudioMaskShaders.COMP_TYPE_REFINE)
            program.setInt("uCombineMode", 0)
            program.setVec4("uCompParams0", ref.edgeSnap, ref.featherRadius, ref.shiftEdge, ref.density)
            program.setVec4("uCompParams1", 0f, 0f, fullImageAspect, 0f)
            program.setVec4("uCompMeta", 1f, 0f, 0f, 0f)
            drawQuad(quadBuffer)
            unbindSamplers()

            val tmp = readFbo
            readFbo = writeFbo
            writeFbo = tmp
        }

        // Finalize pass: apply global invert, mask density, and global opacity into cached finalKey FBO
        val finalTarget = maskFboPool.acquireOrCreate(
            key = finalKey,
            width = w,
            height = h,
            preferHalfFloat16Bit = preferHalfFloat,
            preferredPrecision = RenderTargetPrecision.R8_MASK,
            protectedKeys = extraProtectedKeys + setOf(KEY_SCRATCH_A, KEY_SCRATCH_B, finalKey)
        ) ?: return readFbo

        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, finalTarget.fboId)
        GLES30.glViewport(0, 0, finalTarget.width, finalTarget.height)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)

        program.use()
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, readFbo.textureId)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, whiteTex)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE2)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, whiteTex)

        program.setInt("uPrevMaskTex", 0)
        program.setInt("uBrushMaskTex", 1)
        program.setInt("uSceneInputTex", 2)
        program.setVec4("uTileUvWindow", uvLeft, uvTop, uvWidth, uvHeight)
        program.setVec2("uTexelSize", 1f / finalTarget.width.coerceAtLeast(1), 1f / finalTarget.height.coerceAtLeast(1))
        program.setInt("uCompType", StudioMaskShaders.COMP_TYPE_FINALIZE)
        program.setInt("uCombineMode", 0)
        program.setVec4(
            "uCompParams0",
            if (stack.inverted) 1f else 0f,
            stack.clampedOpacity,
            ref.density,
            0f
        )
        program.setVec4("uCompParams1", 0f, 0f, fullImageAspect, 0f)
        program.setVec4("uCompMeta", 1f, 0f, 0f, 0f)
        drawQuad(quadBuffer)

        unbindSamplers()
        return finalTarget
    }

    /**
     * Forgets all cached mask FBOs and textures after EGL context loss without calling `glDelete*`.
     */
    fun invalidateAll() {
        maskFboPool.invalidateAll()
        brushTextureCache.invalidateAll()
    }

    fun releaseAll() {
        maskFboPool.releaseAll()
        brushTextureCache.releaseAll()
    }

    private fun runMaskPass(
        program: GlShaderProgram,
        quadBuffer: FloatBuffer,
        prevTextureId: Int,
        brushTextureId: Int,
        sceneTextureId: Int,
        target: GlFramebufferTarget,
        uvLeft: Float,
        uvTop: Float,
        uvWidth: Float,
        uvHeight: Float,
        fullImageAspect: Float,
        component: MaskComponent,
        isFirst: Boolean
    ) {
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, target.fboId)
        GLES30.glViewport(0, 0, target.width, target.height)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)

        program.use()
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, prevTextureId)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, brushTextureId)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE2)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, sceneTextureId)

        program.setInt("uPrevMaskTex", 0)
        program.setInt("uBrushMaskTex", 1)
        program.setInt("uSceneInputTex", 2)
        program.setVec4("uTileUvWindow", uvLeft, uvTop, uvWidth, uvHeight)
        program.setVec2("uTexelSize", 1f / target.width.coerceAtLeast(1), 1f / target.height.coerceAtLeast(1))
        program.setInt("uCombineMode", component.combineMode.shaderId)
        program.setVec4("uCompMeta", component.opacity.coerceIn(0f, 1f), if (isFirst) 1f else 0f, 0f, 0f)
        val invFloat = if (component.inverted) 1f else 0f

        when (component) {
            is MaskComponent.RadialGradient -> {
                val c = component.sanitized()
                program.setInt("uCompType", StudioMaskShaders.COMP_TYPE_RADIAL)
                program.setVec4("uCompParams0", c.centerX, c.centerY, c.radiusX, c.radiusY)
                program.setVec4(
                    "uCompParams1",
                    c.rotationDeg * (PI.toFloat() / 180f),
                    c.feather,
                    fullImageAspect,
                    invFloat
                )
            }
            is MaskComponent.LinearGradient -> {
                val c = component.sanitized()
                program.setInt("uCompType", StudioMaskShaders.COMP_TYPE_LINEAR)
                program.setVec4("uCompParams0", c.startX, c.startY, c.endX, c.endY)
                program.setVec4("uCompParams1", 0f, c.feather, fullImageAspect, invFloat)
            }
            is MaskComponent.BrushLayer -> {
                program.setInt("uCompType", StudioMaskShaders.COMP_TYPE_BRUSH)
                program.setVec4("uCompParams0", 0f, 0f, 0f, 0f)
                program.setVec4("uCompParams1", 0f, 0f, fullImageAspect, invFloat)
            }
            is MaskComponent.LuminanceRange -> {
                val c = component.sanitized()
                program.setInt("uCompType", StudioMaskShaders.COMP_TYPE_LUMA)
                program.setVec4("uCompParams0", c.minLuminance, c.maxLuminance, c.lowFeather, c.highFeather)
                program.setVec4("uCompParams1", 0f, c.feather, fullImageAspect, invFloat)
            }
            is MaskComponent.ColorRange -> {
                val c = component.sanitized()
                program.setInt("uCompType", StudioMaskShaders.COMP_TYPE_COLOR_RANGE)
                program.setVec4("uCompParams0", c.targetR, c.targetG, c.targetB, c.colorTolerance)
                program.setVec4("uCompParams1", c.smoothness, c.lumaWeight, fullImageAspect, invFloat)
            }
            is MaskComponent.SubjectSegmentation -> {
                val effInvert = if ((component.target == SubjectMaskTarget.BACKGROUND) xor component.inverted) 1f else 0f
                program.setInt("uCompType", StudioMaskShaders.COMP_TYPE_BRUSH)
                program.setVec4("uCompParams0", 0f, 0f, 0f, 0f)
                program.setVec4("uCompParams1", 0f, 0f, fullImageAspect, effInvert)
            }
            is MaskComponent.Lasso, is MaskComponent.Shape, is MaskComponent.MagicWand -> {
                program.setInt("uCompType", StudioMaskShaders.COMP_TYPE_BRUSH)
                program.setVec4("uCompParams0", 0f, 0f, 0f, 0f)
                program.setVec4("uCompParams1", 0f, 0f, fullImageAspect, invFloat)
            }
        }

        drawQuad(quadBuffer)
        unbindSamplers()
    }

    private fun drawQuad(buffer: FloatBuffer) {
        val stride = 16
        buffer.position(0)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, stride, buffer)
        buffer.position(2)
        GLES30.glEnableVertexAttribArray(1)
        GLES30.glVertexAttribPointer(1, 2, GLES30.GL_FLOAT, false, stride, buffer)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
        GLES30.glDisableVertexAttribArray(0)
        GLES30.glDisableVertexAttribArray(1)
    }

    private fun unbindSamplers() {
        GLES30.glActiveTexture(GLES30.GL_TEXTURE2)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
    }

    private fun buildMaskFinalKey(
        stackFingerprint: Long,
        w: Int,
        h: Int,
        sceneInputTextureId: Int,
        stack: NodeMaskStack,
        uvLeft: Float,
        uvTop: Float,
        uvWidth: Float,
        uvHeight: Float
    ): String {
        val usesSceneInput = stack.refinement.sanitized().needsSceneRefinePass() || stack.components.any {
            it.isEnabled && (it is MaskComponent.LuminanceRange || it is MaskComponent.ColorRange)
        }
        return buildString {
            append("mask_final_")
            append(stackFingerprint)
            append('_')
            append(w)
            append('x')
            append(h)
            if (usesSceneInput) {
                append("_s")
                append(sceneInputTextureId)
            }
            if (uvLeft != 0f || uvTop != 0f || uvWidth != 1f || uvHeight != 1f) {
                append("_t")
                append(uvLeft.toBits())
                append('_')
                append(uvTop.toBits())
                append('_')
                append(uvWidth.toBits())
                append('_')
                append(uvHeight.toBits())
            }
        }
    }

    private companion object {
        const val KEY_SCRATCH_A = "__mask_scratch_a"
        const val KEY_SCRATCH_B = "__mask_scratch_b"
    }
}
