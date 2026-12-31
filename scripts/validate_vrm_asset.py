#!/usr/bin/env python3
"""
Standalone Jarvis VRM / GLB Pre-Import Validator (Pure Python 3 Stdlib).

Validates exported Blender / VRoid Studio `.vrm` or `.glb` character files against
Jarvis's Google Filament 1.75.0 (`gltfio`), `GlbVrmParser`, and `VrmMotionController` contracts
before importing them into `app/src/main/assets/avatars/`.

Usage:
  python3 scripts/validate_vrm_asset.py path/to/f_cloud.vrm
  python3 scripts/validate_vrm_asset.py --manifest
"""

from __future__ import annotations

import argparse
import json
import os
import struct
import sys
from pathlib import Path

GLB_MAGIC = 0x46546C67  # "glTF"
CHUNK_JSON = 0x4E4F534A  # "JSON"

REQUIRED_BONES = {
    "hips", "spine", "chest", "neck", "head",
    "leftUpperArm", "leftLowerArm", "leftHand",
    "rightUpperArm", "rightLowerArm", "rightHand",
    "leftUpperLeg", "leftLowerLeg", "leftFoot",
    "rightUpperLeg", "rightLowerLeg", "rightFoot",
}

RECOMMENDED_BONES = {
    "upperChest", "leftShoulder", "rightShoulder",
    "leftToes", "rightToes", "leftEye", "rightEye", "jaw",
}

FINGER_BONES = {
    f"{side}{finger}{seg}"
    for side in ("left", "right")
    for finger, segs in (
        ("Thumb", ("Metacarpal", "Proximal", "Distal")),
        ("Index", ("Proximal", "Intermediate", "Distal")),
        ("Middle", ("Proximal", "Intermediate", "Distal")),
        ("Ring", ("Proximal", "Intermediate", "Distal")),
        ("Little", ("Proximal", "Intermediate", "Distal")),
    )
    for seg in segs
}

ALL_BONES = REQUIRED_BONES | RECOMMENDED_BONES | FINGER_BONES

BONE_ALIASES = {
    "leftthumbintermediate": "leftThumbProximal",
    "rightthumbintermediate": "rightThumbProximal",
    "mixamorig:hips": "hips",
    "pelvis": "hips",
    "root": "hips",
    "mixamorig:spine": "spine",
    "mixamorig:spine1": "chest",
    "mixamorig:spine2": "upperChest",
    "upper_chest": "upperChest",
    "mixamorig:neck": "neck",
    "mixamorig:head": "head",
    "mixamorig:leftshoulder": "leftShoulder",
    "lclavicle": "leftShoulder",
    "mixamorig:leftarm": "leftUpperArm",
    "lupperarm": "leftUpperArm",
    "mixamorig:leftforearm": "leftLowerArm",
    "llowerarm": "leftLowerArm",
    "mixamorig:lefthand": "leftHand",
    "lhand": "leftHand",
    "mixamorig:rightshoulder": "rightShoulder",
    "rclavicle": "rightShoulder",
    "mixamorig:rightarm": "rightUpperArm",
    "rupperarm": "rightUpperArm",
    "mixamorig:rightforearm": "rightLowerArm",
    "rlowerarm": "rightLowerArm",
    "mixamorig:righthand": "rightHand",
    "rhand": "rightHand",
    "mixamorig:leftupleg": "leftUpperLeg",
    "lupperleg": "leftUpperLeg",
    "lthigh": "leftUpperLeg",
    "mixamorig:leftleg": "leftLowerLeg",
    "llowerleg": "leftLowerLeg",
    "lshin": "leftLowerLeg",
    "mixamorig:leftfoot": "leftFoot",
    "lfoot": "leftFoot",
    "mixamorig:lefttoebase": "leftToes",
    "ltoes": "leftToes",
    "mixamorig:rightupleg": "rightUpperLeg",
    "rupperleg": "rightUpperLeg",
    "rthigh": "rightUpperLeg",
    "mixamorig:rightleg": "rightLowerLeg",
    "rlowerleg": "rightLowerLeg",
    "rshin": "rightLowerLeg",
    "mixamorig:rightfoot": "rightFoot",
    "rfoot": "rightFoot",
    "mixamorig:righttoebase": "rightToes",
    "rtoes": "rightToes",
}

