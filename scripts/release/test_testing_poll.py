from contextlib import suppress
from copy import deepcopy
import hashlib
import io
import json
import os
from pathlib import Path
import re
import subprocess
import sys
import tarfile
from tempfile import TemporaryDirectory
import threading
import time
import unittest
from unittest.mock import Mock, patch
from zipfile import ZipFile

import testing_ingress
import testing_poll
import testing_transport
from testing_poll import (FULL, Pending, Refused, REPOSITORY, REPO_ID, WORKFLOW,
                          image_id, materialize, poll, resolve, select_artifact)
from testing_transport import receive

A, B, C, D = (x * 40 for x in "abcd")
ID = 43
WEB = 1 << 8
COMMERCE = 1 << 1
def gz_image(path, unit, source, tag=None, label=None):
    data = json.dumps({"os": "linux", "architecture": "amd64", "config": {"Labels": {
        "org.opencontainers.image.source": f"https://github.com/{REPOSITORY}",
        "org.opencontainers.image.revision": label or source}}}).encode()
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

    def test_restored_baseline_is_not_activation_and_unheld_poll_reoffers_candidate(self):
        self.api.add(C, A, WEB, 10)
        offers = []

        def restored(*args):
            if args == ("--current",):
                return A  # The guest restored its baseline; no candidate was activated.
            option, revision, bundle_option, bundle = args
            self.assertEqual((option, revision, bundle_option), ("--source-sha", C, "--bundle"))
            manifest = json.loads((Path(bundle) / "testing-manifest.json").read_text())
            offers.append((manifest["base_revision"], manifest["revision"]))
            return "simulated restoration completed"  # Not deployment acceptance.

        with patch.object(self, "transport", restored):
            for _ in range(2):
                with self.assertRaisesRegex(Refused, "without verified activation"):
                    self.poll()
        self.assertEqual(offers, [(A, C), (A, C)])

    def test_held_current_prevents_ordinary_intake_on_same_or_newer_tip(self):
        self.api.add(C, A, WEB, 10)
        self.api.add(D, C, WEB, 11)
        for tip in (C, D):
            with self.subTest(tip=tip):
                self.api.tip = tip
                transport = Mock(side_effect=Refused("guest held"))
                sign = Mock()
                with self.assertRaisesRegex(Refused, "guest held"):
                    poll(self.api, ID, transport, self.path, self.path / "key", sign)
                transport.assert_called_once_with("--current")
                sign.assert_not_called()
        self.assertEqual(self.api.requests, [])

    def test_bad_artifact_digest_refused(self):
        self.api.add(C, A, WEB, 10)
        artifacts = self.api.artifacts(self.api.history[C][0][0])
        artifacts[1]["digest"] = None
        with patch.object(self.api, "artifacts", return_value=artifacts), self.assertRaises(Refused):
            select_artifact(self.api, self.api.history[C][0][0], "web")

    def test_archive_config_revision_authentication(self):
        archive = self.path / "test.tar.gz"
        expected = gz_image(archive, "web", C)
        self.assertEqual(image_id(archive, "web", C), "sha256:" + expected)
        gz_image(archive, "web", C, label=B)
        with self.assertRaisesRegex(Refused, "provenance"):
            image_id(archive, "web", C)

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



