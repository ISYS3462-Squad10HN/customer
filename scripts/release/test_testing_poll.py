from contextlib import redirect_stderr
from copy import deepcopy
from datetime import datetime, timedelta, timezone
import hashlib
import io
import json
from pathlib import Path
import subprocess
import sys
import tarfile
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import Mock, patch
from zipfile import ZipFile

from testing_poll import (Acceptances, FIXTURE_LABEL, FULL, Pending, Refused, REPOSITORY, REPO_ID, WORKFLOW,
                          inspect_image, materialize, poll, resolve, select_artifact, sign_manifest)
from testing_transport import receive

A, B, C, D = (x * 40 for x in "abcd")
ID = 43
WEB = 1 << 8
COMMERCE = 1 << 1
def gz_image(path, unit, source, tag=None, label=None, extra=None):
    data = json.dumps({"os": "linux", "architecture": "amd64", "config": {"Labels": {
        "org.opencontainers.image.source": f"https://github.com/{REPOSITORY}",
        "org.opencontainers.image.revision": label or source, **(extra or {})}}}).encode()
    docker_id = hashlib.sha256(data).hexdigest()
    manifest = json.dumps([{"Config": f"blobs/sha256/{docker_id}",
                            "RepoTags": [tag or f"roomscanner/{unit}:ci-{source}"]}]).encode()
    with tarfile.open(path, "w:gz") as out:
        for name, payload in [("manifest.json", manifest), (f"blobs/sha256/{docker_id}", data)]:
            member = tarfile.TarInfo(name)
            member.size = len(payload)
            out.addfile(member, io.BytesIO(payload))
    return docker_id


class API:
    def __init__(self):
        self.tip = C
        self.history = {}
        self.requests = []
        self.during_download = lambda: None
        self.edges = {(A, B), (A, C), (A, D), (B, C), (B, D), (C, D)}

    def add(self, sha, base, mask, run_id, **kwargs):
        repo = {"id": REPO_ID, "full_name": REPOSITORY}
        run = {"id": run_id, "head_sha": sha, "workflow_id": ID, "path": WORKFLOW,
               "event": "push", "head_branch": "main", "repository": repo, "head_repository": dict(repo),
               "status": "completed", "conclusion": "success", "run_attempt": 1}
        run.update(kwargs)
        self.history.setdefault(sha, []).append((run, base, mask))

    def workflow_id(self):
        return ID

    def branch(self):
        return self.tip

    def runs(self, _, sha):
        return [r for r, _, _ in self.history.get(sha, [])]

    def jobs(self, run):
        r, base, mask = [v for v in self.history[run["head_sha"]] if v[0]["id"] == run["id"]][0]
        return [{"name": f"Testing source v2 / {base} / {mask}", "conclusion": "success",
                 "steps": [{"name": "Public source-only CI proof", "conclusion": "success"}]}]

    def ancestor(self, base, tip):
        return (base, tip) in self.edges

    def artifacts(self, run):
        return [{"id": 8, "name": f"image-{unit}", "expired": False,
                 "digest": "sha256:" + "e" * 64, "_source": run["head_sha"]}
                for unit in ("commerce-service", "web")]

    def download(self, artifact, dest):
        unit = artifact["name"][len("image-"):]
        self.requests.append((unit, artifact["_source"]))
        source_image = dest.with_suffix(".tar.gz")
        gz_image(source_image, unit, artifact["_source"])
        checksum = hashlib.sha256(source_image.read_bytes()).hexdigest()
        with ZipFile(dest, "w") as z:
            z.writestr(f"{unit}.sha256", f"{checksum} ci-images/{unit}.tar.gz\n")
            z.write(source_image, f"{unit}.tar.gz")
        self.during_download()