BY_LOWER = {b.lower(): b for b in ALL_BONES}

REQUIRED_VISEMES = ("aa", "ih", "ou", "ee", "oh")
RECOMMENDED_EXPRESSIONS = (
    "blink", "blinkLeft", "blinkRight",
    "lookUp", "lookDown", "lookLeft", "lookRight",
    "neutral", "happy", "angry", "sad", "relaxed", "surprised",
)

EXPR_ALIASES = {
    "aa": "aa", "a": "aa", "mouth_a": "aa", "viseme_aa": "aa",
    "ih": "ih", "i": "ih", "mouth_i": "ih", "viseme_ih": "ih",
    "ou": "ou", "u": "ou", "oo": "ou", "mouth_u": "ou", "viseme_ou": "ou",
    "ee": "ee", "e": "ee", "mouth_e": "ee", "viseme_ee": "ee",
    "oh": "oh", "o": "oh", "mouth_o": "oh", "viseme_oh": "oh",
    "blink": "blink", "blink_all": "blink",
    "blinkleft": "blinkLeft", "blink_l": "blinkLeft", "wink_l": "blinkLeft",
    "blinkright": "blinkRight", "blink_r": "blinkRight", "wink_r": "blinkRight",
    "lookup": "lookUp", "lookdown": "lookDown", "lookleft": "lookLeft", "lookright": "lookRight",
    "neutral": "neutral",
    "happy": "happy", "joy": "happy", "smile": "happy", "fun": "happy",
    "angry": "angry", "mad": "angry",
    "sad": "sad", "sorrow": "sad", "cry": "sad",
    "relaxed": "relaxed", "calm": "relaxed", "なごみ": "relaxed",
    "surprised": "surprised", "surprise": "surprised", "shock": "surprised", "びっくり": "surprised",
}


def map_bone(raw: str) -> str | None:
    if not raw:
        return None
    low = raw.strip().lower()
    if low in BY_LOWER:
        return BY_LOWER[low]
    clean = low.replace("_", "")
    if clean in BONE_ALIASES:
        return BONE_ALIASES[clean]
    for b in ALL_BONES:
        if b.lower().replace("_", "") == clean:
            return b
    return None


def map_expr(raw: str) -> str | None:
    if not raw:
        return None
    return EXPR_ALIASES.get(raw.strip().lower())


