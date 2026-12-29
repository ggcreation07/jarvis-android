package app.shilex.android.ui.avatar3d

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Pure JVM-testable indexed triangle mesh data with interleaved vertex attributes:
 * `[px, py, pz, nx, ny, nz, u, v]` (8 floats per vertex).
 */
internal class MeshData(
    val vertices: FloatArray,
    val indices: ShortArray,
) {
    val vertexCount: Int get() = vertices.size / 8
    val triangleCount: Int get() = indices.size / 3
}

/** Mutable builder merging smooth sculpted 3D parts into a single clean draw-call buffer per bone. */
internal class MeshBuilder {
    private val verts = ArrayList<Float>(1024)
    private val idx = ArrayList<Short>(1536)

    fun addVertex(x: Float, y: Float, z: Float, nx: Float, ny: Float, nz: Float, u: Float = 0f, v: Float = 0f): Short {
        val len = sqrt(nx * nx + ny * ny + nz * nz)
        val inx = if (len > 1e-6f) nx / len else 0f
        val iny = if (len > 1e-6f) ny / len else 1f
        val inz = if (len > 1e-6f) nz / len else 0f
        val id = (verts.size / 8).toShort()
        verts.add(x); verts.add(y); verts.add(z)
        verts.add(inx); verts.add(iny); verts.add(inz)
        verts.add(u); verts.add(v)
        return id
    }

    fun addTri(a: Short, b: Short, c: Short) {
        idx.add(a); idx.add(b); idx.add(c)
    }

    fun addQuad(a: Short, b: Short, c: Short, d: Short) {
        idx.add(a); idx.add(b); idx.add(c)
        idx.add(a); idx.add(c); idx.add(d)
    }

    /** Adds a smooth sculpted ellipsoid/dome with optional custom radial/chin shaping. */
    fun addEllipsoid(
        cx: Float,
        cy: Float,
        cz: Float,
        rx: Float,
        ry: Float,
        rz: Float,
        stacks: Int = 14,
        slices: Int = 20,
        shaper: ((nx: Float, ny: Float, nz: Float) -> Vec3)? = null,
        vStart: Float = 0f,
        vEnd: Float = 1f,
    ) {
        val base = verts.size / 8
        val cols = slices + 1
        for (i in 0..stacks) {
            val vT = i.toFloat() / stacks
            val phi = (vStart + (vEnd - vStart) * vT) * PI.toFloat()
            val sp = sin(phi)
            val cp = cos(phi)
            for (j in 0..slices) {
                val uT = j.toFloat() / slices
                val theta = uT * (2f * PI.toFloat())
                val st = sin(theta)
                val ct = cos(theta)
                val nx = sp * st
                val ny = cp
                val nz = sp * ct
                val p = if (shaper != null) shaper(nx, ny, nz) else Vec3(nx * rx, ny * ry, nz * rz)
                addVertex(cx + p.x, cy + p.y, cz + p.z, nx / rx.coerceAtLeast(0.01f), ny / ry.coerceAtLeast(0.01f), nz / rz.coerceAtLeast(0.01f), uT, vT)
            }
        }
        for (i in 0 until stacks) {
            for (j in 0 until slices) {
                val a = (base + i * cols + j).toShort()
                val b = (base + (i + 1) * cols + j).toShort()
                val c = (base + (i + 1) * cols + j + 1).toShort()
                val d = (base + i * cols + j + 1).toShort()
                addQuad(a, b, c, d)
            }
        }
    }

    /**
     * Adds a smooth tapered rigid limb segment aligned along the Y axis from `yTop` to `yBottom`
     * with hemispherical joint caps so bending ANY joint 90°–120° stays seamless (zero gaps/stretching!).
     */
    fun addTaperedCapsuleY(
        yTop: Float,
        yBottom: Float,
        rTop: Float,
        rBottom: Float,
        scaleX: Float = 1f,
        scaleZ: Float = 1f,
        slices: Int = 14,
        capStacks: Int = 5,
        midBulge: Float = 0f,
    ) {
        val len = abs(yTop - yBottom)
        val sign = if (yBottom < yTop) -1f else 1f
        val rings = ArrayList<Pair<Float, Float>>() // (y, radius)

        // Top hemisphere cap.
        for (k in 0..capStacks) {
            val a = (k.toFloat() / capStacks) * (PI.toFloat() * 0.5f)
            rings.add((yTop - sign * rTop * cos(a)) to (rTop * sin(a)).coerceAtLeast(0.001f))
        }
        // Tapered shaft with subtle anatomical curve (calf/forearm/thigh volume).
        val shaftSteps = 4
        for (s in 1 until shaftSteps) {
            val t = s.toFloat() / shaftSteps
            val y = yTop + (yBottom - yTop) * t
            val bulge = sin(t * PI.toFloat()) * midBulge
            val r = (rTop + (rBottom - rTop) * t + bulge).coerceAtLeast(0.004f)
            rings.add(y to r)
        }
        // Bottom hemisphere cap.
        for (k in 0..capStacks) {
            val a = (k.toFloat() / capStacks) * (PI.toFloat() * 0.5f)
            rings.add((yBottom + sign * rBottom * sin(a)) to (rBottom * cos(a)).coerceAtLeast(0.001f))
        }

        val base = verts.size / 8
        val cols = slices + 1
        for ((ri, pair) in rings.withIndex()) {
            val (y, r) = pair
            val vT = ri.toFloat() / (rings.size - 1).coerceAtLeast(1)
            val ny = when {
                ri < capStacks -> -sign * cos((ri.toFloat() / capStacks) * (PI.toFloat() * 0.5f))
                ri > rings.size - 1 - capStacks -> sign * sin(((ri - (rings.size - 1 - capStacks)).toFloat() / capStacks) * (PI.toFloat() * 0.5f))
                else -> (rTop - rBottom) / len.coerceAtLeast(0.01f) * 0.35f
            }
            val horiz = sqrt((1f - ny * ny).coerceAtLeast(0.04f))
            for (j in 0..slices) {
                val uT = j.toFloat() / slices
                val th = uT * (2f * PI.toFloat())
                val st = sin(th)
                val ct = cos(th)
                addVertex(r * st * scaleX, y, r * ct * scaleZ, st * horiz / scaleX, ny, ct * horiz / scaleZ, uT, vT)
            }
        }
        for (i in 0 until rings.size - 1) {
            for (j in 0 until slices) {
                val a = (base + i * cols + j).toShort()
                val b = (base + (i + 1) * cols + j).toShort()
                val c = (base + (i + 1) * cols + j + 1).toShort()
                val d = (base + i * cols + j + 1).toShort()
                addQuad(a, b, c, d)
            }
        }
    }

