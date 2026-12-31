# Mina (`f_cloud`) — Production 3D VRM Character Specification

> **Pilot Asset Status:** **NOT YET IMPORTED** (missing `app/src/main/assets/avatars/f_cloud.vrm` / `.glb`).  
> Do not ship or mark Mina 3D complete until an exported `.vrm` or `.glb` passes both `scripts/validate_vrm_asset.py` and `GlbVrmParser` + visual Filament verification on device.

This document is the complete, actionable **art, rigging, blendshape, SpringBone, export, and validation specification** to author **Mina (`f_cloud`)** in **VRoid Studio** or **Blender** so she works 1:1 with Jarvis's **Google Filament `1.75.0` (`gltfio-android`)**, `VrmMotionController`, `VrmExpressionSolver`, `VrmSpringPhysics`, and `AnimeTalkingAvatar`.

---

## 1. Visual Identity & Proportions (Preserve Original Artwork)

Reference drawables inside repo:
- Full-body primary reference: `app/src/main/res/drawable/fut_f_cloud_1798558629928.jpg`
- Close-up portrait mood tone: `app/src/main/res/drawable/img_f_cloud_idle_1797774720995.jpg`

### Character Proportions & Scale
- **Total Standing Height:** `1.60 m` (matches `avatar_manifest.json` `heightMeters: 1.60`)
- **Head-to-Body Ratio:** ~`6.5` heads tall (youthful, athletic anime silhouette; slender waist, clean shoulder line)
- **Origin & Grounding:** Feet soles resting squarely at `Y = 0.000 m`, centered on `X = 0`, `Z = 0`
- **Facing Direction:**
  - **VRM 1.0 (`VRMC_vrm`):** Model faces **`-Z`** (VRM 1.0 standard; `FilamentVrmView` renders at `yaw = 0°`)
  - **VRM 0.x (`VRM`):** Model faces **`+Z`** (VRM 0.x standard; `FilamentVrmView` auto-applies `+180°` root Y rotation)
- **Mandatory Rest Pose:** **Canonical VRM T-Pose** (arms horizontal along `-X` / `+X`, palms facing down, legs vertical along `-Y`, knees & toes forward).  
  *Do NOT export with an A-pose baked into rest bones* — `VrmMotionController` solves 2-bone arm IK relative to T-pose rest directions (`(-1, 0, 0)` left, `(+1, 0, 0)` right) and legs relative to `(0, -1, 0)`.

### Exact Segment Dimensions (`VrmMotionController` IK Alignment)
Keep Mina's skeletal proportions close to these values so 2-bone IK (`Walk`, `Run`, `Jump`, `Sit`, `Stand`, `TurnAround`, `Wave`, `Point`, `HandsOnWaist`, `ArmsCrossed`, `CheekTouch`) reaches hands/feet accurately without hyperextension or torso clipping:

| Segment | Target Dimension | Rest Joint Coordinates (approx, `Y` up) |
|---|---|---|
| Total height (`floor -> crown`) | `1.60 m` | `Y = 0.00 -> 1.60 m` |
| Hips joint height | `0.86 m` | `(0.00, 0.86, 0.00)` |
| Upper leg (`UpperLeg -> LowerLeg`) | `0.43 m` | Hip `X = ±0.095 m`, `Y = 0.86 m` |
| Lower leg (`LowerLeg -> Foot`) | `0.42 m` | Knee `Y = 0.43 m`, Ankle `Y = 0.04 m` |
| Shoulder joint (`UpperArm` origin) | `1.38 m` | `X = ±0.16–0.18 m`, `Y = 1.38 m` |
| Upper arm (`UpperArm -> LowerArm`) | `0.28 m` | Horizontal along `±X` |
| Forearm (`LowerArm -> Hand`) | `0.25 m` | Horizontal along `±X` |
| Neck / Head base | `1.42 m` / `1.47 m` | `X = 0`, `Y = 1.42–1.60 m` |

### Visual Design, Materials & Exact Color Palette

