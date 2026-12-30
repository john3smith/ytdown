"""Compile the per-ABI Android tunnel and retain the upstream license texts."""
import os
from pathlib import Path
import shutil
import subprocess
import sys

root = Path(__file__).resolve().parents[1]
abi, output = sys.argv[1], Path(sys.argv[2]).resolve()
arch, triple = {"arm64-v8a": ("arm64", "aarch64"), "x86_64": ("amd64", "x86_64")}[abi]
host = {"win32": "windows", "linux": "linux", "darwin": "darwin"}[sys.platform]
ndk = Path(os.environ.get("ANDROID_NDK_HOME") or root / ".tools/android-sdk/ndk/27.2.12479018")
clang = ndk / "toolchains/llvm/prebuilt" / (host + "-x86_64") / "bin/clang"
if host == "windows":
    clang = clang.with_suffix(".exe")
env = dict(os.environ, GOOS="android", GOARCH=arch, CGO_ENABLED="1", GOWORK="off",
           CC=f'"{clang.as_posix()}" --target={triple}-linux-android24')


def go(*args):
    return subprocess.check_output(["go", *args], cwd=root / "native-vpn", env=env,
                                   creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0)).decode().strip()


lib = output / "jni" / abi / "libappvpn.so"
lib.parent.mkdir(parents=True, exist_ok=True)
go("build", "-mod=readonly", "-trimpath", "-buildvcs=false", "-buildmode=c-shared",
   "-ldflags=-s -w -extldflags=-Wl,-z,max-page-size=16384", "-o", str(lib), ".")
lib.with_suffix(".h").unlink(missing_ok=True)
notices = output / "assets" / "licenses" / "app-vpn"
notices.mkdir(parents=True, exist_ok=True)
modules = {"Go": Path(go("env", "GOROOT"))}
fmt = "{{if .Module}}{{if not .Module.Main}}{{.Module.Path}}|{{.Module.Version}}|{{.Module.Dir}}{{end}}{{end}}"
for line in go("list", "-mod=readonly", "-deps", "-f", fmt, ".").splitlines():
    path, version, folder = line.split("|")
    modules[path.replace("/", "_") + "-" + version] = Path(folder)
for name, folder in modules.items():
    shutil.copyfile(folder / "LICENSE", notices / (name + ".txt"))
    for extra in ("NOTICE", "PATENTS"):
        if (folder / extra).is_file():
            shutil.copyfile(folder / extra, notices / (name + "-" + extra + ".txt"))
