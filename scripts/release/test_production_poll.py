import hashlib
import json
from pathlib import Path
import sys
from tempfile import TemporaryDirectory
import time
import unittest
from unittest.mock import patch
from urllib.error import URLError
from zipfile import ZipFile

import production_poll
from production_poll import HOSTS, Refused, SshServers, newest_releases, poll
from test_testing_poll import gz_image
from testing_poll import REPO_ID, REPOSITORY

COMMIT, MAIN = "a" * 40, "b" * 40
DIGEST = "sha256:" + "d" * 64


def release(tag, **changes):
    return {"tag_name": tag, "draft": False, "prerelease": False, **changes}


class API:
    """GitHub as the controller sees it: releases, their build runs, and artifacts."""

    def __init__(self, *tags):
        self.releases = [release(tag) for tag in tags]
        self.run_changes, self.record_changes = {}, {}
        self.on_main = True
        self.built = True
        self.expired = False
        self.reruns = 0
        self.image_label = COMMIT
        self.downloads, self.downloaded_ids = [], []

    def data(self, endpoint):
        if endpoint.startswith("/releases?"):
            return self.releases if endpoint.endswith("page=1") else []
        raise AssertionError(endpoint)

    def release_runs(self, tag):
        if not self.built:
            return []
        repo = {"id": REPO_ID, "full_name": REPOSITORY}
        run = {"id": 7, "head_sha": COMMIT, "path": ".github/workflows/release.yml",
               "event": "release", "head_branch": tag, "repository": repo, "head_repository": repo,
               "status": "completed", "conclusion": "success", "run_attempt": 1}
        return [run | self.run_changes]

    def branch(self):
        return MAIN

    def ancestor(self, base, head):
        return self.on_main and (base, head) == (COMMIT, MAIN)

    def artifacts(self, run):
        component = run["head_branch"].partition("/")[0]
        return [{"id": attempt * 10 + number, "name": f"{kind}-{component}", "expired": self.expired,
                 "digest": DIGEST, "tag": run["head_branch"]}
                for attempt in range(self.reruns + 1) for number, kind in enumerate(("image", "release"), 1)]

    def download(self, artifact, dest):
        self.downloads.append(artifact["name"])
        self.downloaded_ids.append(artifact["id"])
        component, _, version = artifact["tag"].partition("/")
        with ZipFile(dest, "x") as out:
            if artifact["name"].startswith("release-"):
                record = {"component": component, "version": version, "commit": COMMIT, "digest": DIGEST,
                          "image": f"ghcr.io/isys3462-squad10hn/customer-{component}"}
                out.writestr("component-release.json", json.dumps(record | self.record_changes))
                return
            archive = dest.with_suffix(".source")
            gz_image(archive, component, COMMIT, label=self.image_label)
            out.write(archive, f"{component}.tar.gz")
            checksum = hashlib.sha256(archive.read_bytes()).hexdigest()
            out.writestr(f"{component}.sha256", f"{checksum}  ci-images/{component}.tar.gz\n")


class Servers:
    def __init__(self, version="v0.0.2"):
        self.state = {role: {c: {"version": version, "failed": None} for c in components}
                      for role, components in HOSTS.items()}
        self.applied, self.manifests = [], []
        self.unreachable, self.rejecting = set(), set()

    def current(self, role):
        if role in self.unreachable:
            raise OSError("unreachable")
        return self.state[role]

    def apply(self, role, bundle):
        manifest = json.loads((bundle / "manifest.json").read_text())
        assert (bundle / "manifest.sig").read_bytes() == b"signed"
        assert hashlib.sha256((bundle / "image.tar.gz").read_bytes()).hexdigest() == manifest["archive"]
        self.applied.append((role, manifest["component"], manifest["version"]))
        self.manifests.append(manifest)
        if role in self.rejecting:
            raise RuntimeError("rolled back")
        self.state[role][manifest["component"]]["version"] = manifest["version"]