| Element | Design Specification (`fut_f_cloud_1798558629928.jpg`) | Color Hex Targets |
|---|---|---|
| **Skin** | Smooth fair warm-peach anime shading, soft rose cheek blush | Base `#FDE0D2`, Shadow `#F2BFB0`, Blush `#F9A8B8` |
| **Eyes** | Large expressive anime eyes, dark upper lashes, luminous cyan-aqua iris gradient, crisp white dual catchlights, thin grey-slate brows | Iris Top `#0EA5E9`, Iris Lower `#22D3EE`, Highlight `#FFFFFF`, Brow `#475569` |
| **Hair** | Layered shoulder-length anime bob (`HairLayout.SymmetricLongHair`), airy parted fringe/bangs framing cheeks, soft outward curled tips; pale silver-white crown fading to ice-blue/sky-cyan ends | Crown `#F1F5F9` / `#E2E8F0`, Mid `#BAE6FD`, Tips `#38BDF8` |
| **Head Accessories** | Left temple: cyan geometric hollow triangle clip + double bar pin (`VR` street-cyber motif). Left ear: faceted cyan diamond drop earring | Clip `#22D3EE` / `#E0F2FE`, Earring `#38BDF8` |
| **Outer Jacket** | Open cropped cyber windbreaker jacket with folded high collar, front metallic zipper trim, ribbed wrist cuffs, left upper-sleeve utility pocket; pearlescent mint-white holographic fabric sheen | Base `#E6FBF8`, Pearlescent Tint `#A5F3FC` + `#F5D0FE` subtle rim, Trim `#67E8F9` |
| **Inner Top** | Sleeveless dark-navy turtleneck crop top with 2 horizontal cyan chest/rib harness straps + silver quick-release buckles + vertical cyan strap drop with metal ring on left side | Top `#1E293B` (shadow `#0F172A`), Straps `#22D3EE`, Buckles `#CBD5E1` |
| **Bottoms** | High-waisted cool-white cargo shorts with front silver button, twin hanging front suspender/garter straps clipped to upper-thigh bands, twin 3D side cargo pockets + dangling strap ribbons | Shorts `#F8FAFC`, Shade `#CBD5E1`, Hardware `#94A3B8` |
| **Footwear** | Chunky futuristic white + cyan high-top street sneakers, midfoot velcro strap, padded tongue, segmented neon-cyan outsole accents | Upper `#FFFFFF` / `#E2E8F0`, Cyan Accent `#22D3EE`, Sole Dark `#334155` |
| **UI Glow Harmony** | Matches `AnimeCharacterCatalog` & `AvatarConfigRegistry` | Primary `#34D399` / `#7DD3FC`, Secondary `#67E8F9` / `#FDA4AF` |

---

## 2. Humanoid Skeleton Contract (All 55 VRM Bones)

Every bone below maps 1:1 to `VrmBone` (`VrmHumanoidBones.kt`) and is animated by `VrmMotionController`:

### 2A. Required Core Bones (15 — Hard Validator Gate)
`GlbVrmParser` rejects any `.vrm`/`.glb` missing any of these 15:
- **Torso & Head (5):** `hips`, `spine`, `chest`, `neck`, `head`
- **Left Arm (3):** `leftUpperArm`, `leftLowerArm`, `leftHand`
- **Right Arm (3):** `rightUpperArm`, `rightLowerArm`, `rightHand`
- **Left Leg (3):** `leftUpperLeg`, `leftLowerLeg`, `leftFoot`
- **Right Leg (3):** `rightUpperLeg`, `rightLowerLeg`, `rightFoot`

### 2B. Recommended Upper-Body, Eye & Toe Bones (10)
Required for full facial gaze, jaw assist, natural shoulder pops (`shoulderPopL`/`R`), collar/spine split, and toe push-off during `Walk` & `Run`:
- `upperChest`, `leftShoulder`, `rightShoulder`, `leftToes`, `rightToes`, `leftEye`, `rightEye`, `jaw` *(plus `hips`->`spine`->`chest`->`upperChest` clean hierarchy)*.
*(Note: total core + recommended non-finger bones in `VrmBone` = 25 bones).*

