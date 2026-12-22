import os
import shutil
import subprocess
import zipfile

PROJ = "/working_dir/c_595419e16b5d0965/artifacts/file_generation/ttl=63d/intermediate/android_src/LiteFerry"
OUT_DIR = "/working_dir/c_595419e16b5d0965/artifacts/file_generation/ttl=63d/output"
KEYSTORE = "/working_dir/c_595419e16b5d0965/artifacts/file_generation/ttl=63d/intermediate/lanshare_persistent.jks"
SDK = "/home/spark/workspace/android-sdk"
BT = f"{SDK}/build-tools/34.0.0"
ANDROID_JAR = f"{SDK}/platforms/android-34/android.jar"

def run(cmd, cwd=PROJ):
    print(">>", " ".join(cmd) if isinstance(cmd, list) else cmd, flush=True)
    res = subprocess.run(cmd, cwd=cwd, shell=isinstance(cmd, str))
    if res.returncode != 0:
        raise RuntimeError(f"Command failed with exit code {res.returncode}: {cmd}")

def build_abi(arch):
    if arch == "32":
        abi = "armeabi-v7a"
        min_api = "21"
        manifest = "AndroidManifest_32bit.xml"
        v1_sign = "true"
        out_apk = os.path.join(PROJ, "LiteFerry_v5.0.0_Legacy_32bit.apk")
    else:
        abi = "arm64-v8a"
        min_api = "26"
        manifest = "AndroidManifest.xml"
        v1_sign = "false"
        out_apk = os.path.join(PROJ, "LiteFerry_v5.0.0.apk")

    build = os.path.join(PROJ, f"build_{abi}")
    if os.path.exists(build):
        shutil.rmtree(build)
    for sub in ["res_flat", "gen", "obj", "dex", f"stage/lib/{abi}"]:
        os.makedirs(os.path.join(build, sub), exist_ok=True)

    run([f"{BT}/aapt2", "compile", "--dir", "res", "-o", f"{build}/res_flat/res.zip"])
    run([
        f"{BT}/aapt2", "link", "-o", f"{build}/base.apk", "-I", ANDROID_JAR,
        "--manifest", manifest, "-A", "assets", "--java", f"{build}/gen",
        "--auto-add-overlay", f"{build}/res_flat/res.zip"
    ])

    java_files = []
    for root_dir in [os.path.join(PROJ, "src"), os.path.join(build, "gen")]:
        for r, _, files in os.walk(root_dir):
            for f in files:
                if f.endswith(".java"):
                    java_files.append(os.path.join(r, f))
    sources_txt = os.path.join(build, "sources.txt")
    with open(sources_txt, "w", encoding="utf-8") as sf:
        sf.write("\n".join(java_files) + "\n")

    libs_dir = os.path.join(PROJ, "libs")
    jars = [os.path.join(libs_dir, f) for f in sorted(os.listdir(libs_dir)) if f.endswith(".jar")]
    cp = ":".join([ANDROID_JAR] + jars)

    run(["javac", "-encoding", "UTF-8", "-source", "1.8", "-target", "1.8",
         "-classpath", cp, "-d", f"{build}/obj", f"@{sources_txt}"])
    run(["jar", "cf", f"{build}/app_classes.jar", "-C", f"{build}/obj", "."])

    run([
        "java", "-cp", f"{BT}/lib/d8.jar", "com.android.tools.r8.R8",
        "--release", "--min-api", min_api, "--lib", ANDROID_JAR,
        "--pg-conf", "proguard-rules.pro", "--output", f"{build}/dex",
        f"{build}/app_classes.jar"
    ] + jars)

    stage = os.path.join(build, "stage")
    with zipfile.ZipFile(f"{build}/base.apk", "r") as zf:
        zf.extractall(stage)
    for f in os.listdir(f"{build}/dex"):
        if f.startswith("classes") and f.endswith(".dex"):
            shutil.copy2(os.path.join(f"{build}/dex", f), os.path.join(stage, f))
    so_src = os.path.join(PROJ, "lib", abi)
    for f in os.listdir(so_src):
        if f.endswith(".so"):
            shutil.copy2(os.path.join(so_src, f), os.path.join(stage, "lib", abi, f))

    ultra = os.path.join(build, "ultra_deflate.zip")
    run(["7z", "a", "-tzip", "-mx=0", ultra, "resources.arsc"], cwd=stage)
    dex_files = [f for f in os.listdir(stage) if f.startswith("classes") and f.endswith(".dex")]
    run(["7z", "a", "-tzip", "-mx=9", "-mfb=258", "-mpass=15", ultra,
         "AndroidManifest.xml", "assets", "lib", "res"] + dex_files, cwd=stage)

    aligned = os.path.join(build, "aligned.apk")
    run([f"{BT}/zipalign", "-f", "4", ultra, aligned])
    run([
        f"{BT}/apksigner", "sign",
        "--ks", KEYSTORE, "--ks-key-alias", "lanshare",
        "--ks-pass", "pass:lanshare123", "--key-pass", "pass:lanshare123",
        "--v1-signing-enabled", v1_sign, "--v2-signing-enabled", "true", "--v3-signing-enabled", "true",
        "--out", out_apk, aligned
    ])
    run([f"{BT}/apksigner", "verify", "--print-certs", out_apk])
    print(f"SUCCESS: {out_apk} ({os.path.getsize(out_apk)/1024/1024:.2f} MB)", flush=True)
    return out_apk

