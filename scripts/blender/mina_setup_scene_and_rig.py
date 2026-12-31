"""
Jarvis Mina (f_cloud) — Blender 4.x Scene, Reference Guide, 55-Bone T-Pose Rig,
SpringBone Chains, PBR Material Templates & VRM 1.0 Setup Script.

IMPORTANT HONESTY NOTE:
This script automates the technical setup (orthographic 1.60 m reference backdrop from
fut_f_cloud_1798558629928.jpg, canonical 55-bone T-Pose Armature including 30 fingers,
11 SpringBone hair/strap chains, VRM 1.0 humanoid/collider/spring mappings, and 8 Mina PBR
material templates). It intentionally does NOT generate any fake primitive 3D mannequin mesh.
Actual anime face/body/hair/outfit modeling, UV unwrapping, texture painting, weight painting,
and sculpting the 18 facial shape keys must be completed manually by the 3D artist.

Run inside Blender 4.x Scripting tab OR via CLI:
  blender --python scripts/blender/mina_setup_scene_and_rig.py -- --save-blend mina_f_cloud_wip.blend
"""

from __future__ import annotations

import argparse
import sys
from pathlib import Path

try:
    import bpy
    from mathutils import Euler, Vector
except ImportError as exc:
    raise SystemExit(
        "This script must be executed inside Blender 4.x (Python 'bpy' module not found)."
    ) from exc


TARGET_HEIGHT_M = 1.60
MINA_FULL_REF_REL = Path("app/src/main/res/drawable/fut_f_cloud_1798558629928.jpg")
MINA_FACE_REF_REL = Path("app/src/main/res/drawable/img_f_cloud_idle_1797774720995.jpg")

# All 18 VRM 1.0 preset names expected by VrmExpressionSolver.kt & GlbVrmParser.kt
REQUIRED_SHAPE_KEYS = (
    "aa", "ih", "ou", "ee", "oh",
    "blink", "blinkLeft", "blinkRight",
    "lookUp", "lookDown", "lookLeft", "lookRight",
    "neutral", "happy", "angry", "sad", "relaxed", "surprised",
)

# Canonical 55 VRM 1.0 bone definitions in Blender space:
# +X = Character Left, -X = Character Right, -Y = Front (facing Numpad 1), +Z = Up.
# Proportions match docs/MINA_VRM_PRODUCTION_SPEC.md & VrmMotionController.kt (1.60 m height).
BONE_SPECS: list[tuple[str, str | None, tuple[float, float, float], tuple[float, float, float], bool]] = [
    # Core spine & head
    ("hips", None, (0.0, 0.0, 0.86), (0.0, 0.0, 0.96), False),
    ("spine", "hips", (0.0, 0.0, 0.96), (0.0, 0.0, 1.11), True),
    ("chest", "spine", (0.0, 0.0, 1.11), (0.0, 0.0, 1.26), True),
    ("upperChest", "chest", (0.0, 0.0, 1.26), (0.0, 0.0, 1.40), True),
    ("neck", "upperChest", (0.0, 0.0, 1.40), (0.0, 0.0, 1.46), True),
    ("head", "neck", (0.0, 0.0, 1.46), (0.0, 0.0, 1.60), True),
    ("leftEye", "head", (0.032, -0.068, 1.522), (0.032, -0.102, 1.522), False),
    ("rightEye", "head", (-0.032, -0.068, 1.522), (-0.032, -0.102, 1.522), False),
    ("jaw", "head", (0.0, -0.025, 1.472), (0.0, -0.080, 1.455), False),

    # Left arm (+X in Blender when character faces -Y) — canonical T-Pose
    ("leftShoulder", "upperChest", (0.035, 0.0, 1.38), (0.16, 0.0, 1.38), False),
    ("leftUpperArm", "leftShoulder", (0.16, 0.0, 1.38), (0.44, 0.0, 1.38), True),   # 0.28 m
    ("leftLowerArm", "leftUpperArm", (0.44, 0.0, 1.38), (0.69, 0.0, 1.38), True),   # 0.25 m
    ("leftHand", "leftLowerArm", (0.69, 0.0, 1.38), (0.76, 0.0, 1.38), True),

    # Right arm (-X in Blender when character faces -Y) — canonical T-Pose
    ("rightShoulder", "upperChest", (-0.035, 0.0, 1.38), (-0.16, 0.0, 1.38), False),
    ("rightUpperArm", "rightShoulder", (-0.16, 0.0, 1.38), (-0.44, 0.0, 1.38), True),  # 0.28 m
    ("rightLowerArm", "rightUpperArm", (-0.44, 0.0, 1.38), (-0.69, 0.0, 1.38), True),  # 0.25 m
    ("rightHand", "rightLowerArm", (-0.69, 0.0, 1.38), (-0.76, 0.0, 1.38), True),

    # Left leg (+X)
    ("leftUpperLeg", "hips", (0.095, 0.0, 0.86), (0.095, 0.0, 0.43), False),   # 0.43 m
    ("leftLowerLeg", "leftUpperLeg", (0.095, 0.0, 0.43), (0.095, 0.0, 0.04), True),  # 0.39-0.42 m to ankle
    ("leftFoot", "leftLowerLeg", (0.095, 0.0, 0.04), (0.095, -0.10, 0.015), True),
    ("leftToes", "leftFoot", (0.095, -0.10, 0.015), (0.095, -0.17, 0.005), True),

    # Right leg (-X)
    ("rightUpperLeg", "hips", (-0.095, 0.0, 0.86), (-0.095, 0.0, 0.43), False),
    ("rightLowerLeg", "rightUpperLeg", (-0.095, 0.0, 0.43), (-0.095, 0.0, 0.04), True),
    ("rightFoot", "rightLowerLeg", (-0.095, 0.0, 0.04), (-0.095, -0.10, 0.015), True),
    ("rightToes", "rightFoot", (-0.095, -0.10, 0.015), (-0.095, -0.17, 0.005), True),
]