### 2C. Full Finger Rig (30 Individual Phalanx Bones — Mandatory for Hand Gestures)
`VrmMotionController` drives `Wave`, `Point` (`Index` extended, `Middle`/`Ring`/`Little` curled), `HipHop` (`Peace` V-sign), `HandsOnWaist`/`ArmsCrossed` (`GentleFist`), and `CheekTouch` (`CheekCurl`) across all 30 finger bones:

- **Left Hand (15):**
  - Thumb: `leftThumbMetacarpal`, `leftThumbProximal`, `leftThumbDistal` *(Note: VRM 0.x `leftThumbIntermediate` also auto-maps)*
  - Index: `leftIndexProximal`, `leftIndexIntermediate`, `leftIndexDistal`
  - Middle: `leftMiddleProximal`, `leftMiddleIntermediate`, `leftMiddleDistal`
  - Ring: `leftRingProximal`, `leftRingIntermediate`, `leftRingDistal`
  - Little: `leftLittleProximal`, `leftLittleIntermediate`, `leftLittleDistal`
- **Right Hand (15):**
  - Thumb: `rightThumbMetacarpal`, `rightThumbProximal`, `rightThumbDistal`
  - Index: `rightIndexProximal`, `rightIndexIntermediate`, `rightIndexDistal`
  - Middle: `rightMiddleProximal`, `rightMiddleIntermediate`, `rightMiddleDistal`
  - Ring: `rightRingProximal`, `rightRingIntermediate`, `rightRingDistal`
  - Little: `rightLittleProximal`, `rightLittleIntermediate`, `rightLittleDistal`

**Total Humanoid Bones:** `25 + 30 = 55` `VrmBone` entries.

### Critical Filament `gltfio` Bone & Node Naming Rule
`FilamentVrmView` binds every bone, morph mesh, and SpringBone joint via `asset.getFirstEntityByName(nodeName)`:
1. **Every single glTF node** referenced as a humanoid bone, morph-target mesh node, or SpringBone joint **MUST have a non-empty, 100% unique `node.name`**.
2. Never leave bone or mesh nodes unnamed or sharing duplicate names (`Cube`, `Armature`, `Hair` repeated twice).
3. Ensure zero non-uniform bone scales (`scale != [1, 1, 1]`) on any humanoid joint in rest pose; apply scale transforms in Blender (`Ctrl+A -> Scale`) before exporting.

---

## 3. Facial Blendshapes Contract (All 18 VRM Presets)

Author morph targets on the head/face mesh (`Face` node) with clean vertex deltas (no neck seam tearing). Bind all **18 `VrmExpression` presets** cleanly:

| Group | VRM 1.0 Preset (`VRMC_vrm`) | VRM 0.x Alias (`VRM`) | Driven By (`VrmExpressionSolver`) |
|---|---|---|---|
| **Lip-Sync Visemes** | `aa` | `a` | Open vowels (`अ/आ/a`), Hindi/Marathi/Hinglish/English `SpeechSignal` |
| | `ih` | `i` | High front vowels (`इ/ई/i`) |
| | `ou` | `u` | Rounded tight vowels (`उ/ऊ/u`) |
| | `ee` | `e` | Wide bright vowels/sibilants (`ए/ऐ/e/s`) |
| | `oh` | `o` | Rounded mid vowels (`ओ/औ/o`) |
| **Blinks & Winks** | `blink` | `blink` | Organic 2.4–4.4s blink curve + happy/funny squint |
| | `blinkLeft` | `blink_l` | Asymmetric wink/expression blend |
| | `blinkRight` | `blink_r` | Playful wink (auto-triggered on `AnimeEmotion.Playful`) |
| **Eye Gaze** | `lookUp` | `lookup` | Curious / Thinking upward glance (plus `LeftEye`/`RightEye` bones) |
| | `lookDown` | `lookdown` | Sad / Crying / shy downward glance |
| | `lookLeft` | `lookleft` | Horizontal eye saccades |
| | `lookRight` | `lookright` | Horizontal eye saccades |
| **Emotions** | `neutral` | `neutral` | Calm resting / Serious / Listening base |
| | `happy` | `joy` | Warm smile (`Happy`, `Excited`, `Funny`, `Playful`) |
| | `angry` | `angry` | Furrowed brows & firm mouth (`angry` AI mood / Hinglish/Marathi cues) |
| | `sad` | `sorrow` | Worried brows & downturned corners (`Sad`, `Crying`, `Confusion`) |
| | `relaxed` | `fun` | Soft affectionate smile (`Listening`, `Calm`, `Relaxed`) |
| | `surprised` | — | Wide eyes, raised brows, open O-mouth (`Surprised`, `Curiosity`) |

