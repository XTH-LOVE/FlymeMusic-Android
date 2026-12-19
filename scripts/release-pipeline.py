#!/usr/bin/env python3
"""Flyme Music 发版流水线：校验 APK -> 生成 version.json -> 按序上传 -> 回核 -> 失败回滚。

口径与 site/_worker.js / App 自更新一致：
- 官网 /version.json 优先读 GitHub Release 资产 version.json
  （version/versionCode/sha256/size/notes，version 须与 tag 一致），
  组装出 apkUrl=<site>/downloads/<apk 资产名> 等字段；
- /downloads/<文件>.apk|mp4|jpg 由 worker 从最新 Release 资产转发。
所以发版顺序是：先建草稿 Release，上传 APK/promo 附件，
最后上传 version.json，再发布并标 Latest（发布即切换点）；
发布后回核官网 /version.json 与下载直链 SHA，不对就自动回滚
（上一版重新标 Latest、新版转回草稿），不让坏清单留在 Latest 上。

安全约定：
- 默认 dry-run：只校验 + 生成 version.json + 打印计划，不上传任何东西；
- 真执行必须同时给 --execute --yes；
- 脚本不含任何密钥：GitHub 操作走本机 gh CLI 已登录账号，
  不读、不打印 token；签名校验只比对证书指纹（公开信息）。
"""

from __future__ import annotations

import argparse
import hashlib
import json
import os
import re
import shutil
import subprocess
import sys
import time
import urllib.request
from pathlib import Path

DEFAULT_REPO = "XTH-LOVE/FlymeMusic-Android"
DEFAULT_SITE = "https://flyme-music-android.pages.dev"
DEFAULT_PACKAGE = "com.xthlove.flymemusic"
# 正式签名证书 SHA-256 指纹（公开信息，2026-12-19 从 0.4.0 release APK
# apksigner --print-certs 实测）。换签名时用 --expected-cert-sha256 覆盖，
# 并同步更新这里；指纹对不上脚本直接拒绝发版（防误发 debug/他人签名包）。
DEFAULT_CERT_SHA256 = (
    "6ed3a396342cde4f74848b0c8704503fe6b977a1ad8def37fb97c891dadeb7bb"
)
NOTES_MAX_CHARS = 4000  # 与 worker validManifest 的 notes 截断一致


def log(step: str, msg: str) -> None:
    print(f"[{time.strftime('%H:%M:%S')}] [{step}] {msg}", flush=True)


def fail(msg: str) -> "SystemExit":
    print(f"\n✗ 失败：{msg}", file=sys.stderr)
    raise SystemExit(1)


def run(cmd: list[str], *, check: bool = True, capture: bool = True,
        env: dict | None = None) -> subprocess.CompletedProcess:
    log("run", " ".join(cmd))
    r = subprocess.run(cmd, capture_output=capture, text=True, env=env)
    if check and r.returncode != 0:
        out = ((r.stdout or "") + (r.stderr or "")).strip()
        fail(f"命令失败（exit {r.returncode}）：{' '.join(cmd)}\n{out[-2000:]}")
    return r


# ---------- 工具发现（aapt2 / apksigner / java） ----------

def find_build_tools(explicit: str | None) -> Path:
    candidates: list[Path] = []
    if explicit:
        candidates.append(Path(explicit).expanduser())
    for env_key in ("ANDROID_HOME", "ANDROID_SDK_ROOT"):
        if os.environ.get(env_key):
            candidates += sorted(
                (Path(os.environ[env_key]) / "build-tools").glob("*"),
                reverse=True,
            )
    candidates += sorted(
        (Path.home() / "workspace/android-sdk/build-tools").glob("*"),
        reverse=True,
    )
    candidates += sorted(
        (Path.home() / "Android/Sdk/build-tools").glob("*"), reverse=True,
    )
    for c in candidates:
        if (c / "aapt2").exists() and (c / "apksigner").exists():
            return c
    if shutil.which("aapt2") and shutil.which("apksigner"):
        return Path(shutil.which("aapt2")).parent
    fail("找不到 aapt2/apksigner：装 Android SDK build-tools，"
         "或用 --build-tools 指定目录（校验不可跳过）")


