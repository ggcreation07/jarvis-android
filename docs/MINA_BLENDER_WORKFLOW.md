# Mina (`f_cloud`) — Blender 4.x + VRM Add-on Complete Creation Workflow

> **Current Status:** `app/src/main/assets/avatars/f_cloud.vrm` is **NOT YET GENERATED**.  
> The Blender scripts below automate scene setup, the `1.60 m` orthographic reference backdrop, all **55 humanoid bones** (incl. 30 fingers), **11 SpringBone chains**, PBR material templates, VRM 1.0 bindings, and pre-export validation. Actual 3D anime sculpting/modeling, UV/texture painting, weight painting, and facial shape-key sculpting require manual work in Blender (no fake primitive cubes/spheres are generated).

---

## Step 1 — Blender 4.x & VRM Add-on Installation

1. **Install Blender 4.x LTS (recommended `4.2 LTS` or `4.3+`)** from `https://www.blender.org/download/`.
2. **Install VRM Add-on for Blender (`vrm-addon-for-blender`):**
   - **Blender 4.2+ (Extensions):** Open **Edit -> Preferences -> Get Extensions**, search **`VRM`**, and click **Install** (`VRM format` by `saturday06`).
   - **Or Manual ZIP:** Download the latest release ZIP from `https://vrm-addon-for-blender.info/`, open **Edit -> Preferences -> Add-ons -> Install from Disk...**, select the ZIP, and check the **Import-Export: VRM format** box.
3. Verify the add-on is active: open the **3D Viewport** sidebar (`N` key) and confirm the **VRM** tab appears.

---

## Step 2 — Automated Scene, Reference Backdrop & 55-Bone Rig Setup

Run our setup script from the Jarvis repository root (in Blender **Scripting** tab or terminal):

```bash
blender --python scripts/blender/mina_setup_scene_and_rig.py -- --save-blend mina_f_cloud_wip.blend
```

*(If running inside Blender GUI Scripting workspace without CLI flags, open `scripts/blender/mina_setup_scene_and_rig.py` and press **Run Script (`Alt+P`)**.)*