*Tip for Blender:* Keep `VRMC_vrm.expressions.preset.*.morphTargetBinds` pointing directly to the **mesh node** (`node`, `index`, `weight = 1.0`), and ensure `binary = false` is NOT enabled accidentally.

---

## 4. Secondary Physics (SpringBone Chains)

Configure **SpringBone chains** so Mina's layered bob hair, side locks, jacket tails/collar, and dangling cargo-short straps swing naturally under `VrmSpringPhysics`:

| Chain Name | Recommended Joint Nodes | Stiffness | Gravity Power | Drag Force | Hit Radius |
|---|---|---|---|---|---|
| `Hair_Bangs_L` / `Hair_Bangs_R` | 2–3 joints each | `1.35` | `0.15` | `0.50` | `0.015` |
| `Hair_SideLock_L` / `Hair_SideLock_R` | 3–4 joints each | `0.95` | `0.28` | `0.42` | `0.025` |
| `Hair_BackBob_L` / `Hair_BackBob_C` / `Hair_BackBob_R` | 3–4 joints each | `0.85` | `0.30` | `0.45` | `0.030` |
| `Shorts_Strap_L` / `Shorts_Strap_R` | 3 joints each | `0.75` | `0.45` | `0.38` | `0.020` |
| `Jacket_Collar_L` / `Jacket_Collar_R` | 2 joints each | `1.50` | `0.15` | `0.55` | `0.020` |

*Add spherical/capsule head & upper-chest colliders in VRoid/Blender so hair locks glide outside Mina's cheeks and jacket collar.*

---

## 5. Filament `1.75.0` (`gltfio`) & Mobile Performance Compatibility

`FilamentVrmView` renders models using Google Filament `1.75.0` with `UbershaderProvider(engine)` and `AssetLoader` / `ResourceLoader`:

1. **Uncompressed Meshes ONLY:** Do **NOT** enable Draco compression (`KHR_draco_mesh_compression`) on export. `GlbVrmParser` explicitly flags `KHR_draco_mesh_compression` as incompatible.
2. **glTF 2.0 `pbrMetallicRoughness` Materials Required:** Filament `UbershaderProvider` renders standard glTF PBR materials (`baseColorTexture`, `roughnessFactor` `0.65–0.92`, `metallicFactor` `0.0` on skin/cloth, `0.35–0.75` on jacket buckles/zippers).
   - If authoring in **VRoid Studio** (which exports MToon), **VRM 1.0 exports automatically write standard glTF `pbrMetallicRoughness.baseColorTexture` fallback fields** alongside `VRMC_materials_mtoon`. Verify in Blender / `validate_vrm_asset.py` that every material contains `pbrMetallicRoughness`.
   - Use **alphaCutoff (`MASK`)** or `OPAQUE` materials wherever possible; reserve `BLEND` strictly for eyelashes/eye highlights to prevent translucent sorting artifacts under Filament `View.BlendMode.TRANSLUCENT`.
3. **Mobile Poly & Texture Budget:**
   - **Triangles:** `20,000 – 42,000` (hard ceiling `60,000`)
   - **Materials / Draw Calls:** `<= 10` merged materials (`Face`, `EyeIris`, `Hair`, `Jacket`, `InnerTop`, `Shorts`, `Skin`, `Sneakers`)
   - **Textures:** Embedded PNG/WebP/JPEG (`1024×1024` body/outfit/hair, `1024×1024` or `2048×2048` max for Face/Eyes atlas). Never embed 4K (`4096×4096`) maps.
   - **Final `.vrm` File Size:** Target `5 – 14 MB` (max `20 MB` for bundled APK budget).

---

## 6. Authoring Workflows (VRoid Studio & Blender)