def build_finger_specs() -> list[tuple[str, str | None, tuple[float, float, float], tuple[float, float, float], bool]]:
    specs: list[tuple[str, str | None, tuple[float, float, float], tuple[float, float, float], bool]] = []
    for side, sign, hand_bone in (("left", 1.0, "leftHand"), ("right", -1.0, "rightHand")):
        wrist_x = sign * 0.755
        # Thumb (slightly forward -Y and downward -Z)
        t0 = (wrist_x + sign * 0.015, -0.022, 1.374)
        t1 = (wrist_x + sign * 0.036, -0.040, 1.366)
        t2 = (wrist_x + sign * 0.056, -0.054, 1.360)
        t3 = (wrist_x + sign * 0.072, -0.064, 1.356)
        specs.extend([
            (f"{side}ThumbMetacarpal", hand_bone, t0, t1, False),
            (f"{side}ThumbProximal", f"{side}ThumbMetacarpal", t1, t2, True),
            (f"{side}ThumbDistal", f"{side}ThumbProximal", t2, t3, True),
        ])
        # Index, Middle, Ring, Little
        finger_layout = (
            ("Index", -0.024, (0.030, 0.022, 0.018)),
            ("Middle", -0.007, (0.034, 0.024, 0.019)),
            ("Ring", 0.010, (0.031, 0.022, 0.018)),
            ("Little", 0.026, (0.024, 0.018, 0.015)),
        )
        for fname, y_off, (l1, l2, l3) in finger_layout:
            k0 = (wrist_x + sign * 0.042, y_off, 1.380)
            k1 = (k0[0] + sign * l1, y_off, 1.380)
            k2 = (k1[0] + sign * l2, y_off, 1.380)
            k3 = (k2[0] + sign * l3, y_off, 1.380)
            specs.extend([
                (f"{side}{fname}Proximal", hand_bone, k0, k1, False),
                (f"{side}{fname}Intermediate", f"{side}{fname}Proximal", k1, k2, True),
                (f"{side}{fname}Distal", f"{side}{fname}Intermediate", k2, k3, True),
            ])
    return specs


