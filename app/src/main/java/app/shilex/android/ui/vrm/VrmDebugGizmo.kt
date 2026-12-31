package app.shilex.android.ui.vrm

import com.google.android.filament.Box
import com.google.android.filament.Engine
import com.google.android.filament.EntityManager
import com.google.android.filament.IndexBuffer
import com.google.android.filament.Material
import com.google.android.filament.MaterialInstance
import com.google.android.filament.RenderableManager
import com.google.android.filament.Scene
import com.google.android.filament.VertexBuffer
import com.google.android.filament.gltfio.MaterialProvider
import com.google.android.filament.gltfio.UbershaderProvider
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Developer-only 3D Filament diagnostic overlay rendering:
 * 1. Cyan wireframe bounding-box outline matching Mina's computed [VrmModelBounds].
 * 2. World-origin RGB X/Y/Z axis gizmo (`+X` red, `+Y` green, `+Z` blue) so camera framing,
 *    coordinate orientation, and SwapChain output can be verified independently of VRM materials.
 */
internal class VrmDebugGizmo private constructor(
    private val items: List<LineRenderable>,
) {
    private data class LineRenderable(
        val entity: Int,
        val vertexBuffer: VertexBuffer,
        val indexBuffer: IndexBuffer,
        val materialInstance: MaterialInstance,
    )

    private var attachedToScene = false

    fun setVisible(scene: Scene, visible: Boolean) {
        if (visible && !attachedToScene) {
            items.forEach { scene.addEntity(it.entity) }
            attachedToScene = true
        } else if (!visible && attachedToScene) {
            items.forEach { scene.removeEntity(it.entity) }
            attachedToScene = false
        }
    }

    fun destroy(engine: Engine, scene: Scene) {
        setVisible(scene, false)
        val em = EntityManager.get()
        items.forEach { item ->
            runCatching { engine.destroyEntity(item.entity) }
            runCatching { em.destroy(item.entity) }
            runCatching { engine.destroyVertexBuffer(item.vertexBuffer) }
            runCatching { engine.destroyIndexBuffer(item.indexBuffer) }
            runCatching { engine.destroyMaterialInstance(item.materialInstance) }
        }
    }

    companion object {
        fun createOrNull(
            engine: Engine,
            materialProvider: UbershaderProvider,
            bounds: VrmModelBounds,
        ): VrmDebugGizmo? = runCatching {
            val created = mutableListOf<LineRenderable>()

            // 1. Cyan wireframe AABB around the loaded model bounds (12 edges = 24 indices).
            val min = bounds.min
            val max = bounds.max
            val boxVerts = floatArrayOf(
                min.x, min.y, min.z, // 0
                max.x, min.y, min.z, // 1
                max.x, min.y, max.z, // 2
                min.x, min.y, max.z, // 3
                min.x, max.y, min.z, // 4
                max.x, max.y, min.z, // 5
                max.x, max.y, max.z, // 6
                min.x, max.y, max.z, // 7
            )
            val boxIndices = shortArrayOf(
                0, 1, 1, 2, 2, 3, 3, 0, // bottom
                4, 5, 5, 6, 6, 7, 7, 4, // top
                0, 4, 1, 5, 2, 6, 3, 7, // verticals
            )
            created += buildLineEntity(
                engine = engine,
                materialProvider = materialProvider,
                name = "diag_bbox",
                positions = boxVerts,
                indices = boxIndices,
                bounds = bounds,
                r = 0.08f,
                g = 0.92f,
                b = 0.98f,
            )

            // 2. World origin RGB X/Y/Z axis gizmo (+0.70m each).
            val axisLen = 0.70f
            val axisBounds = VrmModelBounds(
                min = Vec3(-0.05f, -0.05f, -0.05f),
                max = Vec3(axisLen, axisLen, axisLen),
            )
            created += buildLineEntity(
                engine = engine,
                materialProvider = materialProvider,
                name = "diag_axis_x",
                positions = floatArrayOf(0f, 0.02f, 0f, axisLen, 0.02f, 0f),
                indices = shortArrayOf(0, 1),
                bounds = axisBounds,
                r = 1.0f,
                g = 0.18f,
                b = 0.18f,
            )
            created += buildLineEntity(
                engine = engine,
                materialProvider = materialProvider,
                name = "diag_axis_y",
                positions = floatArrayOf(0f, 0f, 0f, 0f, axisLen, 0f),
                indices = shortArrayOf(0, 1),
                bounds = axisBounds,
                r = 0.20f,
                g = 0.96f,
                b = 0.35f,
            )
            created += buildLineEntity(
                engine = engine,
                materialProvider = materialProvider,
                name = "diag_axis_z",
                positions = floatArrayOf(0f, 0.02f, 0f, 0f, 0.02f, axisLen),
                indices = shortArrayOf(0, 1),
                bounds = axisBounds,
                r = 0.22f,
                g = 0.56f,
                b = 1.0f,
            )

            VrmDebugGizmo(created)
        }.onFailure { err ->
            VrmDiagnosticLog.warn("Diagnostic gizmo creation skipped: ${err.message}")
        }.getOrNull()

        private fun buildLineEntity(
            engine: Engine,
            materialProvider: UbershaderProvider,
            name: String,
            positions: FloatArray,
            indices: ShortArray,
            bounds: VrmModelBounds,
            r: Float,
            g: Float,
            b: Float,
        ): LineRenderable {
            val vertexCount = positions.size / 3
            val key = MaterialProvider.MaterialKey().apply {
                unlit = true
                doubleSided = true
                alphaMode = 0
                hasVertexColors = false
            }
            val matInstance = requireNotNull(
                materialProvider.createMaterialInstance(key, IntArray(8), name, ""),
            ) { "UbershaderProvider returned null MaterialInstance for $name" }
            val mat = matInstance.material
            if (mat.hasParameter("baseColorFactor")) {
                matInstance.setParameter("baseColorFactor", r, g, b, 1.0f)
            }
            matInstance.setCullingMode(Material.CullingMode.NONE)

            val required = mat.requiredAttributes
            val extraAttrs = mutableListOf<VertexBuffer.VertexAttribute>()
            if (VertexBuffer.VertexAttribute.TANGENTS in required) extraAttrs += VertexBuffer.VertexAttribute.TANGENTS
            if (VertexBuffer.VertexAttribute.UV0 in required) extraAttrs += VertexBuffer.VertexAttribute.UV0
            if (VertexBuffer.VertexAttribute.COLOR in required) extraAttrs += VertexBuffer.VertexAttribute.COLOR

            val vbBuilder = VertexBuffer.Builder()
                .vertexCount(vertexCount)
                .bufferCount(1 + extraAttrs.size)
                .attribute(
                    VertexBuffer.VertexAttribute.POSITION,
                    0,
                    VertexBuffer.AttributeType.FLOAT3,
                    0,
                    12,
                )
            extraAttrs.forEachIndexed { idx, attr ->
                val attrType = when (attr) {
                    VertexBuffer.VertexAttribute.UV0 -> VertexBuffer.AttributeType.FLOAT2
                    else -> VertexBuffer.AttributeType.FLOAT4
                }
                val stride = if (attrType == VertexBuffer.AttributeType.FLOAT2) 8 else 16
                vbBuilder.attribute(attr, idx + 1, attrType, 0, stride)
            }
            val vb = vbBuilder.build(engine)

            val posBuf = ByteBuffer.allocateDirect(positions.size * 4)
                .order(ByteOrder.nativeOrder())
                .asFloatBuffer()
                .apply {
                    put(positions)
                    rewind()
                }
            vb.setBufferAt(engine, 0, posBuf)

            extraAttrs.forEachIndexed { idx, attr ->
                val comps = if (attr == VertexBuffer.VertexAttribute.UV0) 2 else 4
                val dummy = FloatArray(vertexCount * comps) { i ->
                    if (comps == 4 && i % 4 == 3) 1.0f else 0.0f
                }
                val buf = ByteBuffer.allocateDirect(dummy.size * 4)
                    .order(ByteOrder.nativeOrder())
                    .asFloatBuffer()
                    .apply {
                        put(dummy)
                        rewind()
                    }
                vb.setBufferAt(engine, idx + 1, buf)
            }

            val ib = IndexBuffer.Builder()
                .indexCount(indices.size)
                .bufferType(IndexBuffer.Builder.IndexType.USHORT)
                .build(engine)
            val idxBuf = ByteBuffer.allocateDirect(indices.size * 2)
                .order(ByteOrder.nativeOrder())
                .asShortBuffer()
                .apply {
                    put(indices)
                    rewind()
                }
            ib.setBuffer(engine, idxBuf)

            val entity = EntityManager.get().create()
            val c = bounds.center
            val s = bounds.size
            RenderableManager.Builder(1)
                .boundingBox(Box(c.x, c.y, c.z, s.x * 0.5f + 0.2f, s.y * 0.5f + 0.2f, s.z * 0.5f + 0.2f))
                .geometry(0, RenderableManager.PrimitiveType.LINES, vb, ib, 0, indices.size)
                .material(0, matInstance)
                .culling(false)
                .castShadows(false)
                .receiveShadows(false)
                .layerMask(0xFF, 0x01)
                .build(engine, entity)

            return LineRenderable(entity, vb, ib, matInstance)
        }
    }
}