class ProductionPoll(unittest.TestCase):
    def tick(self, api, servers):
        def sign(_key, _data, signature):
            signature.write_bytes(b"signed")
        with TemporaryDirectory() as state:
            result = poll(api, servers, Path(state), Path("key"), sign)
            self.assertEqual([], list(Path(state).iterdir()), "downloads must be cleaned up")
            return result

    def test_new_release_is_deployed_without_approval(self):
        servers = Servers()
        messages, healthy = self.tick(API("commerce-service/v0.0.3"), servers)
        self.assertTrue(healthy, messages)
        self.assertEqual([("backend-a", "commerce-service", "v0.0.3")], servers.applied)
        self.assertEqual({"schema": 1, "target": "roomscanner-production", "role": "backend-a",
                          "component": "commerce-service", "version": "v0.0.3", "commit": COMMIT,
                          "image": "ghcr.io/isys3462-squad10hn/customer-commerce-service",
                          "digest": DIGEST}, {k: v for k, v in servers.manifests[0].items() if k != "archive"})

    def test_release_reaches_every_server_running_the_service_with_one_download(self):
        api, servers = API("identity-service/v0.0.3"), Servers()
        self.tick(api, servers)
        self.assertEqual(["backend-a", "backend-b"], [role for role, _, _ in servers.applied])
        self.assertEqual(1, api.downloads.count("image-identity-service"))

    def test_nothing_is_downloaded_when_everything_is_current(self):
        api, servers = API("web/v0.0.2"), Servers()
        self.assertTrue(self.tick(api, servers)[1])
        self.assertEqual(([], []), (servers.applied, api.downloads))

    def test_an_older_release_never_replaces_a_newer_version(self):
        servers = Servers(version="v0.0.9")
        self.tick(API("web/v0.0.3"), servers)
        self.assertEqual([], servers.applied)

    def test_newest_means_highest_version_number(self):
        api = API("web/v0.0.9", "web/v0.0.10", "web/v0.0.2")
        self.assertEqual({"web": "v0.0.10"}, newest_releases(api))

    def test_drafts_prereleases_and_foreign_tags_are_ignored(self):
        api = API("unknown/v1.0.0", "web/latest", "v9.9.9")
        api.releases += [release("web/v3.0.0", draft=True), release("web/v2.0.0", prerelease=True)]
        self.assertEqual({}, newest_releases(api))

    def test_unfinished_release_build_waits_without_failing(self):
        api, servers = API("web/v0.0.3"), Servers()
        api.run_changes = {"status": "in_progress", "conclusion": None}
        messages, healthy = self.tick(api, servers)
        self.assertTrue(healthy)
        self.assertIn("web v0.0.3", messages[0])
        self.assertEqual([], servers.applied)

    def test_release_without_a_build_yet_waits(self):
        api, servers = API("web/v0.0.3"), Servers()
        api.built = False
        self.assertTrue(self.tick(api, servers)[1])
        self.assertEqual([], servers.applied)

    def test_rerun_release_build_uses_its_latest_files(self):
        api, servers = API("web/v0.0.3"), Servers()
        api.reruns = 1
        self.assertTrue(self.tick(api, servers)[1])
        self.assertEqual({11, 12}, set(api.downloaded_ids))

    def test_expired_image_is_refused_with_the_way_out(self):
        api, servers = API("web/v0.0.3"), Servers()
        api.expired = True
        messages, healthy = self.tick(api, servers)
        self.assertFalse(healthy)
        self.assertIn("publish a newer release", messages[0])

    def test_release_published_during_a_deployment_is_picked_up_next_time(self):
        api, servers = API("web/v0.0.3"), Servers()
        original = servers.apply
        def publish_during_apply(role, bundle):
            api.releases.append(release("web/v0.0.4"))
            original(role, bundle)
        servers.apply = publish_during_apply
        self.tick(api, servers)
        servers.apply = original
        self.tick(api, servers)
        self.assertEqual(["v0.0.3", "v0.0.4"], [version for _, _, version in servers.applied])

    def test_deleted_release_does_not_bring_back_the_one_before(self):
        servers = Servers()
        self.tick(API("web/v0.0.3", "web/v0.0.4"), servers)
        self.assertEqual([], self.tick(API("web/v0.0.3"), servers)[0])
        self.assertEqual([("web", "web", "v0.0.4")], servers.applied)

    def test_github_failure_while_downloading_changes_nothing(self):
        api, servers = API("web/v0.0.3"), Servers()
        api.download = lambda *_: (_ for _ in ()).throw(URLError("https://storage.example/?sig=secret"))
        messages, healthy = self.tick(api, servers)
        self.assertFalse(healthy)
        self.assertNotIn("secret", messages[0])
        self.assertEqual([], servers.applied)

    def test_failed_or_foreign_release_build_is_refused(self):
        for change in ({"conclusion": "failure"}, {"event": "workflow_dispatch"},
                       {"path": ".github/workflows/other.yml"}, {"head_repository": {"id": 1, "full_name": "x/y"}}):
            with self.subTest(change):
                api, servers = API("web/v0.0.3"), Servers()
                api.run_changes = change
                self.assertFalse(self.tick(api, servers)[1])
                self.assertEqual([], servers.applied)

    def test_release_outside_reviewed_main_is_refused(self):
        api, servers = API("web/v0.0.3"), Servers()
        api.on_main = False
        self.assertFalse(self.tick(api, servers)[1])
        self.assertEqual([], servers.applied)

    def test_release_record_must_match_the_tag_and_commit(self):
        for change in ({"component": "api-gateway"}, {"version": "v0.0.4"}, {"commit": "c" * 40},
                       {"image": "ghcr.io/other/web"}, {"digest": "latest"}, {"extra": "x"}):
            with self.subTest(change):
                api, servers = API("web/v0.0.3"), Servers()
                api.record_changes = change
                self.assertFalse(self.tick(api, servers)[1])
                self.assertEqual([], servers.applied)

    def test_image_built_from_another_commit_is_refused(self):
        api, servers = API("web/v0.0.3"), Servers()
        api.image_label = "c" * 40
        self.assertFalse(self.tick(api, servers)[1])
        self.assertEqual([], servers.applied)

    def test_a_version_that_already_failed_is_not_retried(self):
        api, servers = API("web/v0.0.3"), Servers()
        servers.state["web"]["web"]["failed"] = "v0.0.3"
        messages, healthy = self.tick(api, servers)
        self.assertFalse(healthy)
        self.assertIn("publish a newer release", messages[0])
        self.assertEqual(([], []), (servers.applied, api.downloads))

    def test_a_release_after_a_failed_one_is_deployed(self):
        servers = Servers()
        servers.state["web"]["web"]["failed"] = "v0.0.3"
        self.assertTrue(self.tick(API("web/v0.0.4"), servers)[1])
        self.assertEqual([("web", "web", "v0.0.4")], servers.applied)

    def test_failure_on_the_first_server_protects_the_second(self):
        servers = Servers()
        servers.rejecting = {"backend-a"}
        self.assertFalse(self.tick(API("review-service/v0.0.3"), servers)[1])
        self.assertEqual([("backend-a", "review-service", "v0.0.3")], servers.applied)

    def test_a_failed_service_on_one_server_is_not_started_on_the_other(self):
        servers = Servers()
        servers.state["backend-b"]["review-service"]["failed"] = "v0.0.3"
        self.assertFalse(self.tick(API("review-service/v0.0.3"), servers)[1])
        self.assertEqual([], servers.applied)

    def test_one_bad_service_does_not_block_the_others(self):
        servers = Servers()
        servers.rejecting = {"backend-a"}
        self.assertFalse(self.tick(API("commerce-service/v0.0.3", "web/v0.0.3"), servers)[1])
        self.assertIn(("web", "web", "v0.0.3"), servers.applied)

    def test_damaged_download_does_not_block_the_others(self):
        api, servers = API("commerce-service/v0.0.3", "web/v0.0.3"), Servers()
        original = api.download
        def damage_commerce(artifact, dest):
            original(artifact, dest)
            if "commerce" in artifact["name"]:
                dest.write_bytes(b"not a zip")
        api.download = damage_commerce
        self.assertFalse(self.tick(api, servers)[1])
        self.assertEqual([("web", "web", "v0.0.3")], servers.applied)

    def test_unreachable_server_skips_only_its_services(self):
        servers = Servers()
        servers.unreachable = {"backend-b"}
        self.assertFalse(self.tick(API("identity-service/v0.0.3", "web/v0.0.3"), servers)[1])
        self.assertEqual([("web", "web", "v0.0.3")], servers.applied)

    def test_registry_goes_first_and_web_last(self):
        servers = Servers()
        self.tick(API("web/v0.0.3", "api-gateway/v0.0.3", "event-service/v0.0.3", "service-registry/v0.0.3"), servers)
        self.assertEqual(["service-registry", "event-service", "api-gateway", "web"],
                         [component for _, component, _ in servers.applied])


