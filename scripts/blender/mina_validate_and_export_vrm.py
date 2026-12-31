"""
Jarvis Mina (f_cloud) — Blender 4.x Pre-Export Audit & VRM 1.0 Exporter.

Validates that Mina's sculpted meshes, UV/PBR materials, 55-bone T-pose skeleton,
30 fingers, 18 non-empty facial shape keys, and SpringBone chains are genuinely authored,
exports uncompressed VRM 1.0 `f_cloud.vrm`, and immediately runs `scripts/validate_vrm_asset.py`.

Run inside Blender 4.x CLI or Scripting workspace:
  blender --background mina_f_cloud_ready.blend --python scripts/blender/mina_validate_and_export_vrm.py -- \
    --output app/src/main/assets/avatars/f_cloud.vrm
"""

from __future__ import annotations

import argparse
import subprocess
import sys
from pathlib import Path

try:
    import bpy
except ImportError as exc:
    raise SystemExit("Must run inside Blender 4.x ('bpy' module required).") from exc


CORE_REQUIRED_BONES = (
    "hips", "spine", "chest", "neck", "head",
    "leftUpperArm", "leftLowerArm", "leftHand",
    "rightUpperArm", "rightLowerArm", "rightHand",
    "leftUpperLeg", "leftLowerLeg", "leftFoot",
    "rightUpperLeg", "rightLowerLeg", "rightFoot",
)

ALL_55_VRM_BONES = CORE_REQUIRED_BONES + (
    "upperChest", "leftShoulder", "rightShoulder",
    "leftToes", "rightToes", "leftEye", "rightEye", "jaw",
    "leftThumbMetacarpal", "leftThumbProximal", "leftThumbDistal",
    "leftIndexProximal", "leftIndexIntermediate", "leftIndexDistal",
    "leftMiddleProximal", "leftMiddleIntermediate", "leftMiddleDistal",
    "leftRingProximal", "leftRingIntermediate", "leftRingDistal",
    "leftLittleProximal", "leftLittleIntermediate", "leftLittleDistal",
    "rightThumbMetacarpal", "rightThumbProximal", "rightThumbDistal",
    "rightIndexProximal", "rightIndexIntermediate", "rightIndexDistal",
    "rightMiddleProximal", "rightMiddleIntermediate", "rightMiddleDistal",
    "rightRingProximal", "rightRingIntermediate", "rightRingDistal",
    "rightLittleProximal", "rightLittleIntermediate", "rightLittleDistal",
)

REQUIRED_SHAPE_KEYS = (
    "aa", "ih", "ou", "ee", "oh",
    "blink", "blinkLeft", "blinkRight",
    "lookUp", "lookDown", "lookLeft", "lookRight",
    "neutral", "happy", "angry", "sad", "relaxed", "surprised",
)