    /** Adds a smooth curved tapered ribbon/hair lock along a sequence of `(center, radiusX, radiusZ)` spine points. */
    fun addCurvedStrand(
        spine: List<Vec3>,
        radii: List<Pair<Float, Float>>,
        slices: Int = 8,
    ) {
        if (spine.size < 2) return
        val base = verts.size / 8
        val cols = slices + 1
        for (i in spine.indices) {
            val p = spine[i]
            val prev = spine[(i - 1).coerceAtLeast(0)]
            val next = spine[(i + 1).coerceAtMost(spine.lastIndex)]
            val tangent = (next - prev).normalized()
            val ref = if (abs(tangent.z) < 0.9f) Vec3(0f, 0f, 1f) else Vec3(1f, 0f, 0f)
            val side = tangent.cross(ref).normalized()
            val fwd = side.cross(tangent).normalized()
            val (rx, rz) = radii[i]
            val vT = i.toFloat() / (spine.size - 1).coerceAtLeast(1)
            for (j in 0..slices) {
                val uT = j.toFloat() / slices
                val th = uT * (2f * PI.toFloat())
                val st = sin(th)
                val ct = cos(th)
                val n = (side * st + fwd * ct).normalized()
                val pos = p + side * (rx * st) + fwd * (rz * ct)
                addVertex(pos.x, pos.y, pos.z, n.x, n.y, n.z, uT, vT)
            }
        }
        for (i in 0 until spine.size - 1) {
            for (j in 0 until slices) {
                val a = (base + i * cols + j).toShort()
                val b = (base + (i + 1) * cols + j).toShort()
                val c = (base + (i + 1) * cols + j + 1).toShort()
                val d = (base + i * cols + j + 1).toShort()
                addQuad(a, b, c, d)
            }
        }
    }

    /** Adds a rounded sculpted box (for sneakers, collars, belt buckles, cyber backpacks, accessories). */
    fun addBox(
        cx: Float,
        cy: Float,
        cz: Float,
        hx: Float,
        hy: Float,
        hz: Float,
    ) {
        val faces = listOf(
            // Front (+Z)
            Triple(Vec3(0f, 0f, 1f), Vec3(-hx, -hy, hz), Pair(Vec3(hx, -hy, hz), Vec3(hx, hy, hz))) to Vec3(-hx, hy, hz),
            // Back (-Z)
            Triple(Vec3(0f, 0f, -1f), Vec3(hx, -hy, -hz), Pair(Vec3(-hx, -hy, -hz), Vec3(-hx, hy, -hz))) to Vec3(hx, hy, -hz),
            // Right (+X)
            Triple(Vec3(1f, 0f, 0f), Vec3(hx, -hy, hz), Pair(Vec3(hx, -hy, -hz), Vec3(hx, hy, -hz))) to Vec3(hx, hy, hz),
            // Left (-X)
            Triple(Vec3(-1f, 0f, 0f), Vec3(-hx, -hy, -hz), Pair(Vec3(-hx, -hy, hz), Vec3(-hx, hy, hz))) to Vec3(-hx, hy, -hz),
            // Top (+Y)
            Triple(Vec3(0f, 1f, 0f), Vec3(-hx, hy, hz), Pair(Vec3(hx, hy, hz), Vec3(hx, hy, -hz))) to Vec3(-hx, hy, -hz),
            // Bottom (-Y)
            Triple(Vec3(0f, -1f, 0f), Vec3(-hx, -hy, -hz), Pair(Vec3(hx, -hy, -hz), Vec3(hx, -hy, hz))) to Vec3(-hx, -hy, hz),
        )
        faces.forEach { (tri, p3) ->
            val (n, p0, pair) = tri
            val (p1, p2) = pair
            val a = addVertex(cx + p0.x, cy + p0.y, cz + p0.z, n.x, n.y, n.z, 0f, 0f)
            val b = addVertex(cx + p1.x, cy + p1.y, cz + p1.z, n.x, n.y, n.z, 1f, 0f)
            val c = addVertex(cx + p2.x, cy + p2.y, cz + p2.z, n.x, n.y, n.z, 1f, 1f)
            val d = addVertex(cx + p3.x, cy + p3.y, cz + p3.z, n.x, n.y, n.z, 0f, 1f)
            addQuad(a, b, c, d)
        }
    }