# Secondary physics SpringBone chains matching docs/MINA_VRM_PRODUCTION_SPEC.md
SPRING_CHAIN_DEFS: list[tuple[str, str, list[tuple[float, float, float]], float, float, float, float]] = [
    ("Hair_Bangs_L", "head", [(0.035, -0.088, 1.56), (0.042, -0.098, 1.50), (0.046, -0.102, 1.45)], 1.35, 0.15, 0.50, 0.015),
    ("Hair_Bangs_R", "head", [(-0.035, -0.088, 1.56), (-0.042, -0.098, 1.50), (-0.046, -0.102, 1.45)], 1.35, 0.15, 0.50, 0.015),
    ("Hair_SideLock_L", "head", [(0.085, -0.045, 1.52), (0.102, -0.052, 1.44), (0.112, -0.050, 1.36), (0.116, -0.042, 1.30)], 0.95, 0.28, 0.42, 0.025),
    ("Hair_SideLock_R", "head", [(-0.085, -0.045, 1.52), (-0.102, -0.052, 1.44), (-0.112, -0.050, 1.36), (-0.116, -0.042, 1.30)], 0.95, 0.28, 0.42, 0.025),
    ("Hair_BackBob_L", "head", [(0.065, 0.075, 1.50), (0.078, 0.092, 1.42), (0.085, 0.098, 1.35), (0.088, 0.095, 1.29)], 0.85, 0.30, 0.45, 0.030),
    ("Hair_BackBob_C", "head", [(0.0, 0.088, 1.50), (0.0, 0.104, 1.42), (0.0, 0.108, 1.34), (0.0, 0.104, 1.28)], 0.85, 0.30, 0.45, 0.030),
    ("Hair_BackBob_R", "head", [(-0.065, 0.075, 1.50), (-0.078, 0.092, 1.42), (-0.085, 0.098, 1.35), (-0.088, 0.095, 1.29)], 0.85, 0.30, 0.45, 0.030),
    ("Shorts_Strap_L", "hips", [(0.155, -0.015, 0.78), (0.172, -0.018, 0.71), (0.184, -0.020, 0.64)], 0.75, 0.45, 0.38, 0.020),
    ("Shorts_Strap_R", "hips", [(-0.155, -0.015, 0.78), (-0.172, -0.018, 0.71), (-0.184, -0.020, 0.64)], 0.75, 0.45, 0.38, 0.020),
    ("Jacket_Collar_L", "upperChest", [(0.085, -0.025, 1.38), (0.115, -0.030, 1.42)], 1.50, 0.15, 0.55, 0.020),
    ("Jacket_Collar_R", "upperChest", [(-0.085, -0.025, 1.38), (-0.115, -0.030, 1.42)], 1.50, 0.15, 0.55, 0.020),
]


MINA_MATERIALS: list[tuple[str, tuple[float, float, float, float], float, float]] = [
    ("Mina_Skin", (0.992, 0.878, 0.824, 1.0), 0.0, 0.78),          # #FDE0D2
    ("Mina_EyeIris", (0.055, 0.647, 0.914, 1.0), 0.0, 0.25),       # #0EA5E9
    ("Mina_Hair", (0.729, 0.902, 0.992, 1.0), 0.05, 0.62),         # #BAE6FD
    ("Mina_Jacket", (0.902, 0.984, 0.973, 1.0), 0.15, 0.38),       # #E6FBF8 pearlescent sheen
    ("Mina_InnerTop", (0.118, 0.161, 0.231, 1.0), 0.05, 0.75),     # #1E293B dark navy harness top
    ("Mina_Shorts", (0.973, 0.980, 0.988, 1.0), 0.02, 0.78),       # #F8FAFC white cargo shorts
    ("Mina_Sneakers", (0.980, 0.985, 0.992, 1.0), 0.08, 0.52),     # White + cyan cyber sneakers
    ("Mina_Accessories", (0.133, 0.827, 0.933, 1.0), 0.45, 0.28),  # #22D3EE cyan clips/earring/buckles
]


def detect_repo_root(explicit_root: str | None) -> Path:
    if explicit_root:
        return Path(explicit_root).resolve()
    return Path(__file__).resolve().parents[2]


def ensure_collection(name: str, parent: bpy.types.Collection | None = None) -> bpy.types.Collection:
    col = bpy.data.collections.get(name)
    if col is None:
        col = bpy.data.collections.new(name)
        (parent or bpy.context.scene.collection).children.link(col)
    return col


