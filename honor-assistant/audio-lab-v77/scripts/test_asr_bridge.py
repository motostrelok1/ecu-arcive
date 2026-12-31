"""No real microphone or models: test bridge protocol and persistent-process lifecycle."""
import json
from pathlib import Path
import secrets
import socket
import struct
import tempfile
import threading
import unittest
from asr_bridge import Worker, auth, proof, read_exact, serve_connection, MAX_PCM, MAGIC

FAKE = '''#!/usr/bin/env python3
import sys, wave
print("READY_MS: 42", flush=True)
n=0
for line in sys.stdin:
    path=line.strip()
    if path=="QUIT": break
    with wave.open(path,"rb") as w:
        assert w.getnchannels()==1 and w.getframerate()==16000 and w.getsampwidth()==2
        assert w.readframes(1)==b"\\x01\\x00"
    n+=1
    print("ASR_MS: 5",flush=True)
    print("TEXT: запрос "+str(n),flush=True)
'''
class BridgeTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.dir = Path(self.tmp.name)
        (self.dir/"bridge-tmp").mkdir(); (self.dir/"model").mkdir()
        exe = self.dir/"asr_server"; exe.write_text(FAKE); exe.chmod(0o700)
        self.worker = Worker(self.dir)
        self.key = secrets.token_bytes(32)
    def tearDown(self):
        self.worker.close()
        self.tmp.cleanup()
    def request(self, payload, key=None, count=None):
        server, client = socket.socketpair()
        errors = []
        def handle():
            with server:
                try: serve_connection(server,self.key,self.worker)
                except (ValueError,EOFError,OSError) as e: errors.append(type(e).__name__)
        t = threading.Thread(target=handle); t.start()
        try:
            with client:
                client.settimeout(3)
                a=secrets.token_bytes(32); client.sendall(MAGIC+a)
                b=read_exact(client,32); sig=read_exact(client,32)
                if key is None: key=self.key
                if sig != proof(key,b"server-v1",a,b):
                    # An app verifying the peer stops before sending any audio.
                    return None
                client.sendall(proof(key,b"client-v1",a,b))
                client.sendall(struct.pack(">I",len(payload) if count is None else count)+payload)
                n=struct.unpack(">I",read_exact(client,4))[0]
                return json.loads(read_exact(client,n))
        finally:
            t.join(3)
            self.assertFalse(t.is_alive())
    def test_ready_reuse_and_cleanup(self):
        self.assertEqual(self.request(b""),{"ok":True,"ready_ms":42})
        pid=self.worker.proc.pid
        self.assertEqual(self.request(b"\x01\x00"*100)["text"],"запрос 1")
        self.assertEqual(self.request(b"\x01\x00"*100)["text"],"запрос 2")
        self.assertEqual(self.worker.proc.pid,pid)
        self.assertEqual(list((self.dir/"bridge-tmp").iterdir()),[])
    def test_bad_peer_and_size_do_not_run_asr(self):
        self.assertIsNone(self.request(b"\x01\x00",key=secrets.token_bytes(32)))
        self.assertFalse(self.request(b"",count=MAX_PCM+2)["ok"])
        self.assertFalse(self.request(b"",count=1)["ok"])
        self.assertEqual(self.request(b"\x01\x00")["text"],"запрос 1")

if __name__=="__main__": unittest.main()