class PreparationTests(unittest.TestCase):
    def setUp(self):
        self.temp = TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.path = Path(self.temp.name)
        self.hold = self.path / testing_poll.PREPARATION
        self.api = API()
        self.current = A
        self.clients = testing_poll.REGISTRY_CLIENTS
        self.mask = sum(1 << index for index, unit in enumerate(testing_poll.UNITS) if unit in self.clients)
        self.api.artifacts = lambda run: [
            {"id": index + 1, "name": f"image-{unit}", "expired": False,
             "digest": "sha256:" + f"{index + 1:064x}", "_source": run["head_sha"]}
            for index, unit in enumerate(testing_poll.UNITS)]
        self.transport = Mock(side_effect=self.query)
        self.sign = Mock(side_effect=lambda _, __, dst: dst.write_bytes(b"synthetic-signature"))

    def query(self, *args):
        self.assertEqual(args, ("--current",), "preparation must not use the ordinary transport submit")
        return self.current

    def run_poll(self, prepare=False):
        return poll(self.api, ID, self.transport, self.path, self.path / "unused-key", self.sign, prepare=prepare)

    def require_hold(self):
        before = list(self.transport.mock_calls)
        for prepare in (False, True):
            with self.assertRaisesRegex(Refused, "preparation requires operator disposition"):
                self.run_poll(prepare)
            self.assertEqual(testing_poll.CONTROLLER_STAGE, "preparation-hold")
        self.assertEqual(self.transport.mock_calls, before)

    def test_preparation_retains_exact_signed_bundle_and_never_submits(self):
        self.api.add(C, A, self.mask, 10)
        self.assertIn("testing prepared (not applied)", self.run_poll(True))
        self.assertEqual(testing_poll.CONTROLLER_STAGE, "preparation-retention")
        self.assertEqual(self.current, A)
        self.assertEqual(len(self.transport.mock_calls), 2)
        self.sign.assert_called_once()
        bundle = self.hold / C
        self.assertEqual({p.name for p in bundle.iterdir()}, {"testing-manifest.json", "testing-manifest.sig"} |
                         {f"{unit}.tar.gz" for unit in self.clients})
        manifest = json.loads((bundle / "testing-manifest.json").read_bytes())
        self.assertEqual((manifest["revision"], manifest["base_revision"]), (C, A))
        self.assertEqual(set(manifest["images"]), self.clients)
        record = json.loads((self.hold / "prepared.json").read_text())
        self.assertEqual((record["revision"], record["base_revision"]), (C, A))
        self.assertEqual(record["manifest_sha256"], testing_poll.image_hash(bundle / "testing-manifest.json"))
        self.assertEqual(record["signature_sha256"], testing_poll.image_hash(bundle / "testing-manifest.sig"))
        self.assertEqual(set(record["artifacts"]), self.clients)
        for unit in self.clients:
            self.assertEqual(manifest["images"][unit]["sha256"], testing_poll.image_hash(bundle / f"{unit}.tar.gz"))
        self.require_hold()
        self.current, self.api.tip = B, D  # changed main and baseline must not release an old hold
        self.require_hold()
        self.sign.assert_called_once()

    def test_preparation_refuses_subset_before_signing_or_holding(self):
        self.api.add(C, A, WEB, 10)
        with self.assertRaisesRegex(Refused, "all seven registry clients"):
            self.run_poll(True)
        self.assertFalse(self.hold.exists())
        self.sign.assert_not_called()
        self.assertEqual(self.api.requests, [])

    def test_preparation_refuses_already_current_and_bootstrap(self):
        self.current = C
        with self.assertRaisesRegex(Refused, "active baseline"):
            self.run_poll(True)
        self.current = "bootstrap"
        self.api.add(C, "bootstrap", FULL, 10)
        with self.assertRaisesRegex(Refused, "active baseline"):
            self.run_poll(True)
        self.assertFalse(self.hold.exists())
        self.sign.assert_not_called()

    def test_superseded_preparation_retains_hold_without_publishing_bundle(self):
        self.api.add(C, A, self.mask, 10)
        self.api.during_download = lambda: setattr(self.api, "tip", D)
        with self.assertRaisesRegex(Pending, "advanced while downloading"):
            self.run_poll(True)
        self.assertTrue(self.hold.is_dir())
        self.assertFalse((self.hold / C).exists())
        self.assertFalse((self.hold / "prepared.json").exists())
        self.require_hold()

    def test_preparation_storage_failure_will_not_activate_or_publish_completion(self):
        self.api.add(C, A, self.mask, 10)
        sync = testing_poll.sync_directory
        def fail_after_rename(path):
            if path == self.hold:
                raise OSError("synthetic durable directory commit failure")
            sync(path)
        with patch.object(testing_poll, "sync_directory", side_effect=fail_after_rename), \
                self.assertRaisesRegex(OSError, "durable directory commit failure"):
            self.run_poll(True)
        self.assertTrue((self.hold / C).is_dir())
        self.assertFalse((self.hold / "prepared.json").exists())
        self.require_hold()

    def test_uncertain_completion_acknowledgment_does_not_release_preparation(self):
        self.api.add(C, A, self.mask, 10)
        sync = testing_poll.sync_directory
        def fail_after_completion(path):
            if path == self.hold and (self.hold / "prepared.json").exists():
                raise OSError("synthetic final acknowledgement failure")
            sync(path)
        with patch.object(testing_poll, "sync_directory", side_effect=fail_after_completion), \
                self.assertRaisesRegex(OSError, "final acknowledgement failure"):
            self.run_poll(True)
        self.assertTrue((self.hold / C).is_dir())
        self.assertTrue((self.hold / "prepared.json").exists())  # existence alone is not confirmed success
        self.require_hold()

    def test_preparation_signing_failure_never_releases_hold(self):
        self.api.add(C, A, self.mask, 10)
        self.sign.side_effect = RuntimeError("synthetic signing failure")
        with self.assertRaisesRegex(RuntimeError, "signing failure"):
            self.run_poll(True)
        self.assertTrue(self.hold.is_dir())
        self.assertFalse((self.hold / C).exists())
        self.require_hold()

    def test_unreadable_or_unknown_hold_cannot_be_reinterpreted_as_clear(self):
        self.hold.write_bytes(b"unexpected hold data")
        self.require_hold()
        self.sign.assert_not_called()

    def test_root_service_mode_is_explicit_and_invalid_mode_cannot_apply(self):
        credentials = self.path / "credentials"
        credentials.mkdir()
        (credentials / "github-read-token").write_text("synthetic-token")
        argv = ["testing_poll.py", "--workflow-id", str(ID), "--state-dir", str(self.path)]
        env = {"ROOMSCANNER_PUBLIC_SOURCE_AUDITED": "true", "CREDENTIALS_DIRECTORY": str(credentials)}
        from contextlib import nullcontext
        with patch.object(sys, "argv", argv), patch.object(os, "umask"), \
                patch.object(testing_poll, "locked", return_value=nullcontext()), \
                patch.object(testing_poll, "Github"), patch.object(testing_poll, "poll", return_value="synthetic") as run:
            with patch.dict(os.environ, env, clear=True):
                self.assertEqual(testing_poll.main(), 0)
                self.assertEqual(run.call_args.kwargs, {"prepare": False})
            with patch.dict(os.environ, env | {"ROOMSCANNER_TESTING_REHEARSAL_PREPARE_ONLY": "true"}, clear=True):
                self.assertEqual(testing_poll.main(), 0)
                self.assertEqual(run.call_args.kwargs, {"prepare": True})
            with patch.dict(os.environ, env | {"ROOMSCANNER_TESTING_REHEARSAL_PREPARE_ONLY": "typo"}, clear=True):
                with self.assertRaisesRegex(SystemExit, "invalid Testing preparation mode"):
                    testing_poll.main()
            run.side_effect = Pending("synthetic waiting")
            with patch.dict(os.environ, env, clear=True):
                self.assertEqual(testing_poll.main(), 0)
            with patch.dict(os.environ, env | {"ROOMSCANNER_TESTING_REHEARSAL_PREPARE_ONLY": "true"}, clear=True):
                self.assertEqual(testing_poll.main(), 1)
        self.assertEqual(run.call_count, 4)