def validate_vrm_file(path: Path) -> tuple[bool, list[str], list[str], dict]:
    errors: list[str] = []
    warnings: list[str] = []

    if not path.is_file():
        return False, [f"File not found: {path}"], warnings, {}

    raw = path.read_bytes()
    size_mb = len(raw) / (1024.0 * 1024.0)
    if len(raw) < 20:
        return False, [f"File too small ({len(raw)} bytes)"], warnings, {}

    magic, version, declared_len, chunk_len, chunk_type = struct.unpack_from("<IIIII", raw, 0)
    if magic != GLB_MAGIC:
        return False, ["Invalid GLB header magic (expected 'glTF')."], warnings, {}
    if version != 2:
        return False, [f"Unsupported glTF binary version {version} (expected 2)."], warnings, {}
    if declared_len > len(raw) or declared_len < 20:
        return False, [f"Truncated GLB (declared {declared_len}, actual {len(raw)})."], warnings, {}
    if chunk_type != CHUNK_JSON or chunk_len <= 0 or 20 + chunk_len > len(raw):
        return False, ["Missing or invalid JSON chunk in GLB container."], warnings, {}

    try:
        root = json.loads(raw[20 : 20 + chunk_len].decode("utf-8"))
    except Exception as exc:
        return False, [f"Invalid glTF JSON: {exc}"], warnings, {}

    nodes = root.get("nodes") or []
    raw_names = [str((n or {}).get("name") or "").strip() for n in nodes]
    meshes = root.get("meshes") or []
    materials = root.get("materials") or []
    ext_req = root.get("extensionsRequired") or []
    extensions = root.get("extensions") or {}
    vrm1 = extensions.get("VRMC_vrm")
    vrm0 = extensions.get("VRM")
    vrm1_spring = extensions.get("VRMC_springBone")

    if vrm1 is not None:
        fmt = "VRM 1.0 (VRMC_vrm)"
    elif vrm0 is not None:
        fmt = "VRM 0.x (VRM)"
    else:
        fmt = "GLB 2.0 (Non-VRM)"
        warnings.append("No VRMC_vrm or VRM extension found; standard VRM 1.0 export is recommended.")

    if "KHR_draco_mesh_compression" in ext_req:
        errors.append("KHR_draco_mesh_compression is required; export UNCOMPRESSED for Android Filament gltfio.")

    if not meshes:
        errors.append("glTF contains 0 meshes.")
    if not materials:
        warnings.append("glTF contains 0 materials.")
    else:
        pbr_count = sum(1 for m in materials if isinstance(m, dict) and "pbrMetallicRoughness" in m)
        if pbr_count == 0:
            errors.append("No materials define glTF pbrMetallicRoughness; Filament UbershaderProvider requires PBR baseColor.")
        if len(materials) > 12:
            warnings.append(f"High material count ({len(materials)} > 12 recommended for mobile Android draw calls).")

    # Bone mapping
    bone_map: dict[str, int] = {}
    if isinstance(vrm1, dict):
        human_bones = (vrm1.get("humanoid") or {}).get("humanBones") or {}
        for k, val in human_bones.items():
            b = map_bone(k)
            idx = (val or {}).get("node", -1)
            if b and isinstance(idx, int) and 0 <= idx < len(nodes):
                bone_map[b] = idx
    elif isinstance(vrm0, dict):
        human_list = (vrm0.get("humanoid") or {}).get("humanBones") or []
        uses_vrm0_thumb = any(
            str((entry or {}).get("bone") or "").strip().lower() in ("leftthumbintermediate", "rightthumbintermediate")
            for entry in human_list
        )
        for entry in human_list:
            raw_b = str((entry or {}).get("bone") or "").strip()
            low_b = raw_b.lower()
            if uses_vrm0_thumb and low_b == "leftthumbproximal":
                b = "leftThumbMetacarpal"
            elif uses_vrm0_thumb and low_b == "leftthumbintermediate":
                b = "leftThumbProximal"
            elif uses_vrm0_thumb and low_b == "rightthumbproximal":
                b = "rightThumbMetacarpal"
            elif uses_vrm0_thumb and low_b == "rightthumbintermediate":
                b = "rightThumbProximal"
            else:
                b = map_bone(raw_b)
            idx = (entry or {}).get("node", -1)
            if b and isinstance(idx, int) and 0 <= idx < len(nodes):
                bone_map[b] = idx

    for idx, nname in enumerate(raw_names):
        b = map_bone(nname)
        if b and b not in bone_map:
            bone_map[b] = idx

    missing_req = sorted(REQUIRED_BONES - set(bone_map))
    missing_rec = sorted(RECOMMENDED_BONES - set(bone_map))
    missing_fingers = sorted(FINGER_BONES - set(bone_map))

    if missing_req:
        errors.append(f"Missing required humanoid core bones ({len(missing_req)}): {', '.join(missing_req)}")
    if missing_rec:
        warnings.append(f"Missing recommended bones ({len(missing_rec)}): {', '.join(missing_rec)}")
    if missing_fingers:
        warnings.append(f"Missing finger bones ({len(missing_fingers)}/30); hand gestures will be incomplete: {', '.join(missing_fingers[:8])}...")

    # Check non-uniform scale on humanoid bones
    for bone_name, n_idx in bone_map.items():
        sc = (nodes[n_idx] or {}).get("scale")
        if sc and any(abs(float(v) - 1.0) > 0.02 for v in sc):
            warnings.append(f"Bone '{bone_name}' has non-unit rest scale {sc}; apply scale transforms before export.")

    # Expression bindings
    exprs: set[str] = set()
    referenced_nodes: set[int] = set(bone_map.values())
    if isinstance(vrm1, dict):
        presets = ((vrm1.get("expressions") or {}).get("preset") or {})
        for k, val in presets.items():
            e = map_expr(k)
            binds = (val or {}).get("morphTargetBinds") or []
            if e and binds:
                exprs.add(e)
                for b in binds:
                    ni = (b or {}).get("node", -1)
                    if isinstance(ni, int) and 0 <= ni < len(nodes):
                        referenced_nodes.add(ni)
    elif isinstance(vrm0, dict):
        groups = ((vrm0.get("blendShapeMaster") or {}).get("blendShapeGroups") or [])
        mesh_to_nodes: dict[int, list[int]] = {}
        for ni, node in enumerate(nodes):
            mi = (node or {}).get("mesh", -1)
            if isinstance(mi, int) and mi >= 0:
                mesh_to_nodes.setdefault(mi, []).append(ni)
        for g in groups:
            preset_raw = str((g or {}).get("presetName") or "")
            raw_expr = str((g or {}).get("name") or "") if (not preset_raw or preset_raw.lower() == "unknown") else preset_raw
            e = map_expr(raw_expr)
            binds = (g or {}).get("binds") or []
            if e and (binds or e == "neutral"):
                exprs.add(e)
                for b in binds:
                    mi = (b or {}).get("mesh", -1)
                    for ni in mesh_to_nodes.get(mi, []):
                        referenced_nodes.add(ni)

    # Mesh targetNames fallback
    for mi, m in enumerate(meshes):
        tnames = ((m or {}).get("extras") or {}).get("targetNames") or []
        for t in tnames:
            e = map_expr(str(t))
            if e:
                exprs.add(e)

    missing_visemes = [v for v in REQUIRED_VISEMES if v not in exprs]
    missing_exprs = [e for e in RECOMMENDED_EXPRESSIONS if e not in exprs]
    if missing_visemes:
        warnings.append(f"Missing lip-sync viseme blendshapes: {', '.join(missing_visemes)}")
    if missing_exprs:
        warnings.append(f"Missing expression/blink/gaze blendshapes: {', '.join(missing_exprs)}")

    # SpringBones
    spring_chains = 0
    if isinstance(vrm1_spring, dict):
        for s in vrm1_spring.get("springs") or []:
            joints = [j.get("node", -1) for j in (s or {}).get("joints") or [] if isinstance(j, dict)]
            valid_j = [ni for ni in joints if isinstance(ni, int) and 0 <= ni < len(nodes)]
            if len(valid_j) >= 2:
                spring_chains += 1
                referenced_nodes.update(valid_j)
    elif isinstance(vrm0, dict):
        humanoid_nodes = set(bone_map.values())
        for bg in (vrm0.get("secondaryAnimation") or {}).get("boneGroups") or []:
            bones = [ni for ni in (bg or {}).get("bones") or [] if isinstance(ni, int) and 0 <= ni < len(nodes)]
            visited: set[int] = set()
            for root_ni in bones:
                cur = root_ni
                strand: list[int] = []
                while isinstance(cur, int) and 0 <= cur < len(nodes) and cur not in visited:
                    visited.add(cur)
                    strand.append(cur)
                    nxt = next(
                        (c for c in ((nodes[cur] or {}).get("children") or [])
                         if isinstance(c, int) and 0 <= c < len(nodes) and c not in humanoid_nodes),
                        None,
                    )
                    cur = nxt
                if strand:
                    spring_chains += 1
                    referenced_nodes.update(strand)
    if spring_chains == 0:
        warnings.append("No SpringBone chains found (hair/hoodie/straps will stay rigid).")

    # Filament unique non-empty node name check
    name_counts: dict[str, int] = {}
    for rn in raw_names:
        if rn:
            name_counts[rn] = name_counts.get(rn, 0) + 1
    for ni in sorted(referenced_nodes):
        rn = raw_names[ni]
        if not rn:
            errors.append(f"Referenced node[{ni}] has empty name (Filament getFirstEntityByName requires non-empty unique names).")
        elif name_counts.get(rn, 0) > 1:
            errors.append(f"Referenced node[{ni}] name '{rn}' is duplicated (Filament getFirstEntityByName requires unique names).")

    if size_mb > 20.0:
        warnings.append(f"Model file size is {size_mb:.1f} MB (> 20 MB mobile asset budget).")

    summary = {
        "file": str(path),
        "size_mb": round(size_mb, 2),
        "format": fmt,
        "mapped_bones": len(bone_map),
        "finger_bones": len(FINGER_BONES & set(bone_map)),
        "mapped_expressions": len(exprs),
        "spring_chains": spring_chains,
        "materials": len(materials),
    }
    return len(errors) == 0, errors, warnings, summary


