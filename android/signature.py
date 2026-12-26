"""Fabrique la clé de signature à partir d'une phrase secrète : même phrase, même clé. Rien n'est stocké dans le dépôt."""
import datetime as dt, os, sys
from cryptography import x509
from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import ec
from cryptography.hazmat.primitives.kdf.scrypt import Scrypt
from cryptography.hazmat.primitives.serialization import pkcs12

phrase = os.environ["PHRASE"].strip()
if len(phrase) < 20:
    sys.exit("La phrase secrète doit faire au moins 20 caractères.")
graine = Scrypt(salt=b"clint-signature-android", length=48, n=2**17, r=8, p=1).derive(phrase.encode())
ordre = 0xFFFFFFFF00000000FFFFFFFFFFFFFFFFBCE6FAADA7179E84F3B9CAC2FC632551
cle = ec.derive_private_key(int.from_bytes(graine, "big") % (ordre - 1) + 1, ec.SECP256R1())
nom = x509.Name([x509.NameAttribute(x509.NameOID.COMMON_NAME, "Clint")])
cert = (x509.CertificateBuilder().subject_name(nom).issuer_name(nom).public_key(cle.public_key()).serial_number(1)
        .not_valid_before(dt.datetime(2026, 1, 1)).not_valid_after(dt.datetime(2076, 1, 1))
        .sign(cle, hashes.SHA256(), ecdsa_deterministic=True))
with open(sys.argv[1], "wb") as f:
    f.write(pkcs12.serialize_key_and_certificates(b"clint", cle, cert, None, serialization.BestAvailableEncryption(b"local-seulement")))
print("Empreinte publique :", cert.fingerprint(hashes.SHA256()).hex())