### Path A: VRoid Studio (Fastest Production Path — Native VRM 1.0 + 55 Bones + 18 Expressions)
1. **Base Proportions:** Create Female preset, adjust Height slider so exported stature = `1.60 m` (`Head Size`, `Neck Length`, `Shoulder Width`, `Leg Length` balanced to match `fut_f_cloud_1798558629928.jpg`).
2. **Face & Hair:** Paint bright cyan-aqua gradient irises (`#0EA5E9` / `#22D3EE`) + highlights; craft shoulder-length layered bob with airy parted bangs, silver-white roots fading to ice-cyan tips; add left-temple cyan triangle hairpin & diamond earring mesh/accessory.
3. **Outfit:** Customize cropped open high-collar jacket (pearlescent mint-white), dark navy sleeveless turtleneck inner crop with painted/modeled cyan harness straps + silver buckles, crisp white high-waisted cargo shorts with thigh-garter straps & dangling ribbons, and chunky white-cyan high-top sneakers.
4. **Hair/Strap Physics (`Hair Bounce` tab):** Group bangs, side locks, back bob, and dangling strap strands cleanly into SpringBone chains (`3–4` bones per strand) + set Head/Chest colliders.
5. **VRoid Export Settings:**
   - Format: **VRM 1.0** (recommended; VRM 0.x also works)
   - Reduce Polygons: Target ~`28,000 – 38,000` tris (`Delete transparent meshes` = ON)
   - Reduce Materials: Merge atlases (`<= 8` materials, `max texture size 1024` or `2048` for Face)
   - Hair Bones: Optimize to `3–4` joints/strand (avoid `> 80` excessive spring joints on low-end GPUs)
   - Output file name: **`f_cloud.vrm`**

### Path B: Blender 4.x + VRM Add-on (`vrm-addon-for-blender`)
1. **Scene Setup:** Metric units (`Unit Scale = 1.0`), `+Y` forward in Blender (`-Z` in glTF/VRM 1.0), `+Z` up in Blender (`+Y` up in glTF/VRM 1.0). Feet planted at `Z = 0`, crown at `Z = 1.60 m`.
2. **Armature & Pose:** Author complete 55-bone rig in clean **T-pose**; run `Ctrl+A -> All Transforms` on meshes and `Apply -> Location/Rotation/Scale` on Armature so bone scales = `(1, 1, 1)`. Ensure **unique bone names** (no `.001` duplicates or blank names).
3. **Humanoid Mapping:** In VRM Add-on -> **VRM 1.0 -> Humanoid**, map all 25 body/head/eye/jaw/toe bones + all 30 finger bones. Verify `Mina` shows green T-pose validation in add-on.
4. **Shape Keys & Expressions:** Author all 18 shape keys (`aa`, `ih`, `ou`, `ee`, `oh`, `blink`, `blinkLeft`, `blinkRight`, `lookUp`, `lookDown`, `lookLeft`, `lookRight`, `neutral`, `happy`, `angry`, `sad`, `relaxed`, `surprised`) and bind them under **VRM 1.0 -> Expressions -> Preset**.
5. **SpringBone:** Configure `VRMC_springBone` springs & head/chest colliders matching Section 4.
6. **Materials:** Connect `Principled BSDF` (`Base Color` texture, `Roughness`, `Metallic`) alongside MToon nodes so the VRM exporter writes complete `pbrMetallicRoughness` JSON for Filament `UbershaderProvider`.
7. **Blender Export Settings (`File -> Export -> VRM (.vrm)`):**
   - `Export VRM Version`: **VRM 1.0**
   - `Export Only Selections`: Off (or select Armature + Meshes + Colliders cleanly)
   - `Texture Compression / Draco`: **OFF** (uncompressed glTF buffers required for `gltfio`)
   - `Apply Modifiers`: ON (preserve Shape Keys!)
   - Output file name: **`f_cloud.vrm`**

---

## 7. Exact File Path, Naming & Manifest Registration

- **Character ID:** `f_cloud` (`isPilot = true`)
- **Primary Bundled Asset Path:** `app/src/main/assets/avatars/f_cloud.vrm`
- **Fallback Bundled Asset Path:** `app/src/main/assets/avatars/f_cloud.glb`
- **Runtime Device Sideload Path (no APK rebuild needed):**
  `/data/data/app.shilex.android/files/avatars/f_cloud.vrm` *(or via `app/files/avatars/f_cloud.vrm`)*
