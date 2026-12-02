#!/usr/bin/env python3
"""同步 Android APK 与 Xposed 模块的发版版本。"""

import argparse
import re
import sys
from pathlib import Path


ROOT = Path(__file__).resolve().parent
VERSION = r"(?:0|[1-9][0-9]*)(?:\.(?:0|[1-9][0-9]*)){2}"


def version(value):
    if not re.fullmatch(VERSION, value):
        raise argparse.ArgumentTypeError("expected a version such as 1.0.10")
    return value


def version_key(value):
    return tuple(map(int, value.split(".")))


def replace_once(text, pattern, replacement, path):
    result, count = re.subn(pattern, replacement, text, flags=re.MULTILINE)
    if count != 1:
        raise ValueError(f"{path}: expected one matching version field, found {count}")
    return result


def main():
    parser = argparse.ArgumentParser(
        description=__doc__,
        formatter_class=argparse.RawDescriptionHelpFormatter,
        epilog="""示例
  python3 bump_version.py 1.0.10 11
  python3 bump_version.py 1.0.10 11 --bili 6.4.0 6.10.0
  python3 bump_version.py 1.0.10 11 --bili 6.4.0 6.10.0 --dry-run
""",
        add_help=False,
    )
    parser.add_argument("-h", "--help", action="help", help="显示用法并退出")
    parser.add_argument("version", metavar="VERSION", type=version,
                        help="插件版本名，例如 1.0.10")
    parser.add_argument("code", metavar="CODE", type=int,
                        help="Android versionCode，例如 11。发布新版本时必须递增")
    parser.add_argument("--bili", metavar=("MIN", "MAX"), nargs=2, type=version,
                        help="同时更新已验证的哔哩哔哩国际版版本范围")
    parser.add_argument("--dry-run", action="store_true", help="预览会修改的文件")
    if len(sys.argv) == 1:
        parser.print_help()
        return
    args = parser.parse_args()
    if not 1 <= args.code <= 2_100_000_000:
        parser.error("version code must be between 1 and 2100000000")
    if args.bili and version_key(args.bili[0]) > version_key(args.bili[1]):
        parser.error("the minimum BiliIntl version must not exceed the maximum")

    gradle = Path("app/build.gradle.kts")
    module = Path("app/src/main/resources/META-INF/xposed/module.prop")
    code_field = r"^(\s*versionCode\s*=\s*)([0-9]+)(\s*)$"
    name_field = rf'^(\s*versionName\s*=\s*")({VERSION})("\s*)$'
    edits = {
        gradle: [(code_field, str(args.code)), (name_field, args.version)],
        module: [(rf"^(version=)({VERSION})()$", args.version),
                 (r"^(versionCode=)([0-9]+)()$", str(args.code))],
    }
    if args.bili:
        minimum, maximum = args.bili
        version_range = f"{minimum} ~ {maximum}"
        ui = Path("app/src/main/java/me/bili/unrestrict/ui/EnhanceSettingsScreen.kt")
        manifest = Path("app/src/main/AndroidManifest.xml")
        edits[ui] = [(rf'(Text\("已验证版本: )({VERSION} ~ {VERSION})(")', version_range)]
        edits[Path("README.md")] = [(rf"^(已验证版本：)({VERSION} ~ {VERSION})()$", version_range)]
        minimum_field = (rf"(专为哔哩哔哩海外版（)({VERSION})(\+）)", minimum)
        edits[module].append(minimum_field)
        edits[manifest] = [minimum_field]

    changes = {}
    try:
        for path, fields in edits.items():
            original = (ROOT / path).read_text(encoding="utf-8")
            updated = original
            for pattern, value in fields:
                updated = replace_once(
                    updated, pattern, lambda m: m[1] + value + m[3], path,
                )
            if path == gradle:
                current_code = int(re.search(code_field, original, re.MULTILINE)[2])
                current_version = re.search(name_field, original, re.MULTILINE)[2]
                if args.code < current_code or (
                    args.version != current_version and args.code == current_code
                ):
                    raise ValueError(f"a new plugin version needs a code greater than {current_code}")
                if version_key(args.version) < version_key(current_version):
                    raise ValueError(f"plugin version must not be lower than {current_version}")
            if updated != original:
                changes[path] = updated
    except (OSError, ValueError) as error:
        parser.error(str(error))

    for path, updated in changes.items():
        if not args.dry_run:
            (ROOT / path).write_text(updated, encoding="utf-8")
        print(f"{'Would update' if args.dry_run else 'Updated'} {path}")
    if not changes:
        print("Versions are already synchronized.")


if __name__ == "__main__":
    main()