def java_env() -> dict:
    """apksigner 是 shell 脚本、要 java 在 PATH；本机 JDK 不在 PATH 时补上。"""
    env = dict(os.environ)
    if shutil.which("java", path=env.get("PATH")):
        return env
    homes: list[Path] = []
    if env.get("JAVA_HOME"):
        homes.append(Path(env["JAVA_HOME"]))
    homes += sorted((Path.home() / "workspace/jdk").glob("jdk-17*"), reverse=True)
    homes += sorted((Path.home() / "workspace/jdk").glob("*"), reverse=True)
    homes.append(Path.home() / "workspace/tools/jdk17")
    for h in homes:
        if (h / "bin/java").exists():
            env["PATH"] = f"{h / 'bin'}:{env.get('PATH', '')}"
            env.setdefault("JAVA_HOME", str(h))
            return env
    fail("找不到 java（apksigner 需要）：装 JDK 17+ 或设 JAVA_HOME")
    return env  # unreachable


# ---------- APK 校验 ----------

def sha256_file(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as f:
        for chunk in iter(lambda: f.read(1024 * 1024), b""):
            h.update(chunk)
    return h.hexdigest()


def inspect_apk(apk: Path, tools: Path, env: dict) -> dict:
    badging = run([str(tools / "aapt2"), "dump", "badging", str(apk)],
                  env=env).stdout
    m = re.search(
        r"package: name='([^']+)' versionCode='(\d+)' versionName='([^']+)'",
        badging,
    )
    if not m:
        fail("aapt2 读不出包名/版本，APK 可能损坏")
    package, version_code, version_name = m.group(1), int(m.group(2)), m.group(3)
    native = re.search(r"native-code: (.+)", badging)
    abis = re.findall(r"'([^']+)'", native.group(1)) if native else []

    certs = run(
        [str(tools / "apksigner"), "verify", "--print-certs", "--verbose",
         str(apk)],
        env=env,
    ).stdout
    if "Verifies" not in certs:
        fail("apksigner 校验未通过（签名损坏/未签名）")
    schemes = {
        s: (f"Verified using {s} scheme" in certs and
            re.search(rf"Verified using {re.escape(s)} scheme[^:]*: true", certs)
            is not None)
        for s in ("v2", "v3", "v3.1", "v4")
    }
    if not any(schemes.values()):
        fail(f"APK 没有 v2+ 签名方案（{schemes}），拒绝发版")
    signers = re.findall(
        r"Signer #\d+ certificate SHA-256 digest: ([0-9a-fA-F]+)", certs)
    if not signers:
        fail("apksigner 读不出签名证书指纹")
    return {
        "package": package,
        "version_code": version_code,
        "version_name": version_name,
        "abis": abis,
        "schemes": schemes,
        "cert_sha256": [s.lower() for s in signers],
        "sha256": sha256_file(apk),
        "size": apk.stat().st_size,
    }


def normalize_fingerprint(s: str) -> str:
    return re.sub(r"[^0-9a-f]", "", s.lower())


# ---------- GitHub / 官网读写（gh CLI + 公开 HTTP，不碰 token） ----------

def gh_json(args: list[str]) -> object | None:
    r = run(["gh", *args], check=False)
    if r.returncode != 0:
        return None
    try:
        return json.loads(r.stdout)
    except json.JSONDecodeError:
        return None


def release_info(repo: str, tag: str) -> dict | None:
    """取某 tag 的 Release（含草稿）；不存在返回 None。"""
    data = gh_json(["api", f"repos/{repo}/releases/tags/{tag}"])
    return data if isinstance(data, dict) and data.get("id") else None


def latest_release(repo: str) -> dict | None:
    data = gh_json(["api", f"repos/{repo}/releases/latest"])
    return data if isinstance(data, dict) and data.get("id") else None


def asset_digest(release: dict, name: str) -> tuple[str, int] | None:
    for a in release.get("assets", []):
        if a.get("name") == name:
            digest = str(a.get("digest") or "")
            sha = digest.removeprefix("sha256:").lower() \
                if digest.startswith("sha256:") else ""
            return sha, int(a.get("size") or 0)
    return None


def http_get_json(url: str, timeout: int = 20) -> dict | None:
    try:
        req = urllib.request.Request(
            url, headers={"User-Agent": "flyme-release-pipeline"})
        with urllib.request.urlopen(req, timeout=timeout) as resp:
            return json.loads(resp.read().decode("utf-8"))
    except Exception:
        return None


def http_sha256(url: str, timeout: int = 300) -> str:
    """流式下载算 SHA-256（下载直链回核用，不落盘）。"""
    h = hashlib.sha256()
    req = urllib.request.Request(
        url, headers={"User-Agent": "flyme-release-pipeline"})
    with urllib.request.urlopen(req, timeout=timeout) as resp:
        while True:
            chunk = resp.read(1024 * 1024)
            if not chunk:
                break
            h.update(chunk)
    return h.hexdigest()


def poll_site_version(site: str, want_version: str, want_sha: str,
                      timeout_s: int) -> dict:
    """轮询官网 /version.json 直到切到目标版本+SHA（worker 有约 5 分钟缓存）。"""
    deadline = time.time() + timeout_s
    last: dict | None = None
    while True:
        last = http_get_json(f"{site}/version.json?t={int(time.time())}")
        if last and str(last.get("version", "")).lstrip("v") == want_version \
                and str(last.get("sha256", "")).lower() == want_sha:
            return last
        if time.time() >= deadline:
            fail(f"官网 /version.json 在 {timeout_s}s 内没切到 "
                 f"{want_version}/{want_sha[:12]}…，最后看到：{last}")
        log("verify", f"官网清单还没切过来（当前 {last and last.get('version')}），"
                      "15s 后再查（worker 缓存约 5 分钟）")
        time.sleep(15)


# ---------- 回滚 ----------

def rollback(repo: str, site: str, bad_tag: str, prev_tag: str | None,
             prev_version: str | None, prev_sha: str | None,
             verify_timeout: int) -> None:
    """把 Latest 切回上一版、新版转草稿，并回核官网清单恢复。

    注意：不要把旧 version.json 传到新版 Release 上——worker 会因
    version 与 tag 不一致回 503；正确回滚是切 Latest 指针。
    """
    log("rollback", f"开始回滚：{bad_tag} 撤下 Latest"
                    + (f"，恢复 {prev_tag}" if prev_tag else "（无上一版）"))
    if prev_tag:
        run(["gh", "release", "edit", prev_tag, "-R", repo, "--latest"])
    # 新版转草稿（撤下公开）；先切 Latest 再转草稿，中间不出现无 Latest 空窗
    r = run(["gh", "release", "edit", bad_tag, "-R", repo, "--draft=true"],
            check=False)
    if r.returncode != 0:
        log("rollback", "新版转草稿失败（可能已是草稿/权限问题），"
                        "请手动到 GitHub 把它转草稿或删掉")
    if prev_tag and prev_version and prev_sha:
        poll_site_version(site, prev_version, prev_sha, verify_timeout)
        log("rollback", f"官网清单已恢复到 {prev_version}，回滚完成")
    else:
        log("rollback", "无上一版可恢复：官网将回落静态 version.json，"
                        "请手动确认官网与自更新状态")


# ---------- 主流程 ----------

def main() -> int:
    ap = argparse.ArgumentParser(
        description="Flyme Music 发版流水线（默认 dry-run）")
    ap.add_argument("--apk", help="release APK 路径")
    ap.add_argument("--notes-file", help="更新说明 Markdown 文件（Release body 与 version.json notes 共用）")
    ap.add_argument("--notes", default="", help="更新说明文本（与 --notes-file 二选一）")
    ap.add_argument("--promo", help="宣传片 mp4（资产名固定 promo.mp4）")
    ap.add_argument("--poster", help="宣传片封面 jpg（资产名固定 promo-poster.jpg）")
    ap.add_argument("--repo", default=DEFAULT_REPO)
    ap.add_argument("--site", default=DEFAULT_SITE)
    ap.add_argument("--tag", help="Release tag，默认 v<versionName>")
    ap.add_argument("--title", help="Release 标题，默认 Flyme Music <versionName>")
    ap.add_argument("--expected-package", default=DEFAULT_PACKAGE)
    ap.add_argument("--expected-cert-sha256",
                    default=os.environ.get("FLYME_EXPECTED_CERT_SHA256",
                                           DEFAULT_CERT_SHA256),
                    help="期望签名证书 SHA-256 指纹（公开信息）")
    ap.add_argument("--expected-version", help="期望 versionName（与 APK 内不一致即失败）")
    ap.add_argument("--expected-version-code", type=int,
                    help="期望 versionCode（与 APK 内不一致即失败）")
    ap.add_argument("--build-tools", help="Android build-tools 目录")
    ap.add_argument("--out-dir",
                    help="version.json 等产物目录，默认 build/release-pipeline/<tag>")
    ap.add_argument("--execute", action="store_true",
                    help="真执行上传/发布（还须 --yes）")
    ap.add_argument("--yes", action="store_true", help="确认真执行")
    ap.add_argument("--no-auto-rollback", action="store_true",
                    help="发布后回核失败时不自动回滚（默认自动回滚）")
    ap.add_argument("--skip-download-verify", action="store_true",
                    help="跳过下载直链整包 SHA 回核（默认整包下载回核）")
    ap.add_argument("--verify-timeout", type=int, default=420,
                    help="等官网清单切换的秒数（默认 420，worker 缓存约 300）")
    ap.add_argument("--rollback", action="store_true",
                    help="只做回滚：--tag 为要撤下的版本，--previous-tag 为恢复目标")
    ap.add_argument("--previous-tag", help="回滚恢复的上一版 tag")
    args = ap.parse_args()

    site = args.site.rstrip("/")

    # ---- 独立回滚模式 ----
    if args.rollback:
        if not (args.execute and args.yes):
            fail("回滚是真操作，必须同时给 --execute --yes")
        if not args.tag:
            fail("回滚模式须给 --tag（要撤下的版本）")
        prev_version = prev_sha = None
        if args.previous_tag:
            prev = release_info(args.repo, args.previous_tag)
            if not prev:
                fail(f"找不到上一版 Release {args.previous_tag}")
            prev_version = args.previous_tag.lstrip("v")
            for a in prev.get("assets", []):
                if str(a.get("name", "")).endswith(".apk"):
                    d = str(a.get("digest") or "")
                    prev_sha = d.removeprefix("sha256:").lower() \
                        if d.startswith("sha256:") else None
        rollback(args.repo, site, args.tag, args.previous_tag,
                 prev_version, prev_sha, args.verify_timeout)
        return 0

    if args.execute and not args.yes:
        fail("--execute 必须同时给 --yes（防误发）；不给 --execute 就是 dry-run")
    if not args.apk:
        ap.error("--apk 必填（回滚模式除外）")
    apk = Path(args.apk).expanduser()
    if not apk.is_file():
        fail(f"APK 不存在：{apk}")
    if apk.suffix.lower() != ".apk":
        fail("APK 文件须以 .apk 结尾")

    notes = ""
    if args.notes_file:
        notes = Path(args.notes_file).expanduser().read_text(encoding="utf-8")
    elif args.notes:
        notes = args.notes
    notes = notes.strip()
    if not notes:
        fail("更新说明为空：给 --notes-file 或 --notes（用户在更新弹窗里看的就是它）")
    if len(notes) > NOTES_MAX_CHARS:
        log("warn", f"更新说明 {len(notes)} 字超过 worker 上限 "
                    f"{NOTES_MAX_CHARS}，version.json 里会被截断；"
                    "Release body 保留全文")

    # ---- 1) APK 校验：包名 / 版本 / 签名指纹 / SHA ----
    tools = find_build_tools(args.build_tools)
    env = java_env()
    info = inspect_apk(apk, tools, env)
    log("apk", f"包名 {info['package']} · versionName {info['version_name']} · "
               f"versionCode {info['version_code']} · ABI {info['abis'] or '无原生库'}")
    log("apk", f"大小 {info['size']} 字节 · SHA-256 {info['sha256']}")
    log("apk", f"签名方案 {info['schemes']} · 证书指纹 {info['cert_sha256']}")
    if info["package"] != args.expected_package:
        fail(f"包名不符：APK 是 {info['package']}，期望 {args.expected_package}")
    if args.expected_version and \
            info["version_name"].lstrip("v") != args.expected_version.lstrip("v"):
        fail(f"versionName 不符：APK 是 {info['version_name']}，"
             f"期望 {args.expected_version}")
    if args.expected_version_code and \
            info["version_code"] != args.expected_version_code:
        fail(f"versionCode 不符：APK 是 {info['version_code']}，"
             f"期望 {args.expected_version_code}")
    # worker validManifest 只认 x.y.z：带后缀的版本号发上去官网会 503
    if not re.fullmatch(r"\d+\.\d+\.\d+", info["version_name"]):
        fail(f"versionName {info['version_name']} 不是 x.y.z 格式，"
             "官网 worker 会拒绝该清单；请改版本号再发")
    expected_cert = normalize_fingerprint(args.expected_cert_sha256)
    if expected_cert not in info["cert_sha256"]:
        fail("签名证书指纹与期望不一致，拒绝发版（防误发 debug/他人签名包）。\n"
             f"  APK 证书：{info['cert_sha256']}\n  期望：{expected_cert}\n"
             "  确属换签名时用 --expected-cert-sha256 显式指定新指纹")
    log("apk", "✓ 包名/版本/签名指纹校验通过")

    version = info["version_name"]
    tag = args.tag or f"v{version}"
    if tag.lstrip("v") != version:
        fail(f"tag {tag} 与 versionName {version} 不一致，"
             "worker 会因清单与 tag 不符回 503")
    title = args.title or f"Flyme Music {version}"
    apk_asset = apk.name
    if apk_asset != f"FlymeMusic-{version}-release.apk":
        log("warn", f"APK 文件名 {apk_asset} 不是惯例 "
                    f"FlymeMusic-{version}-release.apk，"
                    "官网下载直链将使用现文件名")

    # promo 资产名固定（worker /downloads 只转发 apk/mp4/jpg 且官网写死名字）
    extra_assets: list[tuple[Path, str]] = []
    if args.promo:
        p = Path(args.promo).expanduser()
        if not p.is_file() or p.suffix.lower() != ".mp4":
            fail(f"宣传片不存在或不是 mp4：{p}")
        extra_assets.append((p, "promo.mp4"))
    if args.poster:
        p = Path(args.poster).expanduser()
        if not p.is_file() or p.suffix.lower() not in (".jpg", ".jpeg"):
            fail(f"宣传封面不存在或不是 jpg：{p}")
        extra_assets.append((p, "promo-poster.jpg"))

    # ---- 2) 生成 version.json（与 worker/App 口径一致） ----
    manifest = {
        "apkUrl": f"{site}/downloads/{apk_asset}",
        "downloads": [
            f"{site}/downloads/{apk_asset}",
            f"https://github.com/{args.repo}/releases/download/{tag}/{apk_asset}",
        ],
        "notes": notes[:NOTES_MAX_CHARS],
        "pageUrl": f"{site}/",
        "sha256": info["sha256"],
        "size": info["size"],
        "version": version,
        "versionCode": info["version_code"],
    }
    out_dir = Path(args.out_dir).expanduser() if args.out_dir else \
        Path("build/release-pipeline") / tag
    # 绝不直接覆盖 site/version.json：官网清单由 worker 从 Release
    # 资产组装，静态文件只是兜底，要改走 git 提交单独审
    if out_dir.resolve() == (Path.cwd() / "site").resolve():
        fail("--out-dir 不能指向 site/（不直接覆盖静态 version.json）")
    out_dir.mkdir(parents=True, exist_ok=True)
    manifest_path = out_dir / "version.json"
    manifest_path.write_text(
        json.dumps(manifest, ensure_ascii=False, indent=2, sort_keys=True)
        + "\n",
        encoding="utf-8",
    )
    notes_path = out_dir / "release-notes.md"
    notes_path.write_text(notes + "\n", encoding="utf-8")
    # promo 暂存为固定资产名（gh upload 用文件 basename 作资产名）
    staged_extras: list[Path] = []
    for src, asset_name in extra_assets:
        dst = out_dir / asset_name
        if src.resolve() != dst.resolve():
            shutil.copyfile(src, dst)
        staged_extras.append(dst)
    log("manifest", f"version.json 已生成：{manifest_path}")
    print(json.dumps(manifest, ensure_ascii=False, indent=2, sort_keys=True))

    plan = [
        f"1. 记录当前 Latest（回滚目标）与官网清单快照",
        f"2. 建草稿 Release {tag}（已存在草稿则复用；已公开则中止）",
        f"3. 先上传附件：{apk_asset}"
        + ("".join(f"、{p.name}" for p in staged_extras)),
        f"4. 核对 GitHub 资产 digest/size 与本地一致",
        f"5. 最后上传 version.json（切换清单）",
        f"6. 发布草稿并标 Latest（官网 worker 随即跟随）",
        f"7. 回核官网 /version.json 切到 {version} 且 SHA 一致",
        f"8. 回核下载直链 {site}/downloads/{apk_asset} 整包 SHA"
        + ("（已跳过）" if args.skip_download_verify else ""),
        f"9. 任一步回核失败：自动回滚（上一版标回 Latest、新版转草稿）"
        + ("（已禁用）" if args.no_auto_rollback else ""),
    ]
    log("plan", "发版计划：\n  " + "\n  ".join(plan))

    if not args.execute:
        log("dry-run", "dry-run 完成：未上传任何东西。"
                       "真执行加 --execute --yes")
        return 0

    # ---- 3) 真执行 ----
    if not shutil.which("gh"):
        fail("找不到 gh CLI（真执行靠它上传，不在脚本里放 token）")
    auth = run(["gh", "auth", "status"], check=False)
    if auth.returncode != 0:
        fail("gh 未登录：先 gh auth login（脚本不处理 token）")

    prev = latest_release(args.repo)
    prev_tag = prev.get("tag_name") if prev else None
    prev_version = prev_tag.lstrip("v") if prev_tag else None
    prev_sha = None
    if prev:
        for a in prev.get("assets", []):
            if str(a.get("name", "")).endswith(".apk"):
                d = str(a.get("digest") or "")
                prev_sha = d.removeprefix("sha256:").lower() \
                    if d.startswith("sha256:") else None
    site_before = http_get_json(f"{site}/version.json")
    (out_dir / "rollback-info.json").write_text(json.dumps({
        "new_tag": tag, "prev_tag": prev_tag,
        "prev_version": prev_version, "prev_sha256": prev_sha,
        "site_version_before": site_before,
    }, ensure_ascii=False, indent=2), encoding="utf-8")
    log("prev", f"当前 Latest：{prev_tag or '无'}；官网清单："
                f"{site_before and site_before.get('version')}")
    if prev_tag == tag:
        fail(f"{tag} 已经是 Latest：同版本重发请先手动撤下或升版本号，"
             "脚本不覆盖已发布版本")

    existing = release_info(args.repo, tag)
    published = False
    try:
        if existing:
            if not existing.get("draft"):
                fail(f"Release {tag} 已公开（非草稿），脚本不覆盖；"
                     "要重发请先手动转草稿/删除")
            log("release", f"复用已有草稿 Release {tag}")
            run(["gh", "release", "edit", tag, "-R", args.repo,
                 "--title", title, "--notes-file", str(notes_path)])
        else:
            run(["gh", "release", "create", tag, "-R", args.repo,
                 "--draft", "--title", title,
                 "--notes-file", str(notes_path)])

        # 附件先行（APK + promo），version.json 最后
        upload_files = [str(apk)] + [str(p) for p in staged_extras]
        run(["gh", "release", "upload", tag, "-R", args.repo,
             "--clobber", *upload_files])
        rel = release_info(args.repo, tag)
        got = asset_digest(rel or {}, apk_asset)
        if not got:
            fail(f"上传后 Release 里找不到资产 {apk_asset}")
        got_sha, got_size = got
        if got_size != info["size"]:
            fail(f"GitHub 资产大小 {got_size} 与本地 {info['size']} 不一致")
        if got_sha and got_sha != info["sha256"]:
            fail(f"GitHub 资产 digest {got_sha} 与本地 SHA 不一致")
        log("upload", "✓ APK 资产大小/digest 与本地一致")

        run(["gh", "release", "upload", tag, "-R", args.repo,
             "--clobber", str(manifest_path)])
        log("upload", "✓ version.json 已最后上传")

        # 发布即切换：官网 worker 的 latestRelease 随即指向新版
        run(["gh", "release", "edit", tag, "-R", args.repo,
             "--draft=false", "--latest"])
        published = True
        log("publish", f"✓ {tag} 已发布并标 Latest，开始回核")

        poll_site_version(site, version, info["sha256"],
                          args.verify_timeout)
        log("verify", "✓ 官网 /version.json 已切到新版且 SHA 一致")
        if not args.skip_download_verify:
            direct_sha = http_sha256(f"{site}/downloads/{apk_asset}")
            if direct_sha != info["sha256"]:
                fail(f"下载直链 SHA {direct_sha} 与本地不一致")
            log("verify", "✓ 下载直链整包 SHA 一致")
    except SystemExit:
        if published and not args.no_auto_rollback:
            log("rollback", "发布后回核失败，自动回滚…")
            try:
                rollback(args.repo, site, tag, prev_tag, prev_version,
                         prev_sha, args.verify_timeout)
            except SystemExit:
                log("rollback", "自动回滚也失败了！请手动执行：\n"
                                f"  gh release edit {prev_tag} -R {args.repo} --latest\n"
                                f"  gh release edit {tag} -R {args.repo} --draft=true")
        elif not published:
            log("hint", f"尚未发布：草稿 Release {tag} 留着可续跑本脚本，"
                        "或手动删除；官网与用户不受影响")
        raise

    log("done", f"✓ 发版完成：{tag} · 官网 {site}/ · "
                f"下载 {site}/downloads/{apk_asset}")
    log("done", "提醒：site/version.json 静态兜底仍是旧版（worker 正常时"
                "不影响）；有空把新 version.json 同步进 site/ 并提交，"
                "worker 挂时兜底才跟得上")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
