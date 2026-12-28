"""Build once and promote exactly the reviewed static files."""
from hashlib import sha256
from pathlib import Path
import argparse
import json
import re
from zipfile import ZipFile, ZipInfo, ZIP_DEFLATED

CONFIG = 'staticwebapp.config.json'
ROOT = Path(__file__).resolve().parent
API = b'https://jonpc-backend.prouddesert-f3cf5e65.australiaeast.azurecontainerapps.io'


def validate(files):
    for name in files:
        if not re.fullmatch(r'(?:[a-zA-Z0-9_][a-zA-Z0-9_.-]*/)*[a-zA-Z0-9_][a-zA-Z0-9_.-]*\.(?:jpg|png|css|js|svg|html|json|xml|txt)', name):
            raise ValueError(f'Unexpected release path: {name}')
    if files[CONFIG] != (ROOT / CONFIG).read_bytes():
        raise ValueError('Unexpected hosting configuration')
    if len([p for p in files if p.endswith('.html')]) < 14:
        raise ValueError('Incomplete storefront')
    for name in ['index.html', 'returns/index.html', 'sitemap.xml', 'products/strike-ti-5060-ti/index.html']:
        if not files[name]:
            raise ValueError(f'Empty {name}')
    if b'Allow: /' not in files['robots.txt']:
        raise ValueError('Unexpected robots policy')
    bundle = b'\n'.join(v for k, v in files.items() if not k.endswith(('.jpg', '.png')))
    for marker in [API, b'G-9Z6QKQWN3Y', b'verifyEmailToken', b'resetPasswordToken',
                   b'stripe_payment', b'stripe_result', b'/api/auth/me', b'bank-transfer']:
        if marker not in bundle:
            raise ValueError(f'Missing production marker {marker!r}')
    if re.search(rb'preview\.invalid|preview\.js|noindex|localhost|127\.0\.0\.1|G-TEST|'
                 rb'(?:sk|rk|rkcs)_(?:test|live)_|whsec_|-----BEGIN [A-Z ]*PRIVATE KEY|re_[A-Za-z0-9]{25,}', bundle, re.I):
        raise ValueError('Preview, local or private data marker in the release')
    manifest = ''.join(f'{k} {sha256(files[k]).hexdigest()}\n' for k in sorted(files))
    print(f'{len(files)} entries, content SHA256 {sha256(manifest.encode()).hexdigest()}')


def check_results(path):
    report = json.loads(path.read_text())
    stats = report['stats']
    if (report.get('errors') or stats['expected'] < 35 or
            any(stats[k] for k in ('skipped', 'flaky', 'unexpected'))):
        raise ValueError('Storefront results incomplete, skipped, flaky or failed')
    print(f"{stats['expected']} storefront checks passed")


def pack(dist, archive):
    files = {}
    for path in sorted(dist.rglob('*')):
        if path.is_symlink():
            raise ValueError('Static assets cannot be symbolic links')
        if path.is_file():
            files[path.relative_to(dist).as_posix()] = path.read_bytes()
    if CONFIG in files:
        raise ValueError('Unexpected hosting override in storefront')
    files[CONFIG] = (ROOT / CONFIG).read_bytes()
    validate(files)
    with ZipFile(archive, 'x') as package:
        for name, body in files.items():
            info = ZipInfo(name)
            info.external_attr = 0o100644 << 16
            package.writestr(info, body, compress_type=ZIP_DEFLATED, compresslevel=9)
    return sha256(archive.read_bytes()).hexdigest()


def unpack(archive, digest, destination):
    if sha256(archive.read_bytes()).hexdigest() != digest:
        raise ValueError('Archive checksum mismatch')
    with ZipFile(archive) as package:
        files = {p.filename: package.read(p) for p in package.infolist()}
        if len(files) != len(package.infolist()):
            raise ValueError('Duplicate paths')
    validate(files)
    destination.mkdir()
    for name, body in files.items():
        target = destination / name
        target.parent.mkdir(parents=True, exist_ok=True)
        target.write_bytes(body)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('action', choices=['pack', 'unpack'])
    parser.add_argument('archive', type=Path)
    parser.add_argument('digest_or_report')
    args = parser.parse_args()
    if args.action == 'pack':
        check_results(Path(args.digest_or_report))
        print('sha256=' + pack(Path('frontend/dist'), args.archive))
    else:
        unpack(args.archive, args.digest_or_report, Path('site'))