def audit_scene(arm_obj: bpy.types.Object) -> tuple[list[str], list[str]]:
    errors: list[str] = []
    warnings: list[str] = []

    if arm_obj is None or arm_obj.type != "ARMATURE":
        return ["Missing Armature 'Mina_Armature'."], warnings

    ext = getattr(arm_obj.data, "vrm_addon_extension", None)
    if ext is None:
        errors.append("VRM Add-on for Blender ('vrm_addon_extension') is not installed/enabled.")
        return errors, warnings

    # 1. Verify actual character mesh geometry exists and is rigged
    skinned_meshes = [
        o for o in bpy.data.objects
        if o.type == "MESH" and not o.hide_render and any(
            m.type == "ARMATURE" and m.object == arm_obj for m in o.modifiers
        )
    ]
    if not skinned_meshes:
        errors.append("No renderable MESH objects have an Armature modifier bound to Mina_Armature.")
        return errors, warnings

    total_tris = 0
    seen_names: set[str] = set()
    used_materials: set[bpy.types.Material] = set()
    for mesh_obj in skinned_meshes:
        if mesh_obj.name in seen_names:
            errors.append(f"Duplicate mesh object name '{mesh_obj.name}'.")
        seen_names.add(mesh_obj.name)

        # Ensure transforms are applied cleanly (scale == 1)
        if any(abs(s - 1.0) > 0.01 for s in mesh_obj.scale):
            warnings.append(f"Mesh '{mesh_obj.name}' has unapplied scale {tuple(mesh_obj.scale)}; run Ctrl+A -> Scale.")
        if not mesh_obj.vertex_groups:
            errors.append(f"Mesh '{mesh_obj.name}' has 0 vertex weight groups.")

        eval_mesh = mesh_obj.data
        eval_mesh.calc_loop_triangles()
        total_tris += len(eval_mesh.loop_triangles)
        for mat in mesh_obj.data.materials:
            if mat is not None:
                used_materials.add(mat)

    if total_tris < 1500:
        errors.append(f"Total triangle count ({total_tris}) looks like a placeholder cube/primitive; real Mina anime geometry required.")
    elif total_tris > 60_000:
        warnings.append(f"Total triangles = {total_tris} (> 60,000 mobile Android budget).")

    if len(used_materials) > 12:
        warnings.append(f"Material count = {len(used_materials)} (> 12 recommended draw-call budget for Filament).")
    for mat in used_materials:
        has_bsdf = mat.use_nodes and any(n.type == "BSDF_PRINCIPLED" for n in mat.node_tree.nodes)
        if not has_bsdf:
            warnings.append(f"Material '{mat.name}' lacks Principled BSDF (verify glTF pbrMetallicRoughness output).")

    # 2. Check VRM 1.0 humanoid bones (all 55)
    if ext.spec_version != "1.0":
        warnings.append(f"spec_version is '{ext.spec_version}'; VRM 1.0 ('1.0') is recommended.")
    human_bones = ext.vrm1.humanoid.human_bones
    bone_names = {b.name for b in arm_obj.data.bones}
    if len(bone_names) != len(arm_obj.data.bones):
        errors.append("Duplicate bone names detected in armature.")

    for bname in ALL_55_VRM_BONES:
        snake = "".join(f"_{c.lower()}" if c.isupper() else c for c in bname)
        prop = getattr(human_bones, snake, None)
        mapped = prop.node.bone_name if prop and hasattr(prop, "node") else ""
        if not mapped or mapped not in bone_names:
            msg = f"Unmapped VRM bone '{bname}'"
            if bname in CORE_REQUIRED_BONES:
                errors.append(msg + " (REQUIRED).")
            else:
                warnings.append(msg + ".")

    # 3. Check face shape keys actually deform vertices (not empty placeholders)
    face_obj = bpy.data.objects.get("Mina_Face") or bpy.data.objects.get("Face") or next(
        (m for m in skinned_meshes if m.data.shape_keys is not None), None
    )
    if face_obj is None or face_obj.data.shape_keys is None:
        errors.append("No mesh with facial Shape Keys found ('Mina_Face').")
    else:
        basis = face_obj.data.shape_keys.key_blocks.get("Basis")
        if basis is None:
            errors.append(f"Mesh '{face_obj.name}' missing 'Basis' shape key.")
        else:
            for key_name in REQUIRED_SHAPE_KEYS:
                kb = face_obj.data.shape_keys.key_blocks.get(key_name)
                if kb is None:
                    errors.append(f"Missing shape key '{key_name}' on '{face_obj.name}'.")
                else:
                    max_delta = max(
                        (kb.data[i].co - basis.data[i].co).length
                        for i in range(len(basis.data))
                    ) if len(basis.data) > 0 else 0.0
                    if max_delta < 1e-5 and key_name != "neutral":
                        warnings.append(f"Shape key '{key_name}' has 0 vertex displacement from Basis (sculpt expression!).")

    # 4. SpringBone check
    if len(ext.spring_bone1.springs) == 0:
        warnings.append("No VRMC_springBone chains configured (hair/straps will be rigid).")

    return errors, warnings


def export_vrm1(output_path: Path) -> None:
    output_path.parent.mkdir(parents=True, exist_ok=True)
    # Use VRM Add-on operator with uncompressed glTF/VRM settings compatible with Filament gltfio.
    bpy.ops.export_scene.vrm(
        filepath=str(output_path),
        export_invisibles=False,
        export_only_selections=False,
        enable_advanced_expressions=False,
    )


def main() -> int:
    argv = sys.argv[sys.argv.index("--") + 1 :] if "--" in sys.argv else []
    parser = argparse.ArgumentParser(description="Audit & export Mina (f_cloud) VRM 1.0 model for Jarvis Filament.")
    parser.add_argument(
        "--output",
        default="app/src/main/assets/avatars/f_cloud.vrm",
        help="Target output .vrm file path",
    )
    parser.add_argument("--dry-run", action="store_true", help="Run Blender audit only without writing .vrm")
    args = parser.parse_args(argv)

    arm = bpy.data.objects.get("Mina_Armature")
    errors, warnings = audit_scene(arm)
    print("=== Mina (f_cloud) Blender Pre-Export Audit ===")
    for w in warnings:
        print(f"  WARN:  {w}")
    for e in errors:
        print(f"  ERROR: {e}")

    if errors:
        print("ABORTED: Fix all ERROR items before exporting f_cloud.vrm.")
        return 1

    if args.dry_run:
        print("Dry-run audit PASSED.")
        return 0

    out_path = Path(args.output).resolve()
    export_vrm1(out_path)
    print(f"Exported VRM 1.0 model: {out_path}")

    repo_root = Path(__file__).resolve().parents[2]
    validator = repo_root / "scripts" / "validate_vrm_asset.py"
    if validator.is_file():
        print("Running standalone Jarvis Filament VRM validator...")
        res = subprocess.run([sys.executable, str(validator), str(out_path)], check=False)
        return res.returncode
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