    /** Adds a flared 3D pleated skirt/coat-tail ring open below so legs swing freely inside! */
    fun addPleatedSkirt(
        yTop: Float,
        yBottom: Float,
        rTopX: Float,
        rTopZ: Float,
        rBotX: Float,
        rBotZ: Float,
        pleats: Int = 14,
        pleatDepth: Float = 0.016f,
        slices: Int = 48,
        stacks: Int = 8,
    ) {
        val base = verts.size / 8
        val cols = slices + 1
        for (i in 0..stacks) {
            val t = i.toFloat() / stacks
            val flare = t * t * 0.25f + t * 0.75f
            val y = yTop + (yBottom - yTop) * t
            val rx = rTopX + (rBotX - rTopX) * flare
            val rz = rTopZ + (rBotZ - rTopZ) * flare
            for (j in 0..slices) {
                val uT = j.toFloat() / slices
                val th = uT * (2f * PI.toFloat())
                val st = sin(th)
                val ct = cos(th)
                val pleat = sin(th * pleats) * pleatDepth * (0.25f + 0.75f * t)
                val px = (rx + pleat) * st
                val pz = (rz + pleat) * ct
                val slopeY = (rBotX - rTopX) / abs(yTop - yBottom).coerceAtLeast(0.05f) * 0.45f
                addVertex(px, y, pz, st, slopeY, ct, uT, t)
            }
        }
        for (i in 0 until stacks) {
            for (j in 0 until slices) {
                val a = (base + i * cols + j).toShort()
                val b = (base + (i + 1) * cols + j).toShort()
                val c = (base + (i + 1) * cols + j + 1).toShort()
                val d = (base + i * cols + j + 1).toShort()
                addQuad(a, b, c, d)
            }
        }
        // Subtle inner solid lining rim so viewing slightly upward never looks hollow.
        val innerBase = verts.size / 8
        for (j in 0..slices) {
            val uT = j.toFloat() / slices
            val th = uT * (2f * PI.toFloat())
            val st = sin(th)
            val ct = cos(th)
            addVertex(rBotX * 0.96f * st, yBottom, rBotZ * 0.96f * ct, -st, -0.3f, -ct, uT, 1f)
            addVertex(rTopX * 0.88f * st, yTop - 0.02f, rTopZ * 0.88f * ct, -st, -0.3f, -ct, uT, 0f)
        }
        for (j in 0 until slices) {
            val a = (innerBase + j * 2).toShort()
            val b = (innerBase + j * 2 + 1).toShort()
            val c = (innerBase + (j + 1) * 2 + 1).toShort()
            val d = (innerBase + (j + 1) * 2).toShort()
            addQuad(a, b, c, d)
        }
    }

    /** Adds a smooth torus halo/headband/collar ring around the Y axis. */
    fun addTorusY(
        cx: Float,
        cy: Float,
        cz: Float,
        majorR: Float,
        minorR: Float,
        majorSegs: Int = 28,
        minorSegs: Int = 10,
    ) {
        val base = verts.size / 8
        val cols = minorSegs + 1
        for (i in 0..majorSegs) {
            val uT = i.toFloat() / majorSegs
            val phi = uT * (2f * PI.toFloat())
            val cp = cos(phi)
            val sp = sin(phi)
            for (j in 0..minorSegs) {
                val vT = j.toFloat() / minorSegs
                val th = vT * (2f * PI.toFloat())
                val ct = cos(th)
                val st = sin(th)
                val r = majorR + minorR * ct
                addVertex(cx + r * sp, cy + minorR * st, cz + r * cp, sp * ct, st, cp * ct, uT, vT)
            }
        }
        for (i in 0 until majorSegs) {
            for (j in 0 until minorSegs) {
                val a = (base + i * cols + j).toShort()
                val b = (base + (i + 1) * cols + j).toShort()
                val c = (base + (i + 1) * cols + j + 1).toShort()
                val d = (base + i * cols + j + 1).toShort()
                addQuad(a, b, c, d)
            }
        }
    }

    fun build(): MeshData {
        val va = FloatArray(verts.size)
        for (i in verts.indices) va[i] = verts[i]
        val ia = ShortArray(idx.size)
        for (i in idx.indices) ia[i] = idx[i]
        return MeshData(va, ia)
    }
}

/** Collection of all articulated bone-attached 3D meshes for a single character (front, side & back!). */
internal data class Anime3DCharacterMeshes(
    val headSkin: MeshData,
    val hairMain: MeshData,
    val hairBack: MeshData,
    val eyesSclera: MeshData,
    val eyesIrisL: MeshData,
    val eyesIrisR: MeshData,
    val eyesCatch: MeshData,
    val eyelashes: MeshData,
    val eyelidL: MeshData,
    val eyelidR: MeshData,
    val brows: MeshData,
    val mouthCavity: MeshData,
    val mouthLips: MeshData,
    val accessoriesHead: MeshData,
    val torsoPrimary: MeshData,
    val torsoSecondary: MeshData,
    val torsoTrim: MeshData,
    val pelvis: MeshData,
    val skirt: MeshData?,
    val upperArm: MeshData,
    val forearm: MeshData,
    val hand: MeshData,
    val thigh: MeshData,
    val shin: MeshData,
    val shoeBase: MeshData,
    val shoeAccent: MeshData,
    val stageRing: MeshData,
    val floorDisc: MeshData,
)

