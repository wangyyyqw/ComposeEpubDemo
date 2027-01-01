"""校验 SDK 接入版本。打包后另用隔离副本验证交付失败路径。"""

from hashlib import sha256
from io import BytesIO
from pathlib import Path
import re
import shutil
import subprocess
import tempfile
import unittest
from zipfile import ZipFile

ROOT = Path(__file__).resolve().parents[1]
VERSION = (ROOT / "sdk/version.txt").read_text().strip()
ARCHIVE = ROOT / "build/distributions" / f"compose-epub-{VERSION}.zip"


class SdkVersionTest(unittest.TestCase):
    def test_接入坐标与版本文件一致(self):
        for guide in ("README.md", "sdk/README.md", "docs/快速接入.md"):
            text = (ROOT / guide).read_text(encoding="utf-8")
            for library in ("epubflux-engine", "epub-compose"):
                versions = re.findall(fr'dev\.composeepub:{library}:([^"]+)"', text)
                expected = [VERSION, VERSION + "-SNAPSHOT"] if guide == "README.md" else [VERSION]
                self.assertEqual(expected, versions, guide)
            self.assertIn(f"libs/compose-epub-{VERSION}/", text)
        self.assertIn(f"本文适用于 `{VERSION}`", (ROOT / "docs/API使用指南.md").read_text(encoding="utf-8"))
        self.assertIn(f"## {VERSION}（", (ROOT / "CHANGELOG.md").read_text(encoding="utf-8"))

    def test_随包项目选择对应库和解压仓库(self):
        for name, lib in (("engine", "epubflux-engine"), ("compose-reader", "epub-compose")):
            props = ROOT / "sdk/examples" / name / "gradle.properties"
            self.assertIn(f"epubLibrary={lib}", props.read_text().splitlines())
        props = ROOT / "sdk/consumer/gradle.properties"
        self.assertIn("epubSdk=../..", props.read_text(encoding="utf-8").splitlines())


@unittest.skipUnless(ARCHIVE.is_file(), "需先运行 packageEpubSdk 生成本机候选包")
class SdkDeliveryTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        for path in ("sdk/version.txt", "build.gradle.kts", "settings.gradle.kts", "gradle.properties"):
            (self.root / path).parent.mkdir(exist_ok=True)
            shutil.copyfile(ROOT / path, self.root / path)
        self.stage = self.root / "build/sdk" / VERSION / ARCHIVE.name
        self.stage.parent.mkdir(parents=True)
        self.output = self.root / "build/distributions"

    def package(self, expected_failure=None):
        # 用已生成的包作输入，只替换暂存步骤，仍执行正式的解压、宿主验收和交付任务。
        result = subprocess.run(
            [ROOT / "gradlew", "--offline", "-p", self.root, "packageEpubSdk", "-x", "stageEpubSdk"],
            capture_output=True, text=True,
        )
        log = result.stdout + result.stderr
        if expected_failure:
            self.assertNotEqual(0, result.returncode, log)
            self.assertIn(expected_failure, log)
        else:
            self.assertEqual(0, result.returncode, log)

    def replace_entry(self, path, content):
        with ZipFile(ARCHIVE) as source, ZipFile(self.stage, "w") as target:
            for item in source.infolist():
                target.writestr(item, content if item.filename == path else source.read(item))

    def test_接入包和各平台引擎源码附有完整表情数据许可(self):
        name = "licenses/Unicode-3.0.txt"
        original = (ROOT / "epubflux-engine/src/commonMain/resources" / name).read_bytes()
        with ZipFile(ARCHIVE) as sdk:
            self.assertEqual(original, sdk.read(name))
            for suffix in ("", "-android", "-desktop", "-iosarm64", "-iossimulatorarm64"):
                module = "epubflux-engine" + suffix
                path = f"repository/dev/composeepub/{module}/{VERSION}/{module}-{VERSION}-sources.jar"
                with self.subTest(module=module), ZipFile(BytesIO(sdk.read(path))) as sources:
                    self.assertEqual(original, sources.read(name))

    def test_表情数据许可被截断时不交付(self):
        self.replace_entry("licenses/Unicode-3.0.txt", b"UNICODE LICENSE V3\n")
        self.package("与 Unicode 许可原文不一致")
        self.assertFalse(self.output.exists())

    def test_版本或产物摘要不符不交付(self):
        self.replace_entry("version.txt", b"0.0.0")
        self.package("version.txt 与发布版本")
        self.assertFalse(self.output.exists())
        module = "epubflux-engine-desktop"
        self.replace_entry(f"repository/dev/composeepub/{module}/{VERSION}/{module}-{VERSION}.jar", b"bad")
        self.package("摘要不匹配")
        self.assertFalse(self.output.exists())

    def test_任一宿主失败不交付(self):
        results = self.stage.parent / "unpacked/integration/consumer/build/test-results"
        for mode, source_set, suite in (("纯引擎", "desktopTest", "PageDataTest"),
                                        ("含阅读组件", "readerTest", "ReaderTest")):
            with self.subTest(mode=mode):
                path = f"integration/consumer/src/{source_set}/kotlin/{suite}.kt"
                with ZipFile(ARCHIVE) as source:
                    text = source.read(path).decode()
                failure = 'class DeliveryTest { @kotlin.test.Test fun 验收失败() { error("回归") } }'
                self.replace_entry(path, text + "\n" + failure)
                self.package(f"{mode} 宿主验收失败")
                report = results / "desktopTest/TEST-DeliveryTest.xml"
                self.assertIn("验收失败", report.read_text(encoding="utf-8"))
                self.assertEqual(mode == "含阅读组件", (results / "engine/TEST-PageDataTest.xml").is_file())
                self.assertFalse(self.output.exists())

    def test_交付摘要和同名保护(self):
        shutil.copyfile(ARCHIVE, self.stage)
        self.package()
        target = self.output / ARCHIVE.name
        digest = self.output / (ARCHIVE.name + ".sha256")
        expected = sha256(ARCHIVE.read_bytes()).hexdigest()
        self.assertEqual(expected, sha256(target.read_bytes()).hexdigest())
        self.assertEqual(f"{expected}  {target.name}\n", digest.read_text())
        self.replace_entry("CHANGELOG.md", "同版本的不同内容")
        self.package("同名交付物已存在")
        self.assertEqual(expected, sha256(target.read_bytes()).hexdigest())
        self.assertEqual(f"{expected}  {target.name}\n", digest.read_text())
