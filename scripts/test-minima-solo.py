#!/usr/bin/env python3
"""Exercise the bundled Minima command path on a fresh disposable solo chain.

Usage: python3 scripts/test-minima-solo.py JAVA JAR_CLASSPATH
Supply the bundled Minima JAR and the Android build's H2 and BouncyCastle JARs.
Only public verdicts are printed. The fixture cannot reuse an operator wallet.
"""

import json
import os
import pathlib
import select
import shutil
import subprocess
import sys
import tempfile
import time
work = pathlib.Path(tempfile.mkdtemp(prefix="trackium-solo-"))
argv = [
    sys.argv[1], "-Djava.awt.headless=true", "-cp", sys.argv[2], "org.minima.Minima",
    "-data", str(work), "-solo", "-noconnect", "-host", "127.0.0.1",
    "-port", "19106", "-dbpassword", "disposable-local-test",
]
p = subprocess.Popen(argv, stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
received = ""
def command(line, timeout=20):
    global received
    p.stdin.write((line + "\n").encode())
    p.stdin.flush()
    verb = line.split()[0]
    end = time.monotonic()+timeout
    while time.monotonic()<end:
        for start in [i for i in range(len(received)) if received.startswith('{\n  "command":',i)]:
            try:
                result,length = json.JSONDecoder().raw_decode(received[start:])
            except ValueError:
                continue
            if result["command"] == verb:
                received = received[start+length:]
                if not result["status"]:
                    raise RuntimeError((verb,result.get("error"),result.get("message")))
                return result["response"]
        if select.select([p.stdout],[],[],0.25)[0]:
            chunk = os.read(p.stdout.fileno(),8192)
            if not chunk:
                raise RuntimeError("Node stopped")
            received += chunk.decode(errors="replace")
    raise TimeoutError(verb)
try:
    status=command("status",40)
    assert "-TEST." in status["version"], "Must run on private TEST chain"
    print("version",status["version"],flush=True)
    address=command("coins relevant:true tokenid:0x00")[0]["address"]
    wire="0x"+"0174524b"+("ab"*32)+("00"*3)
    command("txncreate id:trackium-private")
    command(f"txnaddamount id:trackium-private amount:0.001 address:{address} fromaddress:{address} tokenid:0x00 burn:0 storestate:true")
    command(f"txnstate id:trackium-private port:250 value:{wire}")
    command("txnbasics id:trackium-private")
    command("txnsign id:trackium-private publickey:auto",60)
    result=command("txncheck id:trackium-private")
    verdict={key:result[key] for key in ("validtransaction","validamounts","allsignaturesvalid")}
    verdict.update({key:result["valid"][key] for key in ("scripts","mmrproofs")})
    print("signed transaction verdict",verdict,flush=True)
    assert all(x is True for x in verdict.values())
    mined=command("txnmine id:trackium-private",90)
    assert len(mined["txpowid"])==66
    print("private chain mined artifact exists",flush=True)
    command("txnminepost data:"+mined["data"],90)
    print("private chain broadcast accepted",flush=True)
    deadline=time.monotonic()+55
    while time.monotonic()<deadline:
        response=command("txpow onchain:"+mined["txpowid"])
        if response.get("found") is True or response.get("onchain") is True:
            print("private chain inclusion observed",flush=True)
            break
        time.sleep(3)
    else:
        raise TimeoutError("Private chain inclusion was not observed")
    command("txndelete id:trackium-private")
finally:
    try:
        p.stdin.write(b"quit\n")
        p.stdin.flush()
        p.wait(10)
    except (BrokenPipeError, subprocess.TimeoutExpired):
        p.kill()
        p.wait()
    shutil.rmtree(work)