- **Manifest Entry (`app/src/main/assets/avatars/avatar_manifest.json`):**
  ```json
  {
    "id": "f_cloud",
    "name": "Mina",
    "category": "Female",
    "isPilot": true,
    "assetPath": "avatars/f_cloud.vrm",
    "fallbackAssetPath": "avatars/f_cloud.glb",
    "heightMeters": 1.60,
    "expectedFormat": "VRM_1_0_OR_GLB",
    "specPath": "docs/MINA_VRM_PRODUCTION_SPEC.md"
  }
  ```

---

## 8. Validation Checklist (Run Before Marking Mina 3D Complete)

### Step 1 — Pre-Import Desktop Validation
Run the repo validator script immediately after exporting from Blender / VRoid Studio:
```bash
python3 scripts/validate_vrm_asset.py path/to/f_cloud.vrm
```
Confirm **0 errors** and check:
- [ ] Valid GLB 2.0 container (`glTF` v2, `Vrm1` or `Vrm0`)
- [ ] File size `<= 18 MB`
- [ ] All **15 required core bones** mapped + **10 recommended bones** (`upperChest`, `leftShoulder`, `rightShoulder`, `leftToes`, `rightToes`, `leftEye`, `rightEye`, `jaw`)
- [ ] All **30 finger bones** mapped (15 left + 15 right)
- [ ] Zero unnamed or duplicate node names on bones, morph meshes, or spring joints
- [ ] All **5 lip-sync visemes** (`aa`, `ih`, `ou`, `ee`, `oh`) bound
- [ ] All **blink/gaze/emotion presets** (`blink`, `blinkLeft`, `blinkRight`, `lookUp/Down/Left/Right`, `neutral`, `happy`, `angry`, `sad`, `relaxed`, `surprised`) bound
- [ ] `SpringBone` chains present (`>= 4` hair/strap chains)
- [ ] No `KHR_draco_mesh_compression` required; `pbrMetallicRoughness` present on materials

### Step 2 — Android In-App Integration & Runtime Verification
1. Copy validated file to `app/src/main/assets/avatars/f_cloud.vrm`.
2. Run unit tests & build check:
   ```bash
   ./gradlew :app:testDebugUnitTest --tests "app.shilex.android.ui.*" --no-daemon
   ```
3. Launch on an Android device / emulator (`arm64-v8a` or `x86_64` with GLES 3.0+) and verify visually:
   - [ ] `AvatarStylePicker` Mina tile switches from `Street · 2D` to **`Street · 3D`**
   - [ ] `FullScreenAnimeStage` top badge shows **`Mina · ... · 3D VRM`** (not `2D Fallback`)
   - [ ] Transparent canvas overlays smoothly over Mina's dual-tone studio gradient (`#13223C -> #2A4A75 -> #5B6D9A`)
   - [ ] **Locomotion & Actions (`VrmMotionController`):**
     - [ ] `Walk` / `Catwalk`: smooth alternating leg & counter-arm swing, feet planted near floor
     - [ ] `Run`: forward lean, energetic knee lift, arm pump
     - [ ] `Jump`: crouch anticipation -> airborne rise -> cushioned landing
     - [ ] `Sit` & `Stand`: thighs horizontal forward, knees ~90°, hips drop cleanly without sinking feet below floor
     - [ ] `TurnAround`: real 360° 3D Y-axis turn showing sculpted back hair, jacket back, and shorts pockets
     - [ ] `Wave`, `Point` (index finger extended, others curled), `HandsOnWaist`, `ArmsCrossed`, `CheekTouch` (hand frames cheek with curled fingers), `NodYes`, `ShakeNo`, `Bow`
   - [ ] **Facial & Voice:** Natural eye blinks, playful wink, eye contact/gaze, real-time lip-sync across Hindi/Marathi/Hinglish/English speech, plus hair/strap SpringBone sway during jumps and turns
   - [ ] **Battery & Lifecycle:** Backgrounding/minimizing pauses Filament render loop cleanly with zero `SwapChain` / native leak
