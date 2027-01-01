"""检查解压后的两个 Android AAR 是否直接调用低版本系统缺少的集合方法。"""
import argparse
from pathlib import Path
import re
import subprocess
from tempfile import TemporaryDirectory
from zipfile import ZipFile


# compileSdk 35 起，同名 Java 成员可抢先于 Kotlin 扩展解析。检查实际指令，避免误报 ArrayDeque。
METHODS = ("removeLast", "removeFirst", "addLast", "addFirst", "getFirst", "getLast", "reversed")
CALL = re.compile(r"// (?:InterfaceMethod|Method) java/util/(?:List|ArrayList|LinkedHashSet|LinkedHashMap)\.("
                  + "|".join(METHODS) + r"):")


def check_aar(aar: Path, directory: Path) -> list[str]:
    jar = directory / "classes.jar"
    with ZipFile(aar) as archive:
        jar.write_bytes(archive.read("classes.jar"))
    with ZipFile(jar) as classes:
        names = [name for name in classes.namelist() if name.endswith(".class")]
        if not names:
            raise ValueError(f"{aar.name} 缺少类文件")
        candidates = []
        for name in names:
            data = classes.read(name)
            if any(method.encode() in data for method in METHODS):
                candidates.append(name[:-6].replace("/", "."))
    errors = []
    for start in range(0, len(candidates), 64):
        result = subprocess.run(
            ["javap", "-classpath", str(jar), "-p", "-c", *candidates[start:start + 64]],
            check=True, capture_output=True, text=True,
        )
        source = aar.name
        for line in result.stdout.splitlines():
            if line.startswith("Compiled from"):
                source = line
            if CALL.search(line):
                errors.append(f"{aar.name} {source} {line.strip()}")
    print(f"{aar.name} 检查 {len(names)} 个类，发现 {len(errors)} 处不兼容调用")
    return errors


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("sdk", type=Path, help="解压后的 SDK 根目录")
    root = parser.parse_args().sdk / "repository/dev/composeepub"
    errors = []
    with TemporaryDirectory() as directory:
        for module in ("epubflux-engine-android", "epub-compose-android"):
            packages = list((root / module).glob("*/*.aar"))
            if len(packages) != 1:
                parser.error(f"应当恰有一个 {module} 的 AAR，实际为 {len(packages)} 个")
            errors.extend(check_aar(packages[0], Path(directory)))
    if errors:
        raise SystemExit("\n".join(errors))


if __name__ == "__main__":
    main()
