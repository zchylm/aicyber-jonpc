"""Read-only Phase 1 smoke test. Compare an approved ZIP with the actual site."""
import argparse
from concurrent.futures import ThreadPoolExecutor
import hashlib
from pathlib import Path
import subprocess
from tempfile import TemporaryDirectory
from urllib.parse import urljoin
from zipfile import ZipFile

AZURE = 'https://salmon-meadow-0826e6500.4.azurestaticapps.net'
PUBLIC = 'https://jonpc.com.au'
QUERY = '?stripe_result=cancelled&stripe_payment=migration-check-only'


def get(url, status=200):
    with TemporaryDirectory() as d:
        headers = Path(d) / 'headers'
        body = Path(d) / 'body'
        code = subprocess.check_output([
            'curl', '-q', '--silent', '--show-error', '--compressed', '--max-time', '30',
            '--retry', '1', '--dump-header', str(headers), '--output', str(body),
            '--write-out', '%{http_code}', url,
        ]).decode()
        if int(code) != status:
            raise ValueError(f'{url}: HTTP {code}, expected {status}')
        fields = {}
        for line in headers.read_text().splitlines():
            key, sep, value = line.partition(':')
            if sep:
                fields[key.lower()] = value.strip()
        return body.read_bytes(), fields


def check_provider(headers, expected):
    # Identical files on Pages and Azure cannot prove a successful DNS cutover.
    github = 'x-github-request-id' in headers or headers.get('server', '').lower() == 'github.com'
    if expected == 'pages':
        if not github:
            raise ValueError('Cannot confirm GitHub Pages response for rollback')
        return
    if github:
        raise ValueError('Still served by GitHub Pages, cutover not confirmed')
    if headers.get('x-content-type-options', '').lower() != 'nosniff':
        raise ValueError('Missing production nosniff header')


def verify(origin, files, expected='azure'):
    def compare(name, query=''):
        url = origin + '/' + name.removesuffix('index.html') + query
        body, headers = get(url)
        if body != files[name]:
            raise ValueError(f'{url}: HTTP 200 but content differs from the release')
        if 'noindex' in headers.get('x-robots-tag', '').lower():
            raise ValueError(f'{url}: preview indexing restriction')
        mime = {'.html': 'text/html', '.js': 'javascript', '.css': 'text/css'}.get(Path(name).suffix)
        if mime and mime not in headers.get('content-type', '').lower():
            raise ValueError(f'{url}: unexpected MIME type')
        check_provider(headers, expected)

    # An unpopulated Azure slot can serve a generic welcome page with HTTP 200.
    compare('index.html')
    compare('index.html', QUERY)
    with ThreadPoolExecutor(max_workers=5) as pool:
        list(pool.map(compare, (name for name in files if name != 'index.html')))
    get(origin + '/products/migration-missing-check/', 404)
    get(origin + '/assets/migration-missing-check.js', 404)
    path = '/products/strike-ti-5060-ti'
    redirects = [(origin + path + QUERY, origin + path + '/' + QUERY)]
    if origin == PUBLIC:
        for host in ('https://www.jonpc.com.au', AZURE):
            for suffix in ('/' + QUERY, path + '/?sku=JON-STK-5060-32GB&source=CaseCheck'):
                redirects.append((host + suffix, PUBLIC + suffix))
    for source, expected in redirects:
        _, headers = get(source, 301)
        if urljoin(source, headers.get('location', '')) != expected:
            raise ValueError(f'{source}: wrong redirect or query lost')
    print(f'{origin}: {len(files)} files matched. Query, redirect and 404 checks passed.')


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('archive', type=Path)
    parser.add_argument('sha256', help='Expected digest from the build record')
    parser.add_argument('target', choices=['azure', 'public', 'pages'],
                        help='Azure default, custom domain after cutover, or Pages before cutover/after rollback')
    args = parser.parse_args()
    if hashlib.sha256(args.archive.read_bytes()).hexdigest() != args.sha256:
        raise SystemExit('Archive checksum mismatch')
    with ZipFile(args.archive) as package:
        files = {p: package.read(p) for p in package.namelist() if p != 'staticwebapp.config.json'}
    verify(AZURE if args.target == 'azure' else PUBLIC, files, args.target)