class Command(unittest.TestCase):
    def run_main(self, state, **changes):
        (state / "github-read-token").write_text("token")
        arguments = ["production_poll.py", "--state-dir", str(state), "--ssh-config", "/dev/null"]
        with patch.object(sys, "argv", arguments), patch.dict("os.environ", CREDENTIALS_DIRECTORY=str(state)), \
                patch("builtins.print") as output, patch.multiple(production_poll, **changes):
            code = production_poll.main()
        return code, " ".join(str(call.args[0]) for call in output.call_args_list)

    def test_github_outage_is_reported_without_details(self):
        def outage(*_):
            raise URLError("secret")
        with TemporaryDirectory() as state:
            code, output = self.run_main(Path(state), poll=outage)
        self.assertEqual(1, code)
        self.assertIn("GitHub", output)
        self.assertNotIn("secret", output)

    def test_overlapping_check_waits(self):
        with TemporaryDirectory() as state, production_poll.locked(Path(state) / "production.lock"):
            code, output = self.run_main(Path(state), poll=lambda *_: self.fail("must not run"))
        self.assertEqual(0, code)
        self.assertIn("still running", output)

    def test_files_left_by_a_killed_check_are_removed(self):
        with TemporaryDirectory() as state:
            left_over = Path(state) / "release-old"
            left_over.mkdir()
            (left_over / "image.zip").write_text("x")
            code, output = self.run_main(Path(state), poll=lambda *_: ([], True))
            self.assertFalse(left_over.exists())
        self.assertEqual((0, "every service runs its newest release"), (code, output))