class PollTests(unittest.TestCase):
    def setUp(self):
        tmp = TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.path = Path(tmp.name)
        self.current = A
        self.api = API()
        self.received = []
        self.failed = False

    def transport(self, *args):
        if args == ("--current",):
            return self.current
        _, sha, _, bundle = args
        self.received.append(json.loads((Path(bundle) / "testing-manifest.json").read_text()))
        if self.failed:
            raise Refused("simulated effective rollback")
        self.current = sha

    def poll(self):
        return poll(self.api, ID, self.transport, self.path, self.path / "key",
                    lambda _, __, dst: dst.write_bytes(b"signature"))

    def test_already_current_does_not_fetch(self):
        self.current = C
        self.assertIn("already", self.poll())

    def docs_jobs(self, conclusion="success"):
        return [{"name": "base", "conclusion": "success", "steps": [
                    {"name": "Report documentation-only push", "conclusion": conclusion}]},
                {"name": "Testing source v2 / bootstrap / ", "conclusion": "skipped"}]

    def test_docs_tip_waits_without_signing_or_advancing(self):
        self.current = B
        self.api.add(C, B, 0, 11)
        sign = Mock()
        with patch.object(self.api, "jobs", return_value=self.docs_jobs()):
            with self.assertRaisesRegex(Pending, "documentation-only"):
                poll(self.api, ID, self.transport, self.path, self.path / "key", sign)
        sign.assert_not_called()
        self.assertEqual((self.current, self.received, self.api.requests), (B, [], []))

    def test_runtime_after_docs_includes_unshipped_ancestor(self):
        self.api.tip = B
        self.api.add(B, A, COMMERCE, 10, status="in_progress", conclusion=None)
        runtime = self.api.runs(ID, B)[0]
        self.api.add(C, B, 0, 11)
        self.api.add(D, B, WEB, 12)
        jobs = self.api.jobs
        sign = Mock()

        def attempt_jobs(run):
            if run["head_sha"] == C:
                return self.docs_jobs()
            return [self.docs_jobs("skipped")[0], *jobs(run)]

        with patch.object(self.api, "jobs", attempt_jobs):
            def check_wait(message):
                with self.assertRaisesRegex(Pending, message):
                    poll(self.api, ID, self.transport, self.path, self.path / "key", sign)
                sign.assert_not_called()
                self.assertEqual((self.current, self.received, self.api.requests), (A, [], []))

            check_wait("not green")
            self.api.tip = C
            check_wait("documentation-only")
            runtime.update(status="completed", conclusion="success")
            check_wait("documentation-only")  # Green B cannot deploy as stale head.
            self.api.tip = D
            self.assertIn("(2 changed", self.poll())
        self.assertEqual(self.api.requests, [("commerce-service", B), ("web", D)])
        self.assertEqual([(m["base_revision"], m["revision"]) for m in self.received], [(A, D)])

    def test_missing_failed_or_ambiguous_proof_is_not_a_docs_skip(self):
        self.api.add(C, A, WEB, 10)
        proof = self.api.jobs(self.api.runs(ID, C)[0])[0]
        base, skipped = self.docs_jobs()
        for jobs in ([], [skipped], self.docs_jobs("skipped"), self.docs_jobs("failure"),
                     [dict(proof, conclusion="failure")], [proof, proof],
                     [dict(base, conclusion="failure"), skipped], [base, skipped, proof],
                     [base, base, skipped], [base, proof]):
            with self.subTest(jobs=jobs), patch.object(self.api, "jobs", return_value=jobs):
                with self.assertRaises(Refused) as error:
                    self.poll()
                self.assertNotIsInstance(error.exception, Pending)
        self.assertEqual((self.current, self.received, self.api.requests), (A, [], []))

    def test_docs_report_cannot_replace_a_required_runtime_ancestor(self):
        self.api.add(B, A, 0, 10)
        self.api.add(C, B, WEB, 11)
        jobs = self.api.jobs
        with patch.object(self.api, "jobs", lambda run: self.docs_jobs() if run["head_sha"] == B else jobs(run)):
            with self.assertRaisesRegex(Refused, "documentation-only base"):
                self.poll()
        self.assertEqual((self.current, self.received, self.api.requests), (A, [], []))

    def test_changes_released_according_to_deployed_ancestor(self):
        self.api.add(B, A, COMMERCE, 10)
        self.api.add(C, B, WEB, 11)
        self.assertIn("(2 changed", self.poll())
        self.assertEqual(set(self.api.requests), {("commerce-service", B), ("web", C)})
        result = self.received[0]
        self.assertEqual((result["revision"], result["base_revision"]), (C, A))
        self.assertEqual(result["images"]["commerce-service"]["source_revision"], B)

    def test_zero_mask_runtime_proof_needs_no_archive(self):
        self.api.add(C, A, 0, 10)
        self.assertIn("(0 changed", self.poll())
        self.assertEqual(self.received[0]["images"], {})
        self.assertEqual(self.current, C)
        self.assertEqual(self.api.requests, [])

    def test_newest_source_wins_same_component(self):
        self.api.add(B, A, WEB, 10)
        self.api.add(C, B, WEB, 11)
        self.poll()
        self.assertEqual(self.api.requests, [("web", C)])

    def test_red_latest_attempt_does_not_select_old_green(self):
        self.api.add(C, A, WEB, 10)
        self.api.add(C, A, WEB, 11, conclusion="failure", run_attempt=2)
        with self.assertRaisesRegex(Pending, "not green"):
            self.poll()
        self.assertEqual(self.received, [])

    def test_rerunning_old_run_does_not_outrank_latest_push_for_same_sha(self):
        self.api.add(C, A, WEB, 10, run_attempt=99)
        self.api.add(C, A, 0, 11)
        self.poll()
        self.assertEqual(self.api.requests, [])

    def test_signed_manifest_names_the_verified_runs_and_workflow(self):
        self.api.add(B, A, COMMERCE, 10)
        self.api.add(C, B, WEB, 11, run_attempt=2)
        self.poll()
        manifest = self.received[0]
        self.assertEqual(manifest["runs"], [{"revision": C, "id": 11, "attempt": 2},
                                            {"revision": B, "id": 10, "attempt": 1}])
        self.assertEqual(manifest["workflow"], {"id": ID, "path": WORKFLOW})
        self.assertEqual({image["source_revision"] for image in manifest["images"].values()},
                         {run["revision"] for run in manifest["runs"]})

    def test_noncanonical_workflow_refused(self):
        self.api.add(C, A, WEB, 10, workflow_id=ID + 1)
        with self.assertRaises(Pending):
            self.poll()

    def test_wrong_ancestor_does_not_sign(self):
        self.current = B
        self.api.add(C, A, 0, 10)
        with self.assertRaises(Pending):
            self.poll()
        self.assertEqual(self.received, [])

    def test_explicit_recovery_requires_full_build(self):
        self.api.add(C, "bootstrap", WEB, 10)
        with self.assertRaisesRegex(Refused, "selection proof"):
            self.poll()
        self.api.history.clear()
        self.api.add(C, "bootstrap", FULL, 11)
        self.assertEqual(len(resolve(self.api, ID, C, A).images), 9)

    def test_branch_changes_while_downloading_does_not_activate(self):
        self.api.add(C, A, WEB, 10)
        self.api.during_download = lambda: setattr(self.api, "tip", D)
        with self.assertRaisesRegex(Pending, "advanced"):
            self.poll()
        self.assertEqual(self.received, [])

    def test_attempt_changes_while_downloading_does_not_activate(self):
        self.api.add(C, A, WEB, 10)
        self.api.during_download = lambda: self.api.history[C][0][0].update(run_attempt=2)
        with self.assertRaisesRegex(Pending, "superseded"):
            self.poll()
        self.assertEqual(self.received, [])

    def test_failed_apply_does_not_advance_checkpoint(self):
        self.api.add(C, A, WEB, 10)
        self.failed = True
        with self.assertRaisesRegex(Refused, "rollback"):
            self.poll()
        self.assertEqual(self.current, A)

    def test_bad_artifact_digest_refused(self):
        self.api.add(C, A, WEB, 10)
        artifacts = self.api.artifacts(self.api.history[C][0][0])
        artifacts[1]["digest"] = None
        with patch.object(self.api, "artifacts", return_value=artifacts), self.assertRaises(Refused):
            select_artifact(self.api, self.api.history[C][0][0], "web")

    def test_archive_config_revision_authentication(self):
        archive = self.path / "test.tar.gz"
        expected = gz_image(archive, "web", C)
        self.assertEqual(inspect_image(archive, "web", C), ("sha256:" + expected, False))
        fixture = gz_image(archive, "web", C, extra={FIXTURE_LABEL: "true"})
        self.assertEqual(inspect_image(archive, "web", C), ("sha256:" + fixture, True))
        gz_image(archive, "web", C, label=B)
        with self.assertRaisesRegex(Refused, "provenance"):
            inspect_image(archive, "web", C)

    def test_zip_extra_path_refused(self):
        bundle = self.path / "bundle"
        bundle.mkdir()
        archive = self.path / "test.zip"
        with ZipFile(archive, "w") as z:
            z.writestr("../../escape", "no")
            z.writestr("web.tar.gz", "no")
        with self.assertRaisesRegex(Refused, "entries"):
            materialize(archive, bundle, "web")

    def test_receiver_only_accepts_canonical_members_and_never_extracts_paths(self):
        def input_tar(entries):
            blob = io.BytesIO()
            with tarfile.open(fileobj=blob, mode="w", format=tarfile.USTAR_FORMAT) as out:
                for name in entries:
                    member = tarfile.TarInfo(name)
                    member.size = 1
                    out.addfile(member, io.BytesIO(b"x"))
            blob.seek(0)
            return blob
        args = []
        with self.assertRaisesRegex(ValueError, "unsafe"):
            receive(C, input_tar(["../bad"]), self.path, lambda *a: args.append(a))
        receive(C, input_tar(["testing-manifest.json", "testing-manifest.sig", "web.tar.gz"]),
                self.path, lambda *a: args.append(a))
        self.assertEqual(args, [("--source-sha", C, "--bundle", str(self.path / C))])


    def test_receiver_refuses_other_signed_manifest_at_same_revision(self):
        def signed_bundle(text):
            blob = io.BytesIO()
            with tarfile.open(fileobj=blob, mode="w", format=tarfile.USTAR_FORMAT) as out:
                for member_name, payload in [("testing-manifest.json", text),
                                             ("testing-manifest.sig", b"sign")]:
                    member = tarfile.TarInfo(member_name)
                    member.size = len(payload)
                    out.addfile(member, io.BytesIO(payload))
            blob.seek(0)
            return blob
        committed = []
        deploy = lambda *args: committed.append(args)
        receive(C, signed_bundle(b"attempt one"), self.path, deploy)
        with self.assertRaisesRegex(ValueError, "different signed artifact"):
            receive(C, signed_bundle(b"attempt two"), self.path, deploy)
        self.assertEqual(len(committed), 1)
        self.assertEqual((self.path / C / "testing-manifest.json").read_bytes(), b"attempt one")

    def test_receiver_keeps_disk_headroom_before_writing_a_member(self):
        blob = io.BytesIO()
        with tarfile.open(fileobj=blob, mode="w", format=tarfile.USTAR_FORMAT) as out:
            member = tarfile.TarInfo("testing-manifest.json")
            member.size = 1
            out.addfile(member, io.BytesIO(b"x"))
        blob.seek(0)
        with patch("testing_transport.shutil.disk_usage", return_value=Mock(free=2 * 1024**3)):
            with self.assertRaisesRegex(OSError, "insufficient free space"):
                receive(C, blob, self.path, self.fail)
        self.assertFalse((self.path / C).exists())