class ControllerDiagnostics(unittest.TestCase):
    def run_main(self, environment, *, argv=None, read_error=None, poll_effect=None):
        stdout, stderr = io.StringIO(), io.StringIO()
        with (patch.dict(os.environ, environment, clear=True),
              patch.object(sys, "argv", argv or ["testing_poll", "--workflow-id", str(ID),
                                                  "--state-dir", "synthetic-fixture"]),
              patch.object(sys, "stdout", stdout), patch.object(sys, "stderr", stderr),
              patch.object(Path, "read_text", return_value="synthetic-fixture-token",
                           side_effect=read_error),
              patch.object(testing_poll, "locked", return_value=suppress()),
              patch.object(testing_poll, "poll", side_effect=poll_effect) as run):
            try:
                code = testing_poll.main()
            except SystemExit as error:
                code = error.code
        return code, stdout.getvalue(), stderr.getvalue(), run.call_count

    def test_setup_failures_are_bounded_and_do_not_start_a_poll(self):
        audit = {"ROOMSCANNER_PUBLIC_SOURCE_AUDITED": "true"}
        credential_env = dict(audit, CREDENTIALS_DIRECTORY="private-fixture-path")
        cases = [({}, None, None, 1, "public-source-gate"),
                 (audit, None, None, 1, "credential-setup"),
                 (credential_env, None, FileNotFoundError("private-fixture-path"), 1, "credential-setup"),
                 (credential_env, None, BlockingIOError("private-fixture-path"), 1, "credential-setup"),
                 (audit, ["testing_poll", "--workflow-id", "secret-fixture"], None, 2, "arguments")]
        for environment, argv, read_error, expected, stage in cases:
            with self.subTest(stage=stage):
                code, stdout, stderr, calls = self.run_main(environment, argv=argv, read_error=read_error)
                self.assertEqual((code, stdout, calls), (expected, "", 0))
                self.assertIn("Testing controller refused; stage=" + stage + "\n", stderr)
                self.assertNotIn("private-fixture", stderr)
                self.assertNotIn("secret-fixture", stderr)
                self.assertNotIn("Traceback", stderr)

    def test_process_boundary_never_forwards_unknown_exception_or_waiting_text(self):
        env = {"ROOMSCANNER_PUBLIC_SOURCE_AUDITED": "true", "CREDENTIALS_DIRECTORY": "fixture"}
        secret = "https://signed-storage.example.invalid/private-fixture-token"
        code, stdout, stderr, calls = self.run_main(env, poll_effect=RuntimeError(secret))
        self.assertEqual((code, stdout, calls), (1, "", 1))
        self.assertEqual(stderr, "testing rollout refused; the previous successful checkpoint remains authoritative\n"
                                 "Testing controller refused; stage=controller-startup\n")
        for error, expected in [(Pending(secret), "waiting: release pending\n"),
                                (Pending("latest canonical attempt for this exact main is not green"),
                                 "waiting: latest canonical attempt for this exact main is not green\n"),
                                (BlockingIOError(secret), "waiting: controller lock or local resource busy\n")]:
            with self.subTest(expected=expected):
                code, stdout, stderr, calls = self.run_main(env, poll_effect=error)
                self.assertEqual((code, stdout, stderr, calls), (0, expected, "", 1))

    def test_preparation_waiting_is_nonzero_and_never_logs_unknown_details(self):
        env = {"ROOMSCANNER_PUBLIC_SOURCE_AUDITED": "true", "CREDENTIALS_DIRECTORY": "fixture",
               "ROOMSCANNER_TESTING_REHEARSAL_PREPARE_ONLY": "true"}
        secret = "https://signed-storage.example.invalid/private-fixture-token"
        for error, expected in [(Pending(secret), "waiting: release pending\n"),
                                (Pending("latest canonical attempt for this exact main is not green"),
                                 "waiting: latest canonical attempt for this exact main is not green\n"),
                                (BlockingIOError(secret), "waiting: controller lock or local resource busy\n")]:
            with self.subTest(expected=expected):
                code, stdout, stderr, calls = self.run_main(env, poll_effect=error)
                self.assertEqual((code, stdout, stderr, calls), (1, expected, "", 1))

    def test_invalid_preparation_mode_is_refused_with_fixed_stage_before_poll(self):
        env = {"ROOMSCANNER_PUBLIC_SOURCE_AUDITED": "true", "CREDENTIALS_DIRECTORY": "fixture",
               "ROOMSCANNER_TESTING_REHEARSAL_PREPARE_ONLY": "private-fixture-mode"}
        code, stdout, stderr, calls = self.run_main(env)
        self.assertEqual((code, stdout, calls), ("invalid Testing preparation mode", "", 0))
        self.assertEqual(stderr, "Testing controller refused; stage=preparation-mode\n")
        self.assertNotIn("private-fixture", stderr)

    def test_artifact_and_transport_stages_do_not_advance_on_failure(self):
        with TemporaryDirectory() as temp:
            root = Path(temp)
            for injected_stage, failing in [("artifact-download", "download"),
                                             ("artifact-verification", "materialize"),
                                             ("transport-apply", "submit")]:
                with self.subTest(stage=injected_stage):
                    api = API()
                    api.add(C, A, WEB, 10)
                    def transport(*args):
                        if args == ("--current",):
                            return A
                        if failing == "submit":
                            raise Refused("synthetic private transport details")
                        self.fail("artifact failure must not reach transport submission")
                    sign = Mock(side_effect=lambda _, __, dst: dst.write_bytes(b"synthetic signature"))
                    error = OSError("synthetic private details")
                    selected = patch.object(api, "download", side_effect=error) if failing == "download" else (
                        patch.object(testing_poll, "materialize", side_effect=error) if failing == "materialize"
                        else suppress())
                    with selected, self.assertRaises((Refused, OSError)):
                        poll(api, ID, transport, root, root / "unused-key", sign)
                    self.assertEqual(testing_poll.CONTROLLER_STAGE, injected_stage)
                    if failing != "submit":
                        sign.assert_not_called()

    def test_digest_and_subprocess_outputs_remain_private(self):
        github = testing_poll.Github("synthetic-fixture-token")
        with TemporaryDirectory() as temp:
            archive = Path(temp) / "fixture.zip"
            with patch.object(github.client, "open", return_value=io.BytesIO(b"synthetic")):
                with self.assertRaisesRegex(Refused, "digest mismatch"):
                    github.download({"id": 1, "digest": "sha256:" + "0" * 64}, archive)
            self.assertEqual(testing_poll.CONTROLLER_STAGE, "artifact-digest")
        with patch.object(testing_poll.subprocess, "check_output", return_value=A) as runner:
            self.assertEqual(testing_poll.transport_cmd("--current"), A)
            self.assertEqual(runner.call_args.kwargs["stderr"], subprocess.PIPE)
        with patch.object(testing_poll.subprocess, "run") as signer:
            testing_poll.sign_manifest("unused-key", "unused-data", "unused-signature")
            self.assertTrue(signer.call_args.kwargs["capture_output"])
            self.assertTrue(signer.call_args.kwargs["check"])