def configure_scene() -> None:
    scene = bpy.context.scene
    scene.unit_settings.system = "METRIC"
    scene.unit_settings.scale_length = 1.0
    scene.render.fps = 60
    # Standard transform preserves exact anime pastel/cyan colors instead of AgX darkening.
    try:
        scene.view_settings.view_transform = "Standard"
        scene.view_settings.look = "None"
    except Exception:
        pass


def load_reference_guides(repo_root: Path) -> list[str]:
    col = ensure_collection("Mina_Reference_Guides")
    loaded: list[str] = []

    full_path = repo_root / MINA_FULL_REF_REL
    if full_path.is_file():
        img = bpy.data.images.load(str(full_path), check_existing=True)
        existing = bpy.data.objects.get("Mina_FullBody_Reference")
        if existing is not None:
            bpy.data.objects.remove(existing, do_unlink=True)
        empty = bpy.data.objects.new("Mina_FullBody_Reference", None)
        empty.empty_display_type = "IMAGE"
        empty.data = img
        # Character stands from Z = 0 to Z = 1.60 m; image has ~2.5% top/bottom margin in fut_f_cloud.
        empty.empty_display_size = TARGET_HEIGHT_M * 1.055
        empty.location = Vector((0.0, 0.45, TARGET_HEIGHT_M * 0.50))
        empty.rotation_euler = Euler((1.5707963, 0.0, 0.0), "XYZ")
        empty.show_in_front = False
        empty.use_empty_image_alpha = True
        empty.color[3] = 0.65
        empty.hide_render = True
        col.objects.link(empty)
        loaded.append(str(full_path))

    face_path = repo_root / MINA_FACE_REF_REL
    if face_path.is_file():
        img = bpy.data.images.load(str(face_path), check_existing=True)
        existing = bpy.data.objects.get("Mina_Face_Color_Ref")
        if existing is not None:
            bpy.data.objects.remove(existing, do_unlink=True)
        empty = bpy.data.objects.new("Mina_Face_Color_Ref", None)
        empty.empty_display_type = "IMAGE"
        empty.data = img
        empty.empty_display_size = 0.75
        empty.location = Vector((1.15, 0.45, 1.35))
        empty.rotation_euler = Euler((1.5707963, 0.0, 0.0), "XYZ")
        empty.hide_render = True
        col.objects.link(empty)
        loaded.append(str(face_path))

    return loaded


def create_mina_pbr_materials() -> list[str]:
    created: list[str] = []
    for name, rgba, metallic, roughness in MINA_MATERIALS:
        mat = bpy.data.materials.get(name) or bpy.data.materials.new(name=name)
        mat.use_nodes = True
        tree = mat.node_tree
        bsdf = next((n for n in tree.nodes if n.type == "BSDF_PRINCIPLED"), None)
        if bsdf is None:
            bsdf = tree.nodes.new("ShaderNodeBsdfPrincipled")
        bsdf.inputs["Base Color"].default_value = rgba
        if "Metallic" in bsdf.inputs:
            bsdf.inputs["Metallic"].default_value = metallic
        if "Roughness" in bsdf.inputs:
            bsdf.inputs["Roughness"].default_value = roughness
        created.append(name)
    return created


