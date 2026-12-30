"""Compare actual C++ frontend against the pinned Python reference, not just shape."""
import ctypes as c
import math
import random
import struct
import sys
from pymicro_features import MicroFrontend

lib=c.CDLL(sys.argv[1])
lib.mww_create.restype=c.c_void_p
lib.mww_process.argtypes=[c.c_void_p,c.POINTER(c.c_int16),c.POINTER(c.c_float)]
lib.mww_destroy.argtypes=[c.c_void_p]
rng=random.Random(42)
h=lib.mww_create()
assert h
ref=MicroFrontend()
count=0
try:
    for frame in range(300):
        samples=[0 if frame<10 else max(-32768,min(32767,round(
            6000*math.sin((frame*160+i)*2*math.pi*(180+frame%40)/16000)+rng.randint(-1000,1000)))) for i in range(160)]
        out=(c.c_float*40)()
        n=lib.mww_process(h,(c.c_int16*160)(*samples),out)
        py=ref.process_samples(struct.pack('<160h',*samples))
        assert py.samples_read==160
        assert n==len(py.features),(frame,n,len(py.features))
        assert list(out)[:n]==py.features,(frame,list(out)[:n],py.features)
        count+=n>0
finally:
    lib.mww_destroy(h)
print(f"PASS: 300 PCM frames, {count} vectors of 40 features bit-exact vs pymicro-features 2.0.2")