/**
 * Pure JVM-testable procedural 3D anime character sculptor generating smooth front/side/back
 * articulated models unique to each of the 12 catalog characters.
 */
internal object Anime3DMeshBuilder {
    fun buildCharacter(p: Anime3DProfile): Anime3DCharacterMeshes {
        val hs = p.headScale
        val isF = p.isFemale

        // 1. Sculpted Anime Head (rounded cranium back, cute full cheeks, tapered chin, ears, subtle nose!).
        val head = MeshBuilder().apply {
            addEllipsoid(
                cx = 0f, cy = 0.135f * hs, cz = 0f,
                rx = 0.128f * hs, ry = 0.138f * hs, rz = 0.130f * hs,
                stacks = 20, slices = 26,
                shaper = { nx, ny, nz ->
                    var x = nx * 0.128f * hs
                    var y = ny * 0.138f * hs
                    var z = nz * 0.130f * hs
                    // Taper lower cheeks cleanly into a smooth anime chin.
                    if (ny < 0f) {
                        val chinT = (-ny).coerceIn(0f, 1f)
                        val taper = 1f - chinT.pow(1.45f) * 0.42f
                        x *= taper
                        if (nz > 0f) {
                            z *= 1f - chinT * 0.16f
                            y -= chinT.pow(2.2f) * 0.012f * hs
                        }
                    }
                    // Gentle cute cheekbones.
                    if (nz > 0.1f && ny in -0.35f..0.05f) {
                        x *= 1f + (1f - abs(ny + 0.15f) / 0.2f).coerceIn(0f, 1f) * 0.045f * nz
                    }
                    // Tiny sculpted anime nose ridge right in front center.
                    if (nz > 0.85f && ny in -0.22f..0.05f && abs(nx) < 0.16f) {
                        val noseW = (1f - abs(nx) / 0.16f) * (1f - abs(ny + 0.09f) / 0.14f)
                        z += noseW.coerceIn(0f, 1f) * 0.014f * hs
                    }
                    // Flatten face plane slightly so anime eyes hug nicely without bulging.
                    if (nz > 0.65f && ny in -0.15f..0.32f) {
                        z -= ((nz - 0.65f) / 0.35f) * 0.008f * hs
                    }
                    Vec3(x, y, z)
                },
            )
            // Left & right sculpted ears.
            listOf(-1f, 1f).forEach { s ->
                addEllipsoid(s * 0.128f * hs, 0.118f * hs, -0.012f * hs, 0.016f * hs, 0.028f * hs, 0.018f * hs, 8, 10)
            }
            // Smooth neck column.
            addTaperedCapsuleY(yTop = 0.04f * hs, yBottom = -0.065f, rTop = if (isF) 0.042f else 0.050f, rBottom = if (isF) 0.046f else 0.056f, slices = 14, capStacks = 3)
        }.build()

        // 2. Volumetric 3D Hair Cap (full crown + sides + rear skull!) + layered front bangs + side locks.
        val hairMain = MeshBuilder().apply {
            addEllipsoid(
                cx = 0f, cy = 0.156f * hs, cz = -0.016f * hs,
                rx = 0.144f * hs, ry = 0.146f * hs, rz = 0.148f * hs,
                stacks = 16, slices = 24,
                vStart = 0.0f, vEnd = 0.72f,
                shaper = { nx, ny, nz ->
                    var x = nx * 0.144f * hs
                    var y = ny * 0.146f * hs
                    var z = nz * 0.148f * hs
                    // Keep face window clear right above the eyes while wrapping sides & back fully!
                    if (nz > 0.42f && ny < 0.24f) {
                        val lift = ((nz - 0.42f) / 0.58f) * ((0.24f - ny) / 0.7f).coerceIn(0f, 1f)
                        y += lift * 0.12f * hs
                    }
                    // Gentle layered volume over back of skull.
                    if (nz < -0.2f) {
                        z -= 0.012f * hs * (-nz)
                    }
                    Vec3(x, y, z)
                },
            )
            // Layered curved front bangs framing forehead cleanly above eyes.
            val bangCount = if (isF) 7 else 6
            for (b in 0 until bangCount) {
                val frac = (b.toFloat() / (bangCount - 1)) * 2f - 1f // -1..1
                val bx = frac * 0.095f * hs
                val lenDrop = if (b == bangCount / 2) 0.068f else (0.088f + abs(frac) * 0.025f)
                val spine = listOf(
                    Vec3(bx * 0.85f, 0.258f * hs, 0.060f * hs),
                    Vec3(bx * 0.96f, 0.232f * hs, 0.118f * hs),
                    Vec3(bx * 1.02f, (0.232f - lenDrop * 0.58f) * hs, 0.132f * hs),
                    Vec3(bx * (if (isF) 1.04f else 0.92f), (0.232f - lenDrop) * hs, 0.116f * hs),
                )
                val radii = listOf(0.024f * hs to 0.012f * hs, 0.022f * hs to 0.011f * hs, 0.016f * hs to 0.008f * hs, 0.003f * hs to 0.003f * hs)
                addCurvedStrand(spine, radii, slices = 7)
            }
            // Cheek-framing side locks on left & right.
            if (isF) {
                listOf(-1f, 1f).forEach { s ->
                    val lockLen = if (p.hairStyle == HairStyle3D.SleekBob) 0.20f else 0.27f
                    addCurvedStrand(
                        listOf(
                            Vec3(s * 0.118f * hs, 0.215f * hs, 0.048f * hs),
                            Vec3(s * 0.136f * hs, 0.135f * hs, 0.064f * hs),
                            Vec3(s * 0.128f * hs, (0.215f - lockLen * 0.72f) * hs, 0.062f * hs),
                            Vec3(s * 0.105f * hs, (0.215f - lockLen) * hs, 0.052f * hs),
                        ),
                        listOf(0.022f * hs to 0.018f * hs, 0.020f * hs to 0.016f * hs, 0.015f * hs to 0.012f * hs, 0.004f * hs to 0.004f * hs),
                    )
                }
            } else {
                // Spiky stylized male crown tufts for crisp 360° silhouette.
                for (k in 0..4) {
                    val ang = (k - 2) * 0.52f
                    val sx = sin(ang) * 0.09f * hs
                    val sz = cos(ang) * 0.05f * hs - 0.03f * hs
                    addCurvedStrand(
                        listOf(
                            Vec3(sx * 0.8f, 0.255f * hs, sz),
                            Vec3(sx * 1.1f, 0.305f * hs, sz - 0.018f * hs),
                            Vec3(sx * 1.25f, 0.325f * hs, sz - 0.042f * hs),
                        ),
                        listOf(0.028f * hs to 0.022f * hs, 0.018f * hs to 0.014f * hs, 0.003f * hs to 0.003f * hs),
                    )
                }
            }
        }.build()

        // 3. Dedicated Back Hair Mesh (attached to dynamic swaying back-hair bone so spinning 360° looks GORGEOUS!).
        val hairBack = MeshBuilder().apply {
            when (p.hairStyle) {
                HairStyle3D.LongFlowing -> {
                    for (s in -3..3) {
                        val f = s / 3f
                        val x = f * 0.125f * hs
                        val spread = f * 0.04f
                        addCurvedStrand(
                            listOf(
                                Vec3(x * 0.88f, 0.06f * hs, -0.095f * hs),
                                Vec3(x + spread * 0.4f, -0.10f, -0.135f),
                                Vec3(x + spread * 0.85f, -0.28f, -0.145f - abs(f) * 0.01f),
                                Vec3(x + spread * 1.15f, -0.46f + abs(f) * 0.05f, -0.115f),
                            ),
                            listOf(0.038f to 0.026f, 0.042f to 0.028f, 0.034f to 0.022f, 0.009f to 0.008f),
                        )
                    }
                }
                HairStyle3D.TwinTails -> {
                    // Compact nape + two long expressive curving twintails flanking back-left and back-right!
                    for (s in -1..1) {
                        addCurvedStrand(
                            listOf(Vec3(s * 0.055f, 0.06f * hs, -0.10f), Vec3(s * 0.06f, -0.04f, -0.11f)),
                            listOf(0.035f to 0.024f, 0.024f to 0.016f),
                        )
                    }
                    listOf(-1f, 1f).forEach { side ->
                        addCurvedStrand(
                            listOf(
                                Vec3(side * 0.125f * hs, 0.08f * hs, -0.08f),
                                Vec3(side * 0.195f, -0.02f, -0.115f),
                                Vec3(side * 0.225f, -0.19f, -0.125f),
                                Vec3(side * 0.215f, -0.37f, -0.105f),
                                Vec3(side * 0.175f, -0.48f, -0.08f),
                            ),
                            listOf(0.028f to 0.026f, 0.042f to 0.036f, 0.046f to 0.038f, 0.034f to 0.026f, 0.007f to 0.006f),
                        )
                    }
                }
                HairStyle3D.SleekBob, HairStyle3D.WavyHalfUp -> {
                    val drop = if (p.hairStyle == HairStyle3D.WavyHalfUp) -0.30f else -0.14f
                    for (s in -3..3) {
                        val f = s / 3f
                        val x = f * 0.115f * hs
                        addCurvedStrand(
                            listOf(
                                Vec3(x * 0.90f, 0.07f * hs, -0.095f * hs),
                                Vec3(x * 1.05f, -0.04f, -0.128f),
                                Vec3(x * 0.94f, drop, -0.102f),
                            ),
                            listOf(0.036f to 0.026f, 0.038f to 0.028f, 0.012f to 0.010f),
                        )
                    }
                }
                HairStyle3D.FantasyTail -> {
                    for (s in -2..2) {
                        val f = s / 2f
                        addCurvedStrand(
                            listOf(
                                Vec3(f * 0.09f, 0.06f * hs, -0.095f),
                                Vec3(f * 0.095f, -0.06f, -0.118f),
                                Vec3(f * 0.08f, -0.16f, -0.105f),
                            ),
                            listOf(0.030f to 0.022f, 0.028f to 0.020f, 0.009f to 0.008f),
                        )
                    }
                    // Low sleek fantasy ponytail.
                    addCurvedStrand(
                        listOf(
                            Vec3(0f, 0.02f, -0.12f),
                            Vec3(0f, -0.12f, -0.145f),
                            Vec3(0f, -0.27f, -0.135f),
                            Vec3(0f, -0.38f, -0.115f),
                        ),
                        listOf(0.032f to 0.028f, 0.036f to 0.030f, 0.024f to 0.020f, 0.005f to 0.005f),
                    )
                }
                else -> {
                    // Tapered layered male nape covering back of skull cleanly down to neck!
                    for (s in -2..2) {
                        val f = s / 2f
                        val x = f * 0.095f * hs
                        addCurvedStrand(
                            listOf(
                                Vec3(x * 0.92f, 0.08f * hs, -0.095f * hs),
                                Vec3(x, 0.0f, -0.115f * hs),
                                Vec3(x * 0.85f, -0.075f, -0.090f * hs),
                            ),
                            listOf(0.034f to 0.024f, 0.030f to 0.022f, 0.010f to 0.009f),
                        )
                    }
                }
            }
        }.build()

        // 4. Expressive 3D Anime Eyes (curved sclera + separate L/R iris + catchlights + lashes + 3D blinking eyelids!).
        val eyeX = 0.048f * hs
        val eyeY = 0.138f * hs
        val eyeZ = 0.114f * hs
        val sclera = MeshBuilder().apply {
            listOf(-eyeX, eyeX).forEach { ex ->
                addEllipsoid(ex, eyeY, eyeZ, 0.029f * hs, 0.026f * hs, 0.011f * hs, 10, 14)
            }
        }.build()
        fun buildIris(sideX: Float): MeshData = MeshBuilder().apply {
            addEllipsoid(sideX, eyeY - 0.001f * hs, eyeZ + 0.006f * hs, 0.0185f * hs, 0.0215f * hs, 0.008f * hs, 10, 14)
        }.build()
        val irisL = buildIris(-eyeX)
        val irisR = buildIris(eyeX)
        val catch = MeshBuilder().apply {
            listOf(-eyeX, eyeX).forEach { ex ->
                addEllipsoid(ex - 0.006f * hs, eyeY + 0.009f * hs, eyeZ + 0.013f * hs, 0.0052f * hs, 0.0058f * hs, 0.003f * hs, 6, 8)
                addEllipsoid(ex + 0.007f * hs, eyeY - 0.007f * hs, eyeZ + 0.012f * hs, 0.0032f * hs, 0.0032f * hs, 0.0025f * hs, 6, 8)
            }
        }.build()
        val eyelashes = MeshBuilder().apply {
            listOf(-1f, 1f).forEach { s ->
                val ex = s * eyeX
                addCurvedStrand(
                    listOf(
                        Vec3(ex - 0.030f * hs, eyeY + 0.016f * hs, eyeZ + 0.005f * hs),
                        Vec3(ex, eyeY + 0.027f * hs, eyeZ + 0.013f * hs),
                        Vec3(ex + 0.030f * hs, eyeY + 0.015f * hs, eyeZ + 0.005f * hs),
                    ),
                    listOf(0.0042f * hs to 0.0042f * hs, 0.0058f * hs to 0.0055f * hs, 0.0042f * hs to 0.0042f * hs),
                    slices = 6,
                )
            }
        }.build()
        // Real 3D skin-colored curved upper eyelid shell lowering smoothly over the eye on blink!
        fun buildEyelid(sideX: Float): MeshData = MeshBuilder().apply {
            addEllipsoid(sideX, eyeY, eyeZ + 0.005f * hs, 0.032f * hs, 0.029f * hs, 0.014f * hs, 8, 12)
        }.build()
        val eyelidL = buildEyelid(-eyeX)
        val eyelidR = buildEyelid(eyeX)

        val brows = MeshBuilder().apply {
            listOf(-1f, 1f).forEach { s ->
                val ex = s * eyeX
                addCurvedStrand(
                    listOf(
                        Vec3(ex - s * 0.024f * hs, eyeY + 0.046f * hs, eyeZ + 0.004f * hs),
                        Vec3(ex, eyeY + 0.052f * hs, eyeZ + 0.010f * hs),
                        Vec3(ex + s * 0.026f * hs, eyeY + 0.044f * hs, eyeZ + 0.002f * hs),
                    ),
                    listOf(0.0036f * hs to 0.0036f * hs, 0.0046f * hs to 0.0044f * hs, 0.0034f * hs to 0.0034f * hs),
                    slices = 6,
                )
            }
        }.build()

        // 5. Real 3D Mouth Assembly (cavity scales vertically/horizontally with live voice visemes!).
        val mouthY = 0.068f * hs
        val mouthZ = 0.104f * hs
        val mouthCavity = MeshBuilder().apply {
            addEllipsoid(0f, mouthY, mouthZ, 0.020f * hs, 0.013f * hs, 0.008f * hs, 8, 12)
        }.build()
        val mouthLips = MeshBuilder().apply {
            addCurvedStrand(
                listOf(
                    Vec3(-0.021f * hs, mouthY + 0.002f * hs, mouthZ + 0.005f * hs),
                    Vec3(0f, mouthY - 0.002f * hs, mouthZ + 0.009f * hs),
                    Vec3(0.021f * hs, mouthY + 0.002f * hs, mouthZ + 0.005f * hs),
                ),
                listOf(0.0030f * hs to 0.0030f * hs, 0.0038f * hs to 0.0035f * hs, 0.0030f * hs to 0.0030f * hs),
                slices = 6,
            )
        }.build()

        // 6. Unique 3D Head Accessories (visible front, side & back!).
        val accHead = MeshBuilder().apply {
            when (p.accessoryStyle) {
                AccessoryStyle3D.CyberCatHeadset -> {
                    addTorusY(0f, 0.25f * hs, 0f, 0.145f * hs, 0.010f * hs, 24, 8)
                    listOf(-1f, 1f).forEach { s ->
                        addEllipsoid(s * 0.150f * hs, 0.135f * hs, -0.005f, 0.022f, 0.036f, 0.036f, 8, 12)
                        // Cute glowing cyber cat-ears on top!
                        addCurvedStrand(
                            listOf(Vec3(s * 0.095f * hs, 0.275f * hs, 0f), Vec3(s * 0.125f * hs, 0.348f * hs, 0f)),
                            listOf(0.028f to 0.016f, 0.005f to 0.005f),
                            slices = 6,
                        )
                    }
                }
                AccessoryStyle3D.StarHaloCrescent -> {
                    addTorusY(0f, 0.335f * hs, -0.015f, 0.13f * hs, 0.008f * hs, 28, 8)
                }
                AccessoryStyle3D.StreetHeadphones -> {
                    addTorusY(0f, 0.24f * hs, -0.005f, 0.145f * hs, 0.012f * hs, 24, 8)
                    listOf(-1f, 1f).forEach { s ->
                        addEllipsoid(s * 0.152f * hs, 0.13f * hs, -0.005f, 0.028f, 0.042f, 0.042f, 10, 12)
                    }
                }
                AccessoryStyle3D.CyberVisorPack -> {
                    addBox(0f, 0.148f * hs, 0.128f * hs, 0.075f * hs, 0.009f * hs, 0.008f * hs)
                    listOf(-1f, 1f).forEach { s ->
                        addEllipsoid(s * 0.142f * hs, 0.132f * hs, 0.0f, 0.018f, 0.030f, 0.030f, 8, 10)
                    }
                }
                AccessoryStyle3D.SakuraRibbonBow -> {
                    // Cute big sakura bow on the back of the head!
                    listOf(-1f, 1f).forEach { s ->
                        addEllipsoid(s * 0.055f, 0.11f * hs, -0.145f * hs, 0.050f, 0.026f, 0.018f, 8, 10)
                    }
                    addEllipsoid(0f, 0.11f * hs, -0.152f * hs, 0.020f, 0.020f, 0.018f, 8, 10)
                }
                else -> {
                    // Signature glowing collar/ear stud accent.
                    listOf(-1f, 1f).forEach { s ->
                        addEllipsoid(s * 0.134f * hs, 0.098f * hs, -0.008f, 0.010f, 0.016f, 0.010f, 6, 8)
                    }
                }
            }
        }.build()

        // 7. Sculpted 3D Torso (Primary jacket/top + Secondary collar/inner + Trim/Back pack/Cyber core!).
        val tLen = p.torsoLen
        val torsoPrimary = MeshBuilder().apply {
            addTaperedCapsuleY(
                yTop = tLen,
                yBottom = 0.0f,
                rTop = p.chestWidth,
                rBottom = p.waistWidth,
                scaleX = if (isF) 1.02f else 1.12f,
                scaleZ = if (isF) 0.78f else 0.74f,
                slices = 20,
                capStacks = 5,
                midBulge = if (isF) 0.008f else 0.010f,
            )
            // Female subtle sculpted chest contour.
            if (isF) {
                listOf(-0.042f, 0.042f).forEach { bx ->
                    addEllipsoid(bx, tLen * 0.67f, p.chestWidth * 0.56f, 0.054f, 0.048f, 0.046f, 10, 12)
                }
            }
            // Sculpted shoulders connecting cleanly into arms.
            listOf(-1f, 1f).forEach { s ->
                addEllipsoid(s * p.shoulderHalfWidth * 0.96f, tLen - 0.032f, 0f, 0.058f, 0.052f, 0.054f, 10, 12)
            }
            // Hoodie hood draped on the back (Yuki, Kaze, Aarav) OR sleek coat collar!
            if (p.outfitStyle == OutfitStyle3D.CozyHoodieSkirt || p.outfitStyle == OutfitStyle3D.StreetCargoJacket) {
                addEllipsoid(0f, tLen - 0.03f, -0.095f, 0.112f, 0.068f, 0.058f, 10, 14)
            }
        }.build()

        val torsoSecondary = MeshBuilder().apply {
            // Crisp collar / lapel ring around neck.
            addTorusY(0f, tLen + 0.012f, 0f, if (isF) 0.072f else 0.084f, 0.018f, 20, 8)
            // Front center placket / tie / blouse panel.
            addBox(0f, tLen * 0.52f, p.chestWidth * 0.72f, 0.022f, tLen * 0.34f, 0.014f)
            // Back structured detail panel (looks polished when viewed from behind!).
            addBox(0f, tLen * 0.56f, -p.chestWidth * 0.68f, p.chestWidth * 0.56f, tLen * 0.28f, 0.018f)
        }.build()

        val torsoTrim = MeshBuilder().apply {
            // Belt / waist trim ring.
            addTorusY(0f, 0.032f, 0f, p.waistWidth * 1.06f, 0.014f, 22, 8)
            // Rear signature glowing cyber spine / bow / pack visible in 360° Back view!
            when {
                p.outfitStyle == OutfitStyle3D.CyberSkirtSuit || p.outfitStyle == OutfitStyle3D.CyberTechJacket -> {
                    addBox(0f, tLen * 0.58f, -p.chestWidth * 0.88f, 0.036f, 0.095f, 0.022f)
                    addTorusY(0f, tLen * 0.60f, -p.chestWidth * 0.96f, 0.034f, 0.008f, 16, 6)
                }
                p.isFemale -> {
                    // Cute stylized back waist bow!
                    listOf(-1f, 1f).forEach { s ->
                        addEllipsoid(s * 0.058f, 0.052f, -p.waistWidth * 1.08f, 0.052f, 0.026f, 0.018f, 8, 10)
                    }
                    addEllipsoid(0f, 0.052f, -p.waistWidth * 1.15f, 0.020f, 0.020f, 0.016f, 6, 8)
                }
                else -> {
                    // Varsity/jacket glowing rear emblem ring.
                    addTorusY(0f, tLen * 0.62f, -p.chestWidth * 0.86f, 0.048f, 0.008f, 18, 6)
                }
            }
        }.build()

        // 8. Pelvis / Hips block (with optional 3D pleated skirt for females!).
        val pelvis = MeshBuilder().apply {
            addEllipsoid(0f, 0.02f, 0f, p.hipHalfWidth, 0.088f, p.hipHalfWidth * (if (isF) 0.84f else 0.78f), 12, 20)
        }.build()

        val skirt = if (p.hasSkirt) {
            MeshBuilder().apply {
                addPleatedSkirt(
                    yTop = 0.06f,
                    yBottom = -0.22f,
                    rTopX = p.hipHalfWidth * 0.96f,
                    rTopZ = p.hipHalfWidth * 0.82f,
                    rBotX = p.hipHalfWidth * 1.62f,
                    rBotZ = p.hipHalfWidth * 1.48f,
                    pleats = 14,
                    pleatDepth = 0.018f,
                )
            }.build()
        } else {
            null
        }

        // 9. Rigid Articulated Limbs (seamless hemispherical end-caps — ZERO pixel stretching!).
        val upperArm = MeshBuilder().apply {
            addTaperedCapsuleY(0f, -0.25f, if (isF) 0.040f else 0.048f, if (isF) 0.032f else 0.039f, slices = 14, capStacks = 5)
        }.build()
        val forearm = MeshBuilder().apply {
            addTaperedCapsuleY(0f, -0.23f, if (isF) 0.032f else 0.039f, if (isF) 0.024f else 0.030f, slices = 14, capStacks = 5)
        }.build()
        val hand = MeshBuilder().apply {
            addEllipsoid(0f, -0.045f, 0f, 0.024f, 0.042f, 0.016f, 8, 12)
            // Thumb facing forward-inward for natural waving/talking silhouettes.
            addEllipsoid(0f, -0.035f, 0.020f, 0.010f, 0.022f, 0.010f, 6, 8)
        }.build()
        val thigh = MeshBuilder().apply {
            addTaperedCapsuleY(0f, -p.thighLen, if (isF) 0.062f else 0.068f, if (isF) 0.046f else 0.052f, slices = 16, capStacks = 5, midBulge = 0.004f)
        }.build()
        val shin = MeshBuilder().apply {
            addTaperedCapsuleY(0f, -p.shinLen, if (isF) 0.045f else 0.051f, if (isF) 0.032f else 0.037f, slices = 16, capStacks = 5, midBulge = 0.006f)
        }.build()
        // Sculpted Sneaker / Boot resting flat at y = -footHeight!
        val shoeBase = MeshBuilder().apply {
            val fh = p.footHeight
            addBox(0f, -fh * 0.56f, 0.042f, 0.044f, fh * 0.44f, 0.092f)
            addEllipsoid(0f, -fh * 0.52f, 0.118f, 0.043f, fh * 0.36f, 0.044f, 8, 12)
        }.build()
        val shoeAccent = MeshBuilder().apply {
            val fh = p.footHeight
            addBox(0f, -fh * 0.90f, 0.048f, 0.047f, fh * 0.10f, 0.102f)
            addBox(0f, -fh * 0.25f, 0.028f, 0.046f, 0.012f, 0.036f)
        }.build()

        // 10. 3D Stage Floor Ring & Ground Contact Disc.
        val stageRing = MeshBuilder().apply {
            addTorusY(0f, 0.004f, 0f, 0.52f, 0.010f, 48, 8)
            addTorusY(0f, 0.003f, 0f, 0.72f, 0.005f, 48, 6)
        }.build()
        val floorDisc = MeshBuilder().apply {
            val base = 0
            val center = addVertex(0f, 0.0f, 0f, 0f, 1f, 0f, 0.5f, 0.5f)
            val segs = 40
            for (i in 0..segs) {
                val th = (i.toFloat() / segs) * (2f * PI.toFloat())
                addVertex(sin(th) * 0.72f, 0f, cos(th) * 0.72f, 0f, 1f, 0f, 0.5f + sin(th) * 0.5f, 0.5f + cos(th) * 0.5f)
            }
            for (i in 0 until segs) {
                addTri(center, (base + 1 + i).toShort(), (base + 1 + i + 1).toShort())
            }
        }.build()

        return Anime3DCharacterMeshes(
            headSkin = head,
            hairMain = hairMain,
            hairBack = hairBack,
            eyesSclera = sclera,
            eyesIrisL = irisL,
            eyesIrisR = irisR,
            eyesCatch = catch,
            eyelashes = eyelashes,
            eyelidL = eyelidL,
            eyelidR = eyelidR,
            brows = brows,
            mouthCavity = mouthCavity,
            mouthLips = mouthLips,
            accessoriesHead = accHead,
            torsoPrimary = torsoPrimary,
            torsoSecondary = torsoSecondary,
            torsoTrim = torsoTrim,
            pelvis = pelvis,
            skirt = skirt,
            upperArm = upperArm,
            forearm = forearm,
            hand = hand,
            thigh = thigh,
            shin = shin,
            shoeBase = shoeBase,
            shoeAccent = shoeAccent,
            stageRing = stageRing,
            floorDisc = floorDisc,
        )
    }
}
