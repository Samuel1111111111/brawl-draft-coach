"""
Crea la clave de firma de la app a partir de una frase secreta (SIGNING_SEED).
La misma frase da SIEMPRE la misma clave y el mismo certificado, así que cada versión nueva
se puede instalar encima de la anterior sin desinstalar.
Uso: SIGNING_SEED=... python3 tools/make_keystore.py app/coach.p12 <contraseña>
"""
import hashlib, os, sys, datetime
from cryptography import x509
from cryptography.x509.oid import NameOID
from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import rsa, padding
from cryptography.hazmat.primitives.serialization import pkcs12

seed = os.environ["SIGNING_SEED"].encode()

def stream(label, nbytes):
    return int.from_bytes(hashlib.shake_256(seed + b"|" + label).digest(nbytes), "big")

def is_prime(n):
    if n < 2: return False
    small = [2, 3, 5, 7, 11, 13, 17, 19, 23, 29, 31, 37]
    for p in small:
        if n % p == 0: return n == p
    d, r = n - 1, 0
    while d % 2 == 0: d //= 2; r += 1
    for a in small:   # bases fijas: determinista
        x = pow(a, d, n)
        if x in (1, n - 1): continue
        for _ in range(r - 1):
            x = pow(x, 2, n)
            if x == n - 1: break
        else:
            return False
    return True

def prime(label):
    n = stream(label, 128) | (1 << 1023) | (1 << 1022) | 1   # 1024 bits
    while not (is_prime(n) and (n - 1) % 65537 != 0):
        n += 2
    return n

e = 65537
p, q = prime(b"p"), prime(b"q")
n = p * q
d = pow(e, -1, (p - 1) * (q - 1))
priv = rsa.RSAPrivateNumbers(p, q, d, d % (p - 1), d % (q - 1), pow(q, -1, p), rsa.RSAPublicNumbers(e, n)).private_key()

name = x509.Name([x509.NameAttribute(NameOID.COMMON_NAME, "Draft Coach")])
cert = (x509.CertificateBuilder().subject_name(name).issuer_name(name).public_key(priv.public_key())
        .serial_number(stream(b"serial", 8) | 1)
        .not_valid_before(datetime.datetime(2026, 1, 1)).not_valid_after(datetime.datetime(2076, 1, 1))
        .sign(priv, hashes.SHA256()))   # RSA PKCS#1 v1.5: firma determinista

out, password = sys.argv[1], sys.argv[2].encode()
open(out, "wb").write(pkcs12.serialize_key_and_certificates(b"coach", priv, cert, None,
                                                           serialization.BestAvailableEncryption(password)))
print("Huella del certificado:", cert.fingerprint(hashes.SHA256()).hex()[:16])