def main() -> int:
    parser = argparse.ArgumentParser(description="Validate Jarvis VRM/GLB character assets.")
    parser.add_argument("files", nargs="*", help="Paths to .vrm / .glb files to validate")
    parser.add_argument("--manifest", action="store_true", help="Inspect app/src/main/assets/avatars/avatar_manifest.json")
    args = parser.parse_args()

    if args.manifest:
        manifest_path = Path("app/src/main/assets/avatars/avatar_manifest.json")
        if not manifest_path.is_file():
            print(f"ERROR: Manifest not found at {manifest_path}", file=sys.stderr)
            return 2
        data = json.loads(manifest_path.read_text(encoding="utf-8"))
        assets_dir = Path("app/src/main/assets")
        print(f"Manifest pilotCharacterId: {data.get('pilotCharacterId')} ({len(data.get('characters', []))} entries)")
        any_invalid = False
        for ch in data.get("characters", []):
            p1 = assets_dir / ch["assetPath"]
            p2 = assets_dir / ch["fallbackAssetPath"]
            target = p1 if p1.is_file() else (p2 if p2.is_file() else None)
            pilot_tag = " [PILOT]" if ch.get("isPilot") else ""
            if target is None:
                print(f"  - {ch['id']} ({ch['name']}){pilot_tag}: MISSING (fallback to 2D cutout; expected {p1})")
            else:
                ok, errs, warns, summary = validate_vrm_file(target)
                status = "VALID" if ok else "INVALID"
                print(f"  - {ch['id']} ({ch['name']}){pilot_tag}: {status} -> {summary}")
                for e in errs:
                    print(f"      ERROR: {e}")
                for w in warns:
                    print(f"      WARN:  {w}")
                if not ok:
                    any_invalid = True
        return 1 if any_invalid else 0

    if not args.files:
        parser.print_help()
        return 2

    exit_code = 0
    for f in args.files:
        ok, errs, warns, summary = validate_vrm_file(Path(f))
        print(f"=== {f} ===")
        print(f"Verdict: {'PASS' if ok else 'FAIL'}")
        if summary:
            print(f"Summary: {json.dumps(summary)}")
        for e in errs:
            print(f"  ERROR: {e}")
        for w in warns:
            print(f"  WARN:  {w}")
        if not ok:
            exit_code = 1
    return exit_code


if __name__ == "__main__":
    raise SystemExit(main())
