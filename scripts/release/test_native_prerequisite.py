"""Linux shell native precheck, with real jq+grep and no live credentials/daemon/network."""
from pathlib import Path
import hashlib,json,os,subprocess,tempfile,unittest
SCRIPT=Path(__file__).with_name("deploy.sh").resolve()
SOURCE="a"*40;DIGEST="sha256:"+"c"*64
class NativePrerequisite(unittest.TestCase):
    def setUp(self):
        self.tmp=tempfile.TemporaryDirectory();self.addCleanup(self.tmp.cleanup);self.root=Path(self.tmp.name)
        (self.root/"infra").mkdir();(self.root/"bin").mkdir()
        for n in ("compose.dev.yml","compose.deploy.yml","compose.vm.yml","compose.ingress.yml","compose.production-mail-auth.yml"):(self.root/"infra"/n).write_text("")
        fake=self.root/"bin/docker";fake.write_text("#!/bin/sh\nexit 99\n");fake.chmod(0o700)
        self.env={"PATH":str(self.root/"bin")+":/usr/bin:/bin","HOME":str(self.root),"ROOMSCANNER_DEPLOY_ROOT":str(self.root),"LANG":"C"}
    def invoke(self,role="backend-b",component="event-service",values=None,args=None):
        if values is None:values=["REGISTRY_PASSWORD="+"1"*64,"EVENT_PASSWORD="+"2"*64]
        for n,body in ((".env.vm","\n".join(values)+"\n"),("vm-role",role+"\n")):
            p=self.root/n;p.write_text(body);p.chmod(0o600)
        record=self.root/"candidate.json";tag=component+"/v0.0.4"
        record.write_text(json.dumps(dict(commit=SOURCE,component=component,digest=DIGEST,image="ghcr.io/isys3462-squad10hn/customer-"+component,version="v0.0.4")))
        cmd=["bash",str(SCRIPT),"--check-prerequisites",*(args or [str(record),SOURCE,tag])]
        result=subprocess.run(cmd,env=self.env,capture_output=True,timeout=4)
        for v in values:
            if "=" in v and len(v.split("=",1)[1])>7:self.assertNotIn(v.split("=",1)[1].encode(),result.stdout+result.stderr)
        self.assertFalse((self.root/"deployed").exists(),"read-only validator created native lock/state")
        return result
    def test_all_11_placements_both_lengths(self):
        for role,cs in {"infra":["service-registry","api-gateway"],"web":["web"],"backend-a":["identity-service","review-service","discovery-service","commerce-service"],"backend-b":["identity-service","review-service","event-service","notification-service"]}.items():
            for c in cs:
                for l in (48,64):
                    v=["REGISTRY_PASSWORD="+"1"*l]
                    if c.endswith("-service"):v+=[c[:-8].upper()+"_PASSWORD="+"2"*l]
                    with self.subTest(role=role,c=c,n=l):
                        r=self.invoke(role,c,v);self.assertEqual((r.returncode,r.stdout),(0,b"native prerequisites passed\n"),r.stderr)
    def test_invalid_and_duplicates(self):
        a="1"*64;b="2"*48
        for inputs in (["REGISTRY_PASSWORD="+a],["REGISTRY_PASSWORD="+a,"EVENT_PASSWORD="+a],
                       *[["REGISTRY_PASSWORD="+a,"EVENT_PASSWORD="+s] for s in ("2"*47,"2"*49,"2"*63,"2"*65,"G"*48,"A"*64,"2"*47+" ","","2"*47+"$")],
                       *[["REGISTRY_PASSWORD="+a,"EVENT_PASSWORD="+b,bad] for bad in ("EVENT_PASSWORD="+b,"export EVENT_PASSWORD="+a,"EVENT_PASSWORD : "+a,"EVENT_PASSWORD"," EVENT_PASSWORD= "+b)]):
            with self.subTest(lengths=list(map(len,inputs))):self.assertNotEqual(self.invoke(values=inputs).returncode,0)
    def test_invalid_role_unknown_components_and_store_mode(self):
        for role,c in (("backend-a","event-service"),("backend-b","ghost-service"),("web","event-service")):
            self.assertNotEqual(self.invoke(role,c).returncode,0)
        self.assertNotEqual(self.invoke(args=["init-stores",SOURCE,"event-service/v0.0.4"]).returncode,0)
    def test_caller_cannot_request_unknown_or_duplicate_keys(self):
        text=SCRIPT.read_text();fn=text[text.index("require_credentials() {"):text.index('if [[ "$1" == init-stores')];p=self.root/".env.vm";p.write_text("EVENT_PASSWORD="+"a"*64+"\nOTHER_PASSWORD="+"b"*64+"\n")
        for args in (["OTHER_PASSWORD"],["EVENT_PASSWORD","EVENT_PASSWORD"]):
            r=subprocess.run(["bash","-c",'env_file="$1";shift;'+fn+'\nrequire_credentials "$@"',"bash",str(p),*args],capture_output=True);self.assertNotEqual(r.returncode,0);self.assertNotIn(("a"*64).encode(),r.stderr+r.stdout);self.assertNotIn(("b"*64).encode(),r.stderr+r.stdout)
if __name__=="__main__":unittest.main()