### What `mina_setup_scene_and_rig.py` Automatically Configures
- **Metric Scale & Color Management:** `1.0` meter scale, `60 fps`, `Standard` view transform (preserves Mina's anime cyan/peach colors).
- **Exact Reference Guides (`Mina_Reference_Guides`):**
  - `Mina_FullBody_Reference` (`app/src/main/res/drawable/fut_f_cloud_1798558629928.jpg`) scaled precisely so feet rest on **`Z = 0.00 m`** and crown aligns to **`Z = 1.60 m`**, facing Front View (`Numpad 1`).
  - `Mina_Face_Color_Ref` (`app/src/main/res/drawable/img_f_cloud_idle_1797774720995.jpg`) placed beside the character for face/eye reference.
- **Canonical VRM T-Pose Skeleton (`Mina_Armature`):**
  - **55 VRM 1.0 humanoid bones** (`hips` at `Z = 0.86 m`, `upperLeg = 0.43 m`, `lowerLeg = 0.42 m`, `upperArm = 0.28 m`, `lowerArm = 0.25 m`, horizontal `-X`/`+X` arms, all **30 individual finger bones**, `leftEye`/`rightEye`, `jaw`, `upperChest`, `leftShoulder`/`rightShoulder`, `leftToes`/`rightToes`).
  - **11 SpringBone helper chains:** `Hair_Bangs_L/R`, `Hair_SideLock_L/R`, `Hair_BackBob_L/C/R`, `Shorts_Strap_L/R`, `Jacket_Collar_L/R`.
  - **VRM 1.0 Add-on Bindings (auto-applied):** `spec_version = "1.0"`, `meta.vrm_name = "Mina"`, all 55 `vrm1.humanoid.human_bones` slots mapped, Head + UpperChest `SPHERE` colliders, and all 11 `VRMC_springBone` chains configured.
- **8 PBR Material Templates:** `Mina_Skin`, `Mina_EyeIris`, `Mina_Hair`, `Mina_Jacket`, `Mina_InnerTop`, `Mina_Shorts`, `Mina_Sneakers`, `Mina_Accessories` pre-filled with Mina's exact hex colors (`docs/MINA_VRM_PRODUCTION_SPEC.md`).

---

## Step 3 — Manual Character Modeling, Textures & Weight Painting

*(These steps require artistic modeling in Blender over the `Numpad 1` orthographic backdrop `Mina_FullBody_Reference`.)*

1. **Head & Face (`Mina_Face` — keep exact object name `Mina_Face`!):**
   - Model clean anime face topology (`~4,500–6,500` tris) with clean edge loops around eyelids (`blink`) and mouth (`aa`/`ih`/`ou`/`ee`/`oh`), eyeballs + concave/flat cyan iris meshes (`Mina_EyeIris`), inner mouth cavity, upper/lower teeth, and tongue.
   - Preserve fair peach skin (`#FDE0D2`), soft cheek blush, luminous cyan-aqua irises (`#0EA5E9` / `#22D3EE`), and grey-slate brows (`#475569`).
2. **Body & Hands (`Mina_Body`):**
   - Model `1.60 m` slender anime body (`~6.5` heads) matching the T-pose arms & fingers of `Mina_Armature`. Ensure all 5 fingers per hand are cleanly separated and aligned directly over `left/rightThumb..Little` bones so `Point`, `Wave`, and `Peace` deform cleanly without interpenetration.
3. **Hair & Accessories (`Mina_Hair` / `Mina_Accessories`):**
   - Shoulder-length layered bob with airy parted bangs, silver-white crown (`#F1F5F9`) gradienting smoothly into ice-cyan tips (`#38BDF8`).
   - Add the **cyan hollow triangle + double-bar temple clip** on Mina's left temple and **faceted cyan diamond drop earring** on her left ear (`#22D3EE`).
4. **Outfit & Sneakers (`Mina_Outfit`):**
   - **Jacket:** Cropped open high-collar pearlescent mint-white cyber windbreaker (`#E6FBF8`), sleeve pocket on left arm, ribbed cuffs, front zip trim.
   - **Inner Top:** Dark navy sleeveless turtleneck crop (`#1E293B`) with 2 cyan horizontal chest/rib straps (`#22D3EE`), silver buckles, and left vertical D-ring strap.
   - **Shorts:** High-waisted cool-white cargo shorts (`#F8FAFC`) with twin 3D side cargo pockets, silver button, and front suspender/thigh-garter straps.
   - **Sneakers:** Chunky white + cyan high-top cyber sneakers (`Mina_Sneakers`) with midfoot velcro straps and dark segmented outsole (`#334155`).
   - *Keep total scene triangles between `20,000 – 42,000` (hard ceiling `60,000`).*
5. **UV Unwrapping & PBR Textures:**
   - Pack UVs into clean atlases (`<= 8–10` materials, `1024×1024` outfit/hair, max `2048×2048` face).
   - Connect painted `Image Texture` (`sRGB`) into **Principled BSDF `Base Color`** on each Mina material so Filament `UbershaderProvider` renders textures crisply on Android.
6. **Transforms & Weight Painting:**
   - Select every mesh -> **`Ctrl+A -> All Transforms`** (verify Scale = `(1.0, 1.0, 1.0)`).
   - Parent each mesh to `Mina_Armature` (`Armature Deform -> With Automatic Weights`), then refine weights around **shoulders, elbows, wrists, 30 finger joints, hips, knees, jacket collar, and dangling hair/short straps**.
   - Test in **Pose Mode** (`Ctrl+Tab`): bend knees (`Sit`), raise arms (`Wave`), curl fingers (`Point`), rotate `hips`/`head`. Reset pose (`Alt+R`, `Alt+G`) when done.

---

## Step 4 — Facial Blendshapes (18 Shape Keys on `Mina_Face`)

1. Ensure the head/face mesh is named **`Mina_Face`**, then run this helper inside Blender Scripting (or re-run `mina_setup_scene_and_rig.py`) to auto-create & bind all **18 VRM 1.0 Expression Preset slots**:
   ```python
   import bpy, sys
   sys.path.append("scripts/blender")
   import mina_setup_scene_and_rig as setup
   setup.bind_face_expressions_to_vrm1(bpy.data.objects["Mina_Armature"], "Mina_Face")
   ```
2. Sculpt each shape key cleanly on `Mina_Face` (with value = `1.0` while sculpting, then return slider to `0.0`):
   - **Visemes (Hindi / Marathi / Hinglish / English):** `aa`, `ih`, `ou`, `ee`, `oh`
   - **Blinks & Winks:** `blink` (both lids closed), `blinkLeft`, `blinkRight`
   - **Gaze:** `lookUp`, `lookDown`, `lookLeft`, `lookRight` (or keep subtle mesh assist alongside `leftEye`/`rightEye` bone rotation)
   - **Emotions:** `neutral`, `happy`, `angry`, `sad`, `relaxed`, `surprised`
3. Verify each preset under **VRM sidebar -> VRM 1.0 -> Expressions -> Preset** previews cleanly.

---

## Step 5 — SpringBone Physics Verification

In **VRM sidebar -> VRM 1.0 -> Spring Bone**:
- Check all **11 chains** (`Hair_Bangs_L/R`, `Hair_SideLock_L/R`, `Hair_BackBob_L/C/R`, `Shorts_Strap_L/R`, `Jacket_Collar_L/R`) map cleanly to Mina's hair/strap bones.
- Adjust the `head` & `upperChest` `SPHERE` colliders in viewport so hair tips rest cleanly outside cheeks and collar.

---

## Step 6 — Exact VRM 1.0 Export & Pre-Import Validation

### Option A: Automated Audit + Export Script (Recommended)
```bash
blender --background mina_f_cloud_ready.blend \
  --python scripts/blender/mina_validate_and_export_vrm.py -- \
  --output app/src/main/assets/avatars/f_cloud.vrm
```
This script verifies real geometry (`>= 1500` tris), all 55 mapped bones, non-empty sculpted shape keys on `Mina_Face`, unique names, Principled BSDF materials, and SpringBones, then exports uncompressed **VRM 1.0** and runs `scripts/validate_vrm_asset.py`.

### Option B: Blender GUI Export Settings (`File -> Export -> VRM (.vrm)`)
- **Filename:** `f_cloud.vrm`
- **VRM Spec Version:** `VRM 1.0` (under Armature -> VRM -> Spec Version before export)
- **Export Invisibles:** `OFF` (keeps `Mina_FullBody_Reference` guide excluded!)
- **Export Only Selections:** `OFF`
- **Enable Advanced Expressions:** `OFF`
- **Draco Mesh Compression:** `OFF` (mandatory — Filament `gltfio` does not support Draco here)

Then validate standalone:
```bash
python3 scripts/validate_vrm_asset.py app/src/main/assets/avatars/f_cloud.vrm
```

---

## Step 7 — Import & Verify in Jarvis Android App

1. **Bundled APK Install:** Place validated file at `app/src/main/assets/avatars/f_cloud.vrm` (already registered as `"isPilot": true` in `app/src/main/assets/avatars/avatar_manifest.json`) and rebuild.
2. **Or Instant Runtime Sideload (No APK Rebuild):**
   ```bash
   adb push f_cloud.vrm /sdcard/Download/f_cloud.vrm
   adb shell run-as app.shilex.android mkdir -p files/avatars
   adb shell run-as app.shilex.android cp /sdcard/Download/f_cloud.vrm files/avatars/f_cloud.vrm
   ```
3. Run unit test & build check:
   ```bash
   ./gradlew :app:testDebugUnitTest --tests "app.shilex.android.ui.*" --no-daemon
   ```
4. Test live on device across all screens (`FullScreenAnimeStage`, `HomeScreen`, `AssistActivity`, `FloatingOrb`, `AvatarStylePicker`):
   - Badge reads **`Street · 3D`** and **`Mina · ... · 3D VRM`**.
   - Test `Walk`, `Run`, `Jump`, `Sit`, `Stand`, `TurnAround` (360°), `Wave`, `Point`, `HandsOnWaist`, `ArmsCrossed`, `CheekTouch`, finger curl/spread, eye blinks, Hindi/Marathi/Hinglish/English lip-sync, and SpringBone hair sway.
