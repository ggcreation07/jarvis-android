# Jarvis 3D VRM / GLB Avatar Asset Specification

This document defines the exact 3D rigged anime model contract required by the **Google Filament (`1.75.0`) + `gltfio-android`** renderer inside Jarvis (`app.shilex.android.ui.vrm`).

## Current Pilot Asset Status

- **Pilot character:** Mina (`f_cloud`) — see full art, Blender/VRoid, and rig specification in [`docs/MINA_VRM_PRODUCTION_SPEC.md`](./MINA_VRM_PRODUCTION_SPEC.md)
- **Expected bundled path:** `app/src/main/assets/avatars/f_cloud.vrm` (or `f_cloud.glb`)
- **Runtime sideload path (no rebuild required):** `/data/data/app.shilex.android/files/avatars/f_cloud.vrm` (or `.glb`)
- **Current status in repo:** **MISSING** (no `.vrm` or `.glb` model file exists yet; existing `fut_f_cloud_1798558629928.jpg` is a flattened 2D illustration kept strictly as temporary fallback).

All 12 characters share the exact same manifest schema (`app/src/main/assets/avatars/avatar_manifest.json`):
`f_cloud` (Mina – pilot), `f_cyber` (Nova), `f_sakura` (Sakura), `f_star` (Astra), `f_diya` (Diya), `f_yuki` (Yuki), `m_cyber` (Kai), `m_kaze` (Kaze), `m_haru` (Haru), `m_ren` (Ren), `m_aarav` (Aarav), `m_dev` (Dev).

---

## Supported Formats

1. **VRM 1.0 (`VRMC_vrm`)** — recommended (VRoid Studio, Blender VRM Add-on). Faces `-Z` in glTF space; Filament automatically rotates root `180°` around Y (and conjugates local joint deltas) so Mina faces the `+Z` camera.
2. **VRM 0.x (`VRM`)** — supported. Faces `+Z` in glTF space directly toward the camera.
3. **Standard glTF 2.0 Binary (`.glb`)** — supported with standard Unity/Mixamo/VRoid humanoid bone naming fallback.

*(Export as a single self-contained binary `.vrm` or `.glb` with embedded textures — no external `.bin` or image sidecars.)*

---

## Required Humanoid Skeleton (55 Standard VRM Bones)

**Required core bones (validator rejects models missing core bones):**
- `hips`, `spine`, `chest`, `neck`, `head`
- `leftUpperArm`, `leftLowerArm`, `leftHand`
- `rightUpperArm`, `rightLowerArm`, `rightHand`
- `leftUpperLeg`, `leftLowerLeg`, `leftFoot`
- `rightUpperLeg`, `rightLowerLeg`, `rightFoot`

**Recommended articulation bones:**
- `upperChest`, `leftShoulder`, `rightShoulder`, `leftToes`, `rightToes`, `leftEye`, `rightEye`, `jaw`

**All 30 individual finger bones (for independent hand & finger articulation):**
- Left hand: `leftThumbMetacarpal`, `leftThumbProximal`, `leftThumbDistal`, `leftIndexProximal`, `leftIndexIntermediate`, `leftIndexDistal`, `leftMiddleProximal`, `leftMiddleIntermediate`, `leftMiddleDistal`, `leftRingProximal`, `leftRingIntermediate`, `leftRingDistal`, `leftLittleProximal`, `leftLittleIntermediate`, `leftLittleDistal`
- Right hand: `rightThumbMetacarpal`, `rightThumbProximal`, `rightThumbDistal`, `rightIndexProximal`, `rightIndexIntermediate`, `rightIndexDistal`, `rightMiddleProximal`, `rightMiddleIntermediate`, `rightMiddleDistal`, `rightRingProximal`, `rightRingIntermediate`, `rightRingDistal`, `rightLittleProximal`, `rightLittleIntermediate`, `rightLittleDistal`

Rest pose should be a clean **T-pose** (or normalized A-pose) with feet touching `y = 0` meters, total height around `1.57–1.78 m` (`avatar_manifest.json`).

---

## Required Facial Blendshapes (Morph Targets)

Standard VRM 1.0 preset names (VRM 0.x aliases also auto-mapped by `GlbVrmParser`):

- **Audio Lip-Sync Visemes (Hindi / Marathi / Hinglish / English):** `aa`, `ih`, `ou`, `ee`, `oh`
- **Blinks & Winks:** `blink`, `blinkLeft`, `blinkRight`
- **Eye Gaze:** `lookUp`, `lookDown`, `lookLeft`, `lookRight`
- **Emotional Expressions:** `neutral`, `happy`, `angry`, `sad`, `relaxed`, `surprised`

---

## Secondary Physics (Hair & Clothes)

Author hair strands, braids, hoodie cords, ribbons, or pleated skirts as **SpringBone chains**:
- VRM 1.0: `VRMC_springBone` extension (`springs[].joints[]`, `stiffness`, `gravityPower`, `dragForce`, `hitRadius`).
- VRM 0.x: `VRM.secondaryAnimation.boneGroups[]`.

`GlbVrmParser` automatically extracts chains and feeds them into `VrmSpringPhysics` each frame for natural inertia, bounce, and hair/cloth follow-through.

---

## Mobile Performance Budget (Low-End & Mid-Range Android)

- **Triangles:** `15,000 – 45,000` (max `65,000` for flagship)
- **Draw calls / Materials:** `<= 12` merged PBR/MToon-compatible materials
- **Textures:** `1024×1024` (or `2048×2048` face/hair atlas max), PNG/JPG embedded (no 4K textures)
- **File size:** `4 – 18 MB` per `.vrm`/`.glb`
- **Shading:** Filament `UbershaderProvider` renders glTF `pbrMetallicRoughness` materials natively. When exporting from VRoid Studio / Blender, ensure base color textures are assigned under standard glTF PBR channels (`baseColorTexture`) so materials render richly without custom MToon shader compilation.

---

## How to Validate & Test Mina 3D Pilot Immediately

1. Author Mina (`f_cloud`) following [`docs/MINA_VRM_PRODUCTION_SPEC.md`](./MINA_VRM_PRODUCTION_SPEC.md) (silver-blue bob hair, cyan crystal earring & temple clip, iridescent cropped cyber jacket over dark navy harness top, white cargo shorts, cyan-white sneakers) and export as uncompressed `f_cloud.vrm` from **VRoid Studio** or **Blender**.
2. Validate locally before import: `python3 scripts/validate_vrm_asset.py path/to/f_cloud.vrm`
3. Drop it into **either**:
   - `app/src/main/assets/avatars/f_cloud.vrm` and rebuild the APK, **or**
   - `/data/data/app.shilex.android/files/avatars/f_cloud.vrm` (runtime sideload, picked up automatically).
4. `VrmAssetRepository` validates the binary GLB/VRM header, 55 bones, 30 fingers, unique node names, 18 expressions, PBR compatibility, and spring chains automatically. All production screens (`FullScreenAnimeStage`, `HomeScreen`, `AssistActivity`, `FloatingOrb`, `AvatarStylePicker`) switch from the temporary 2D fallback to the real **Google Filament 3D** renderer automatically.