def create_mina_armature() -> bpy.types.Object:
    rig_col = ensure_collection("Mina_Rig")
    existing = bpy.data.objects.get("Mina_Armature")
    if existing is not None:
        bpy.data.objects.remove(existing, do_unlink=True)

    arm_data = bpy.data.armatures.new("Mina_Armature_Data")
    arm_data.display_type = "STICK"
    arm_obj = bpy.data.objects.new("Mina_Armature", arm_data)
    arm_obj.show_in_front = True
    rig_col.objects.link(arm_obj)

    bpy.context.view_layer.objects.active = arm_obj
    bpy.ops.object.mode_set(mode="EDIT")
    eb = arm_data.edit_bones

    all_humanoid = list(BONE_SPECS) + build_finger_specs()
    bone_map: dict[str, bpy.types.EditBone] = {}

    for bname, parent_name, head_xyz, tail_xyz, connected in all_humanoid:
        b = eb.new(bname)
        b.head = Vector(head_xyz)
        b.tail = Vector(tail_xyz)
        b.roll = 0.0
        b.use_deform = True
        if parent_name and parent_name in bone_map:
            b.parent = bone_map[parent_name]
            b.use_connect = connected
        bone_map[bname] = b

    # Add SpringBone joint chains under their anatomical parents.
    for chain_name, parent_name, pts, *_ in SPRING_CHAIN_DEFS:
        prev_bone = bone_map.get(parent_name)
        for idx in range(len(pts) - 1):
            jname = f"{chain_name}_{idx:02d}"
            b = eb.new(jname)
            b.head = Vector(pts[idx])
            b.tail = Vector(pts[idx + 1])
            b.roll = 0.0
            b.use_deform = True
            b.parent = prev_bone
            b.use_connect = idx > 0
            prev_bone = b
        # Terminal tip bone for clean leaf rotation control
        last_pt = Vector(pts[-1])
        prev_pt = Vector(pts[-2])
        tip_dir = (last_pt - prev_pt).normalized() * 0.04
        tip_bone = eb.new(f"{chain_name}_{len(pts) - 1:02d}")
        tip_bone.head = last_pt
        tip_bone.tail = last_pt + tip_dir
        tip_bone.roll = 0.0
        tip_bone.use_deform = True
        tip_bone.parent = prev_bone
        tip_bone.use_connect = True

    bpy.ops.object.mode_set(mode="OBJECT")
    return arm_obj


def configure_vrm1_extension(arm_obj: bpy.types.Object) -> tuple[bool, str]:
    ext = getattr(arm_obj.data, "vrm_addon_extension", None)
    if ext is None:
        return (
            False,
            "VRM Add-on for Blender ('vrm_addon_extension') not detected; armature created cleanly. "
            "Install & enable 'VRM Add-on for Blender' then re-run this script to auto-map VRM 1.0.",
        )

    ext.spec_version = "1.0"
    vrm1 = ext.vrm1

    # 1. Meta
    meta = vrm1.meta
    meta.vrm_name = "Mina"
    meta.version = "1.0"
    if hasattr(meta, "authors") and len(meta.authors) == 0:
        a = meta.authors.add()
        a.value = "Jarvis Avatar Studio"

    # 2. Bind all 55 humanoid bones (exact 1:1 field naming for VRM Add-on)
    human_bones = vrm1.humanoid.human_bones
    all_bone_names = [spec[0] for spec in BONE_SPECS] + [spec[0] for spec in build_finger_specs()]
    for bname in all_bone_names:
        # CamelCase -> snake_case attribute on Vrm1HumanBonesPropertyGroup
        snake = "".join(f"_{c.lower()}" if c.isupper() else c for c in bname)
        prop = getattr(human_bones, snake, None)
        if prop is not None and hasattr(prop, "node"):
            prop.node.bone_name = bname

    # 3. Head & UpperChest spherical SpringBone colliders (keep hair outside face/collar)
    sb1 = ext.spring_bone1
    sb1.colliders.clear()
    head_col = sb1.colliders.add()
    head_col.node.bone_name = "head"
    head_col.shape_type = "SPHERE"
    head_col.shape.sphere.offset = (0.0, 0.0, 0.065)
    head_col.shape.sphere.radius = 0.095

    chest_col = sb1.colliders.add()
    chest_col.node.bone_name = "upperChest"
    chest_col.shape_type = "SPHERE"
    chest_col.shape.sphere.offset = (0.0, 0.0, 0.05)
    chest_col.shape.sphere.radius = 0.115

    col_group = sb1.collider_groups.add()
    col_group.vrm_name = "Mina_Body_Colliders"
    for c in sb1.colliders:
        ref = col_group.colliders.add()
        ref.collider_name = c.name

    # 4. All 11 SpringBone chains
    sb1.springs.clear()
    for chain_name, _, pts, stiffness, gravity, drag, radius in SPRING_CHAIN_DEFS:
        spring = sb1.springs.add()
        spring.vrm_name = chain_name
        for idx in range(len(pts)):
            j = spring.joints.add()
            j.node.bone_name = f"{chain_name}_{idx:02d}"
            j.stiffness = stiffness
            j.gravity_power = gravity
            j.gravity_dir = (0.0, 0.0, -1.0)
            j.drag_force = drag
            j.hit_radius = radius
        cg_ref = spring.collider_groups.add()
        cg_ref.collider_group_name = col_group.vrm_name

    # 5. Bind expression presets if Mina_Face (or Face) already exists
    bind_face_expressions_to_vrm1(arm_obj)

    return True, "VRM 1.0 humanoid (55 bones), colliders (2), and SpringBone chains (11) configured."