class AcceptanceAPI(API):
    """The same releases, plus the registry manifests that main publishes for each run."""

    def __init__(self):
        super().__init__()
        self.labels = {}
        self.published = {"commerce-service", "web"}
        self.wrong_config = False
        self.extra_entry = None

    def artifacts(self, run):
        manifests = {"id": 9, "name": "registry-manifests", "expired": False,
                     "digest": "sha256:" + "f" * 64, "_source": run["head_sha"]}
        return super().artifacts(run) + ([manifests] if self.published else [])

    def manifest(self, unit, source):
        config = "0" * 64 if self.wrong_config else gz_image(
            self.scratch / "config.tar.gz", unit, source, extra=self.labels)
        return json.dumps({"schemaVersion": 2, "config": {"digest": f"sha256:{config}"}, "layers": []}).encode()

    def download(self, artifact, dest):
        source = artifact["_source"]
        with ZipFile(dest, "w") as z:
            if artifact["name"] == "registry-manifests":
                for unit in self.published:
                    z.writestr(f"{unit}.json", self.manifest(unit, source))
                if self.extra_entry:
                    z.writestr(self.extra_entry, "{}")
                return
            unit = artifact["name"].removeprefix("image-")
            archive = self.scratch / "image.tar.gz"
            gz_image(archive, unit, source, extra=self.labels)
            z.writestr(f"{unit}.sha256", f"{hashlib.sha256(archive.read_bytes()).hexdigest()} ci-images/{unit}.tar.gz\n")
            z.write(archive, f"{unit}.tar.gz")


