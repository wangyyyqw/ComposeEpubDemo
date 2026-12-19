"""第30项桌面基准汇总脚本的离线回归。"""

import unittest

import run_stage5_benchmark as benchmark


SCENARIOS = benchmark.SCENARIOS


def report(checksum="checksum", allocated=1024, pid=123):
    return {
        "schema": 2,
        "pid": pid,
        "host": {"os.name": "Mac OS X"},
        "definition": "测试",
        "scenarios": {
            name: {
                "input": {"sha256": f"input-{name}"},
                "checksum": checksum,
                "details": {},
                "samples": [{"wallNs": 100, "allocatedBytes": allocated, "jvmAllocatedBytes": 4000},
                            {"wallNs": 300, "allocatedBytes": allocated * 2, "jvmAllocatedBytes": 6000}],
            } for name in SCENARIOS
        },
    }


class StageFiveBenchmarkTest(unittest.TestCase):
    def test_summarize_distribution_and_identity(self):
        summary = benchmark.summarize([report(pid=1), report(pid=2)])
        self.assertEqual(2, summary["runs"])
        self.assertEqual([1, 2], summary["processes"])
        for name in SCENARIOS:
            time = summary["scenarios"][name]["timeNs"]
            allocation = summary["scenarios"][name]["allocatedBytes"]
            self.assertEqual(4, time["count"])
            self.assertEqual([100, 100, 300, 300], time["raw"])
            self.assertEqual(200, time["median"])
            self.assertEqual(300, time["p95"])
            self.assertEqual(1024, allocation["min"])
            self.assertEqual(2048, allocation["p95"])
            self.assertEqual(5000, summary["scenarios"][name]["jvmAllocatedBytes"]["median"])

    def test_missing_jvm_allocation_or_old_schema(self):
        other = report(pid=2)
        del other["scenarios"][SCENARIOS[0]]["samples"][0]["jvmAllocatedBytes"]
        with self.assertRaisesRegex(ValueError, "全线程分配量无效"):
            benchmark.summarize([report(pid=1), other])
        other["schema"] = 1
        with self.assertRaisesRegex(ValueError, "计量版本"):
            benchmark.summarize([report(pid=1), other])

    def test_checksum_mismatch_rejected(self):
        with self.assertRaisesRegex(ValueError, "校验值不一致"):
            benchmark.summarize([report(pid=1), report(pid=2, checksum="other")])

    def test_input_mismatch_rejected(self):
        other = report(pid=2)
        other["scenarios"][SCENARIOS[0]]["input"] = {"sha256": "changed"}
        with self.assertRaisesRegex(ValueError, "输入身份不一致"):
            benchmark.summarize([report(pid=1), other])

    def test_missing_scenario_and_duplicate_pid_rejected(self):
        missing = report(pid=2)
        del missing["scenarios"][SCENARIOS[0]]
        with self.assertRaisesRegex(ValueError, "缺少场景"):
            benchmark.summarize([report(pid=1), missing])
        with self.assertRaisesRegex(ValueError, "独立进程"):
            benchmark.summarize([report(pid=1), report(pid=1)])

    def test_invalid_samples_rejected(self):
        for bad in (0, -1):
            broken = report(pid=2)
            broken["scenarios"][SCENARIOS[0]]["samples"][0]["wallNs"] = bad
            with self.assertRaisesRegex(ValueError, "耗时无效"):
                benchmark.summarize([report(pid=1), broken])
            negative = report(pid=2)
            negative["scenarios"][SCENARIOS[0]]["samples"][0]["allocatedBytes"] = -1
            with self.assertRaisesRegex(ValueError, "分配量无效"):
                benchmark.summarize([report(pid=1), negative])
        empty = report(pid=2)
        empty["scenarios"][SCENARIOS[0]]["samples"] = []
        with self.assertRaisesRegex(ValueError, "缺少样本"):
            benchmark.summarize([report(pid=1), empty])


if __name__ == "__main__":
    unittest.main()