def bind_face_expressions_to_vrm1(arm_obj: bpy.types.Object, face_obj_name: str = "Mina_Face") -> int:
    """Adds all 18 VRM shape-key slots onto `Mina_Face` and binds them in VRM 1.0 presets."""
    face_obj = bpy.data.objects.get(face_obj_name) or bpy.data.objects.get("Face")
    if face_obj is None or face_obj.type != "MESH":
        return 0

    if face_obj.data.shape_keys is None:
        face_obj.shape_key_add(name="Basis", from_mix=False)
    for key_name in REQUIRED_SHAPE_KEYS:
        if key_name not in face_obj.data.shape_keys.key_blocks:
            face_obj.shape_key_add(name=key_name, from_mix=False)

    ext = getattr(arm_obj.data, "vrm_addon_extension", None)
    if ext is None:
        return len(REQUIRED_SHAPE_KEYS)

    preset = ext.vrm1.expressions.preset
    bound = 0
    for key_name in REQUIRED_SHAPE_KEYS:
        snake = "".join(f"_{c.lower()}" if c.isupper() else c for c in key_name)
        expr_prop = getattr(preset, snake, None)
        if expr_prop is None:
            continue
        expr_prop.morph_target_binds.clear()
        bind = expr_prop.morph_target_binds.add()
        bind.node.mesh_object_name = face_obj.name
        bind.index = key_name
        bind.weight = 1.0
        bound += 1
    return bound


def main() -> None:
    argv = sys.argv[sys.argv.index("--") + 1 :] if "--" in sys.argv else []
    parser = argparse.ArgumentParser(description="Prepare Blender 4.x scene & 55-bone VRM rig for Mina (f_cloud).")
    parser.add_argument("--project-root", default=None, help="Path to Jarvis repo root")
    parser.add_argument("--save-blend", default=None, help="Optional output .blend file path")
    args = parser.parse_args(argv)

    repo_root = detect_repo_root(args.project_root)
    configure_scene()
    refs = load_reference_guides(repo_root)
    mats = create_mina_pbr_materials()
    arm = create_mina_armature()
    vrm_ok, vrm_msg = configure_vrm1_extension(arm)

    print("=== Jarvis Mina (f_cloud) Blender Setup Summary ===")
    print(f"References loaded: {len(refs)} -> {refs}")
    print(f"PBR Material templates created: {len(mats)} -> {mats}")
    print(f"Armature created: {arm.name} ({len(arm.data.bones)} total bones: 55 VRM + SpringBone chains)")
    print(f"VRM 1.0 Add-on status: {'OK' if vrm_ok else 'MANUAL STEP'} - {vrm_msg}")
    print("Manual Artist Work Required:")
    print("  1. Sculpt/model Mina face ('Mina_Face'), bob hair, jacket, harness top, cargo shorts & sneakers over reference.")
    print("  2. UV unwrap & paint textures into the 8 Mina PBR materials (preserve fut_f_cloud_1798558629928.jpg colors).")
    print("  3. Weight-paint meshes onto Mina_Armature (include all 30 finger bones + SpringBone chains).")
    print("  4. Sculpt all 18 shape keys on Mina_Face (visemes aa/ih/ou/ee/oh, blink/wink/gaze, emotions) & re-run bind.")
    print("  5. Export via scripts/blender/mina_validate_and_export_vrm.py")

    if args.save_blend:
        bpy.ops.wm.save_as_mainfile(filepath=str(Path(args.save_blend).resolve()))
        print(f"Saved Blender workspace: {args.save_blend}")


if __name__ == "__main__":
    main()