class OperatorDiagnostics(unittest.TestCase):
    def test_only_first_framed_allowlisted_adapter_stage_reaches_operator_stderr(self):
        stderr = io.StringIO()
        process = Mock(returncode=1)
        context_manager = Mock()
        context_manager.__enter__ = Mock(return_value=process)
        context_manager.__exit__ = Mock(return_value=False)
        cases = [
            ("RS_TESTING_FAILURE_STAGE=bundle-validation\n"
             "Testing deployment failed: secret-path / bearer fixture\n", "bundle-validation"),
            ("RS_TESTING_FAILURE_STAGE=archive-provenance\n"
             "Testing deployment failed: private-fixture\n", "archive-provenance"),
            ("Testing deployment failed: legacy fixture\n"
             "RS_TESTING_FAILURE_STAGE=rollback-verification\n", "unknown"),
            ("RS_TESTING_FAILURE_STAGE=workload-apply\nuntrusted trailing fixture\n", "unknown"),
            ("RS_TESTING_FAILURE_STAGE=private-fixture\nTesting deployment failed: raw\n", "unknown"),
            ("RS_TESTING_FAILURE_STAGE=rollback-verification\n", "unknown"),
            ("RS_TESTING_FAILURE_STAGE=rollback-verification", "unknown"),
            ("RS_TESTING_FAILURE_STAGE=bundle-validation\nTesting deployment failed: partial", "unknown"),
            ("legacy adapter diagnostic containing private-fixture\n", "unknown"),
        ]
        for child_output, stage in cases:
            with self.subTest(stage=stage):
                stderr.seek(0)
                stderr.truncate(0)
                process.communicate.return_value = ("untrusted child stdout fixture", child_output)
                with (patch.object(testing_transport.subprocess, "Popen", return_value=context_manager),
                      patch.object(sys, "stderr", stderr),
                      self.assertRaises(subprocess.CalledProcessError)):
                    testing_transport.local_apply("--current")
                self.assertEqual(stderr.getvalue(), "Testing apply refused; stage=" + stage + "\n")

    def test_intake_returns_generic_public_error_and_logs_only_fixed_operator_reason(self):
        cases = [(ValueError("different signed artifact for same revision; retain original for recovery"),
                  "retained-manifest-conflict"),
                 (OSError("private-fixture-address"), "unknown")]
        for error, stage in cases:
            with self.subTest(stage=stage):
                stdout, stderr = io.StringIO(), io.StringIO()
                with (patch.object(sys, "argv", ["testing_transport", "--serve"]),
                      patch.object(sys, "stdin", Mock(buffer=io.BytesIO(("apply " + C + "\n").encode()))),
                      patch.object(sys, "stdout", stdout), patch.object(sys, "stderr", stderr),
                      patch.object(testing_transport.os, "open", return_value=3),
                      patch.object(testing_transport.os, "close"),
                      patch.object(testing_transport.signal, "signal"),
                      patch.object(testing_transport.signal, "setitimer"),
                      patch.object(testing_transport.fcntl, "flock"),
                      patch.object(testing_transport, "receive", side_effect=error)):
                    self.assertEqual(testing_transport.main(), 1)
                self.assertEqual(stdout.getvalue(), "error\n")
                self.assertEqual(stderr.getvalue(), "Testing intake refused; stage=" + stage + "\n")