class AcceptanceTests(unittest.TestCase):
    def setUp(self):
        tmp = TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        self.state, self.folder = self.root / "state", self.root / "folder"
        self.state.mkdir()
        self.folder.mkdir()
        self.api = AcceptanceAPI()
        self.api.scratch = self.root
        self.api.add(C, A, WEB, 11, run_attempt=2)
        self.current = A
        self.after_apply = lambda: None
        self.now = datetime(2026, 12, 24, 4, 30, tzinfo=timezone.utc)

    def transport(self, *args):
        if args == ("--current",):
            return self.current
        self.after_apply()
        self.current = args[1]

    @staticmethod
    def sign(key, data, signature):
        signature.write_bytes(key.name.encode() + b":" + hashlib.sha256(data.read_bytes()).digest())

    def poll(self):
        acceptances = Acceptances(self.state, self.folder, self.root / "acceptance-key", self.sign, lambda: self.now)
        with redirect_stderr(io.StringIO()) as self.log:
            return poll(self.api, ID, self.transport, self.state, self.root / "handoff-key", self.sign, acceptances)

    def written(self):
        return sorted(path.name for path in self.folder.iterdir())

    def refuse(self):
        raise Refused("simulated effective rollback")

    @staticmethod
    def disk_full(write_text):
        def write(path, *args, **kwargs):
            if path.name.startswith("partial-"):
                raise OSError("no space left on device")
            return write_text(path, *args, **kwargs)
        return write

    def test_healthy_deployment_signs_the_agreed_record(self):
        self.poll()
        name = f"testing-acceptance-web-{C}.json"
        self.assertEqual(self.written(), [name, name + ".sig"])
        data = (self.folder / name).read_bytes()
        manifest = self.api.manifest("web", C)
        self.assertEqual(json.loads(data), {
            "schema": 1, "target": "roomscanner-main-testing",
            "repository": f"https://github.com/{REPOSITORY}", "component": "web", "source_revision": C,
            "image": "ghcr.io/isys3462-squad10hn/customer-web",
            "registry_digest": "sha256:" + hashlib.sha256(manifest).hexdigest(),
            "image_config_id": json.loads(manifest)["config"]["digest"],
            "testing_revision": C, "build_run": {"id": 11, "attempt": 2},
            "accepted_at": "2026-12-24T04:30:00Z", "expires_at": "2027-01-07T04:30:00Z"})
        self.assertEqual((self.folder / (name + ".sig")).read_bytes(),
                         b"acceptance-key:" + hashlib.sha256(data).digest())
        self.assertEqual(list(self.state.iterdir()), [])

    def test_record_verifies_with_the_acceptance_public_key_only(self):
        for name in ("acceptance-key", "handoff-key"):
            subprocess.run(["openssl", "genpkey", "-algorithm", "EC", "-pkeyopt", "ec_paramgen_curve:P-256",
                            "-out", str(self.root / name)], check=True, capture_output=True)
            subprocess.run(["openssl", "pkey", "-in", str(self.root / name), "-pubout",
                            "-out", str(self.root / f"{name}.pub")], check=True)
        self.sign = sign_manifest
        self.poll()
        record = self.folder / f"testing-acceptance-web-{C}.json"

        def verified(key):
            return subprocess.run(["openssl", "dgst", "-sha256", "-verify", str(self.root / f"{key}.pub"), "-signature",
                                   f"{record}.sig", str(record)], capture_output=True).returncode == 0
        self.assertTrue(verified("acceptance-key"))
        self.assertFalse(verified("handoff-key"))
        record.write_text(record.read_text().replace('"component":"web"', '"component":"api-gateway"'))
        self.assertFalse(verified("acceptance-key"))

    def test_carried_forward_image_keeps_its_own_source_and_run(self):
        self.api.history.clear()
        self.api.add(B, A, COMMERCE, 10)
        self.api.add(C, B, WEB, 11)
        self.poll()
        record = json.loads((self.folder / f"testing-acceptance-commerce-service-{B}.json").read_text())
        self.assertEqual((record["source_revision"], record["testing_revision"], record["build_run"]),
                         (B, C, {"id": 10, "attempt": 1}))

    def test_failed_deployment_is_never_accepted(self):
        self.after_apply = self.refuse
        with self.assertRaises(Refused):
            self.poll()
        self.assertEqual(self.written(), [])
        self.api.history.clear()
        self.api.tip = A
        self.poll()
        self.assertEqual(self.written(), [])

    def test_healthy_update_is_accepted_on_the_next_poll_when_the_answer_was_lost(self):
        def drop_connection():
            self.current = C
            raise OSError("connection lost")
        self.after_apply = drop_connection
        with self.assertRaises(OSError):
            self.poll()
        self.assertEqual(self.written(), [])
        self.now += timedelta(minutes=5)
        self.assertIn("already", self.poll())
        record = json.loads((self.folder / f"testing-acceptance-web-{C}.json").read_text())
        self.assertEqual((record["testing_revision"], record["build_run"], record["accepted_at"]),
                         (C, {"id": 11, "attempt": 2}, "2026-12-24T04:35:00Z"))
        self.assertEqual(list(self.state.iterdir()), [])

    def test_replay_is_not_accepted_when_two_bundles_of_the_commit_had_different_images(self):
        """Only the revision is known after a replay, so it cannot tell which of the two images Testing runs."""
        self.after_apply = self.refuse
        with self.assertRaises(Refused):
            self.poll()
        self.api.labels = {"another": "build"}
        for _ in range(2):
            with self.assertRaises(Refused):
                self.poll()
        self.current = C
        self.assertIn("already", self.poll())
        self.assertEqual(self.written(), [])

    def test_replay_is_accepted_after_a_rerun_with_the_same_images(self):
        self.after_apply = self.refuse
        with self.assertRaises(Refused):
            self.poll()
        self.api.history[C][0][0]["run_attempt"] = 3
        with self.assertRaises(Refused):
            self.poll()
        self.current = C
        self.poll()
        self.assertEqual(len(self.written()), 2)

    def test_older_records_are_dropped_when_new_ones_cannot_be_saved(self):
        self.after_apply = self.refuse
        with self.assertRaises(Refused):
            self.poll()
        self.api.labels = {"another": "build"}
        with patch.object(Path, "write_text", autospec=True, side_effect=self.disk_full(Path.write_text)):
            with self.assertRaises(Refused):
                self.poll()
        self.current = C
        self.poll()
        self.assertEqual(self.written(), [])

    def test_damaged_recovery_file_does_not_block_testing(self):
        for damaged in ("", "[]", "{}", *(json.dumps({"revision": A, "records": bad}) for bad in (5, [1], {"a": 1}))):
            with self.subTest(damaged):
                self.current = A
                (self.state / "pending.json").write_text(damaged)
                self.assertIn("applied", self.poll())
                self.assertEqual(len(self.written()), 2)

    def test_failed_write_after_activation_is_retried(self):
        write_text = Path.write_text

        def fail_after_activation(path, text, *args, **kwargs):
            if path.parent == self.state and "accepted_at" in text:
                raise OSError("no space left on device")
            return write_text(path, text, *args, **kwargs)
        with patch.object(Path, "write_text", autospec=True, side_effect=fail_after_activation):
            self.assertIn("applied", self.poll())
        self.assertIn("not recorded", self.log.getvalue())
        self.assertEqual(self.written(), [])
        self.assertIn("already", self.poll())
        self.assertEqual(len(self.written()), 2)

    def test_damaged_state_file_does_not_block_testing_or_other_records(self):
        (self.state / f"accepted-{A}.json").write_text("")
        self.assertIn("applied", self.poll())
        self.assertEqual(len(self.written()), 2)
        self.assertIn("not delivered (JSONDecodeError)", self.log.getvalue())

    def test_unwritable_state_does_not_fail_a_healthy_deployment(self):
        with patch.object(Path, "write_text", autospec=True, side_effect=self.disk_full(Path.write_text)):
            self.assertIn("applied", self.poll())
        self.assertEqual(self.written(), [])
        self.assertIn("not recorded", self.log.getvalue())

    def test_unavailable_folder_does_not_block_testing_and_is_retried(self):
        self.folder.rmdir()
        self.assertIn("applied", self.poll())
        self.assertIn("will retry", self.log.getvalue())
        self.api.tip = D
        self.api.add(D, C, COMMERCE, 12)
        self.poll()
        self.folder.mkdir()
        self.now += timedelta(days=1)
        self.poll()
        self.assertEqual(len(self.written()), 4)
        record = json.loads((self.folder / f"testing-acceptance-web-{C}.json").read_text())
        self.assertEqual((record["testing_revision"], record["accepted_at"]), (C, "2026-12-24T04:30:00Z"))

    def test_signature_is_in_place_before_the_record(self):
        order = []
        replace = Path.replace
        with patch.object(Path, "replace", lambda path, to: (order.append(Path(to)), replace(path, to))[1]):
            self.poll()
        self.assertEqual([path.suffix for path in order if path.parent == self.folder], [".sig", ".json"])

    def test_fixture_image_is_never_accepted_even_if_published(self):
        self.api.labels = {FIXTURE_LABEL: "true"}
        self.assertIn("applied", self.poll())
        self.assertEqual(self.written(), [])

    def test_image_without_a_registry_copy_is_deployed_but_not_accepted(self):
        for published in ({"commerce-service"}, set()):
            with self.subTest(published=published):
                self.current, self.api.published = A, published
                self.assertIn("applied", self.poll())
                self.assertEqual(self.written(), [])
                self.assertIn("no registry copy", self.log.getvalue())

    def test_registry_copy_of_another_image_stops_the_rollout(self):
        self.api.wrong_config = True
        with self.assertRaisesRegex(Refused, "different image"):
            self.poll()
        self.assertEqual((self.current, self.written()), (A, []))

    def test_unexpected_registry_manifest_entry_is_refused(self):
        self.api.extra_entry = "../../escape.json"
        with self.assertRaisesRegex(Refused, "entries"):
            self.poll()
        self.assertEqual(self.current, A)


if __name__ == "__main__":
    unittest.main()