class Transport(unittest.TestCase):
    def servers(self, script):
        return SshServers(lambda role: [sys.executable, "-c", script, role])

    def test_bundle_is_sent_signature_first(self):
        with TemporaryDirectory() as temp:
            received, bundle = Path(temp) / "received", Path(temp) / "bundle"
            bundle.mkdir()
            for name in ("image.tar.gz", "manifest.json", "manifest.sig"):
                (bundle / name).write_text(name)
            save = f"import sys; open({str(received)!r}, 'wb').write(sys.stdin.buffer.read())"
            self.servers(save).apply("web", bundle)
            with received.open("rb") as stream:
                self.assertEqual(b"apply 13 12 12\nmanifest.jsonmanifest.sigimage.tar.gz", stream.read())

    def test_stuck_server_is_given_up(self):
        never_reads = "import time; time.sleep(20)"
        never_answers = "import sys, time; sys.stdin.buffer.read(); time.sleep(20)"
        with TemporaryDirectory() as temp, patch.object(production_poll, "APPLY_SECONDS", 1):
            for name in production_poll.BUNDLE:
                (Path(temp) / name).write_bytes(b"x" * 1_000_000)
            for script in (never_reads, never_answers):
                with self.subTest(script):
                    started = time.monotonic()
                    with self.assertRaises(Refused):
                        self.servers(script).apply("web", Path(temp))
                    self.assertLess(time.monotonic() - started, 10)

    def test_server_refusal_is_an_error(self):
        with TemporaryDirectory() as temp:
            for name in ("image.tar.gz", "manifest.json", "manifest.sig"):
                (Path(temp) / name).write_text(name)
            with self.assertRaises(Refused):
                self.servers("import sys; sys.stdin.buffer.read(); sys.exit(1)").apply("web", Path(temp))

    def test_current_must_describe_exactly_the_services_of_that_server(self):
        answer = {"web": {"version": "v0.0.2", "failed": None}}
        self.assertEqual(answer, self.servers(f"print({json.dumps(json.dumps(answer))})").current("web"))
        for bad in ({}, {"web": {"version": "latest", "failed": None}}, {**answer, "api-gateway": answer["web"]}):
            with self.subTest(bad), self.assertRaises(Refused):
                self.servers(f"print({json.dumps(json.dumps(bad))})").current("web")


if __name__ == "__main__":
    unittest.main()