class ApplyTimeLimit(unittest.TestCase):
    """The deployer must get time to roll back. A plain kill leaves Testing half updated."""

    def setUp(self):
        temp = TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.path = Path(temp.name)

    def deployer(self, on_stop):
        script = self.path / "apply"
        script.write_text(f"""#!{sys.executable}
import signal, sys, time
from pathlib import Path
def stop(*_):
    {on_stop}
signal.signal(signal.SIGTERM, stop)
for _ in range(100):  # ends by itself, so a lost limit fails the test instead of hanging it
    time.sleep(0.05)
""")
        script.chmod(0o755)
        for name, value in (("APPLY", str(script)), ("APPLY_LIMIT", 1), ("ROLLBACK_LIMIT", 1)):
            patcher = patch.object(testing_transport, name, value)
            patcher.start()
            self.addCleanup(patcher.stop)

    def test_late_update_rolls_back_before_it_ends(self):
        marker = self.path / "rolled-back"
        self.deployer(f"Path({str(marker)!r}).touch(); sys.exit(1)")
        with self.assertRaises(subprocess.CalledProcessError):
            testing_transport.local_apply("--source-sha", C)
        self.assertTrue(marker.exists())

    def test_update_that_completes_during_the_stop_is_accepted(self):
        self.deployer("print('done'); sys.exit(0)")
        self.assertEqual(testing_transport.local_apply("--source-sha", C), "done\n")

    def test_deployer_that_ignores_the_stop_is_killed(self):
        self.deployer("pass")
        with self.assertRaises(subprocess.TimeoutExpired):
            testing_transport.local_apply("--source-sha", C)

    def upload(self, seconds):
        """Serve one signed upload that takes this long to arrive."""
        blob = io.BytesIO()
        with tarfile.open(fileobj=blob, mode="w", format=tarfile.USTAR_FORMAT) as out:
            for name in ("testing-manifest.json", "testing-manifest.sig"):
                member = tarfile.TarInfo(name)
                member.size = 2
                out.addfile(member, io.BytesIO(b"{}"))
        inbox = self.path / "inbox"
        inbox.mkdir()
        reading, writing = os.pipe()

        def sender():
            with suppress(BrokenPipeError), open(writing, "wb") as link:
                link.write(f"apply {C}\n".encode())
                link.flush()
                time.sleep(seconds)
                link.write(blob.getvalue())

        thread = threading.Thread(target=sender)
        thread.start()
        self.addCleanup(thread.join)
        with (open(reading, "rb") as source, patch.object(testing_transport, "INBOX", inbox),
              patch.object(testing_transport, "UPLOAD_LIMIT", 1)):
            testing_transport.serve(source)

    def test_slow_upload_leaves_the_rollback_its_full_time(self):
        marker = self.path / "rolled-back"
        # Upload, update and rollback together pass every single limit, but none passes its own.
        self.deployer(f"time.sleep(0.6); Path({str(marker)!r}).touch(); sys.exit(1)")
        with self.assertRaises(subprocess.CalledProcessError):
            self.upload(seconds=0.6)
        self.assertTrue(marker.exists())

    def test_upload_that_takes_too_long_never_reaches_the_deployer(self):
        with patch.object(testing_transport, "local_apply", side_effect=self.fail), self.assertRaises(TimeoutError):
            self.upload(seconds=1.5)
        self.assertEqual(list((self.path / "inbox").iterdir()), [])

    def test_each_outer_limit_outlasts_the_one_inside_it(self):
        units = Path(__file__).parents[2] / "infra/testing-cd"

        def minutes(name, key):
            return 60 * int(re.search(rf"^{key}=(\d+)min$", (units / name).read_text(), re.M)[1])

        # The guest's service starts before the upload, so its limit has to cover all three.
        limits = [testing_transport.UPLOAD_LIMIT + testing_transport.APPLY_LIMIT + testing_transport.ROLLBACK_LIMIT,
                  minutes("roomscanner-testing-ingress@.service", "RuntimeMaxSec"),
                  testing_ingress.ANSWER_LIMIT, testing_transport.SEND_LIMIT, testing_poll.TRANSPORT_LIMIT,
                  minutes("roomscanner-testing-poll.service", "TimeoutStartSec")]
        self.assertEqual(limits, sorted(set(limits)))


if __name__ == "__main__":
    unittest.main()