def package_zips(apk64, apk32):
    os.makedirs(OUT_DIR, exist_ok=True)
    zip64 = os.path.join(OUT_DIR, "LiteFerry_v5.0.0_Android.zip")
    with zipfile.ZipFile(zip64, "w", zipfile.ZIP_STORED) as zf:
        zf.write(apk64, "LiteFerry_v5.0.0.apk")
    print(f"Packaged: {zip64} ({os.path.getsize(zip64)/1024/1024:.2f} MB)", flush=True)

    zip32 = os.path.join(OUT_DIR, "LiteFerry_v5.0.0_Legacy_32bit_Android.zip")
    with zipfile.ZipFile(zip32, "w", zipfile.ZIP_STORED) as zf:
        zf.write(apk32, "LiteFerry_v5.0.0_Legacy_32bit.apk")
    print(f"Packaged: {zip32} ({os.path.getsize(zip32)/1024/1024:.2f} MB)", flush=True)

    # Clean temporary build directories before packaging source code
    for d in os.listdir(PROJ):
        if d.startswith("build_") or d.endswith(".apk") or d == "build_all.py":
            p = os.path.join(PROJ, d)
            if os.path.isdir(p):
                shutil.rmtree(p)
            elif os.path.isfile(p) and d.endswith(".apk"):
                os.remove(p)

    zip_src = os.path.join(OUT_DIR, "LiteFerry_v5.0.0_SourceCode.zip")
    skip_dirs = {".git", "build_arm64-v8a", "build_armeabi-v7a", "build_v500", "build_v500_arm32", "build_v600", "build_v700", "build_v701"}
    with zipfile.ZipFile(zip_src, "w", zipfile.ZIP_DEFLATED, compresslevel=6) as zf:
        for r, dirs, files in os.walk(PROJ):
            dirs[:] = [d for d in dirs if d not in skip_dirs and not d.startswith("build_")]
            for f in files:
                if f.endswith(".apk") or f == "build_all.py":
                    continue
                full = os.path.join(r, f)
                rel = os.path.relpath(full, PROJ)
                zf.write(full, os.path.join("LiteFerry", rel))
    print(f"Packaged: {zip_src} ({os.path.getsize(zip_src)/1024/1024:.2f} MB)", flush=True)

if __name__ == "__main__":
    apk64 = build_abi("64")
    apk32 = build_abi("32")
    package_zips(apk64, apk32)
    print("ALL DONE!", flush=True)
