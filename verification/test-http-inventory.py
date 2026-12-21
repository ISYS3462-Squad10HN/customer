"""Regression checks for Spring profile and path matching."""

import runpy
import tempfile
import unittest
from pathlib import Path

inventory = runpy.run_path(str(Path(__file__).with_name("check-http-inventory.py")))


class InventoryChecks(unittest.TestCase):
    def test_demo_is_not_a_regular_handler(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            file = root / "services/test/src/main/Payment.java"
            file.parent.mkdir(parents=True)
            file.write_text('@Profile("commerce-demo") @RestController @GetMapping("/payments/{id}")')
            controllers = inventory["controllers"]
            self.assertEqual(list(controllers(root)), [])
            demo = list(controllers(root, demo=True))
            spec = {"paths": {"/payments/{paymentId}": {"get": {}}}}
            row = "| `GET /payments/{paymentId}` | Demo only | Payment |"
            check = inventory["check"]
            self.assertEqual(check(spec, row, [], demo + ["GET /demo/session"]), (1, 0, 1))
            with self.assertRaises(ValueError):
                check(spec, row, demo)
            with self.assertRaises(ValueError):
                check(spec, row, [], demo + ["POST /payments"])
            with self.assertRaises(ValueError):
                check(spec, row.replace("Demo only", "Missing"), [], demo)


if __name__ == "__main__":
    unittest.main()
