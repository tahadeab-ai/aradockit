"""Private hosted qualification only: fresh exact Temurin JDK, no product code."""
from __future__ import annotations

import collections
import hashlib
import json
import os
import re
import resource
import shutil
import signal
import stat
import subprocess
import sys
import tarfile
import time
import urllib.parse
import zlib
from pathlib import Path

ARCHIVE_NAME = "OpenJDK17U-jdk_x64_linux_hotspot_17.0.21.1_2.tar.gz"
URL = (
    "https://github.com/adoptium/temurin17-binaries/releases/download/jdk-17.0.21.1%2B2/"
    + ARCHIVE_NAME
)
ARCHIVE_SIZE = 193630735
ARCHIVE_SHA = "0b0ac5eab6db6abaec68c9913bcddb31321e5da411c45073d520d9c125e6f7b4"
SIG_SIZE = 310
SIG_SHA = "40ac93892c4b8c529de614298cd72508d9450490461ffc3e57ce1bb47743066f"
PUBLIC_CERTIFICATE_SHA256 = "e444aa3242cf75570d768fa7b7e360d6eb67da37ec04cca81c88a532f0055bf9"
PRIMARY = "3B04D753C9050D9A5D343F39843C48A565F8F04B"
PUBLIC_ENCRYPTION_FINGERPRINT = "45B0F08FF61F64C1C1F61E173F4A517504A9CD61"
KEY_CREATED = 1637072180
JDK = "jdk-17.0.21.1+2"
JDK_DIR = "jdk-17.0.21.1-2"
SPOOL_CAP = 768 * 1024 * 1024
TOTAL_CAP = 512 * 1024 * 1024
FILE_CAP = 256 * 1024 * 1024
CONTROL_CAP = 65536
RECEIPT_CAP = 8 * 1024 * 1024
STAGE = "PREFLIGHT"


def need(ok):
    if not ok:
        raise RuntimeError("FRESH_JDK_HOLD")


def marker(stage):
    print("ARADOCKIT_FRESH_JDK_" + stage, flush=True)


def digest(path):
    h = hashlib.sha256()
    with path.open("rb") as source:
        for chunk in iter(lambda: source.read(1048576), b""):
            h.update(chunk)
    return h.hexdigest()


def plain(path, *, directory=False):
    info = path.lstat()
    need(path.is_absolute() and path.resolve(strict=True) == path and info.st_uid == os.getuid())
    need(stat.S_ISDIR(info.st_mode) if directory else stat.S_ISREG(info.st_mode))
    return info


def new_file(path):
    fd = os.open(path, os.O_WRONLY | os.O_CREAT | os.O_EXCL | os.O_NOFOLLOW, 0o600)
    return os.fdopen(fd, "wb")


def read_bounded(path, cap):
    info = plain(path)
    need(info.st_size <= cap)
    with path.open("rb") as source:
        data = source.read(cap + 1)
    need(len(data) == info.st_size and len(data) <= cap)
    return data


def exact_file(path, size, sha):
    info = plain(path)
    need(info.st_size == size and digest(path) == sha)
    return info


def stage_root(*, create=False):
    parent = Path(os.environ["ARADOCKIT_JVM_ROOT"])
    runner = Path(os.environ["RUNNER_TEMP"]).resolve(strict=True)
    need(parent.parent == runner
         and re.fullmatch(r"aradockit-sample-jvm\.[A-Za-z0-9]{8}", parent.name))
    need(stat.S_IMODE(plain(parent, directory=True).st_mode) == 0o700)
    root = parent / "fresh-jdk"
    if create:
        root.mkdir(mode=0o700)
    need(stat.S_IMODE(plain(root, directory=True).st_mode) == 0o700)
    return root


def space(root, minimum):
    need(shutil.disk_usage(root).free >= minimum)


def root_owned_tool(candidate):
    """Fixed system tool, not ambient PATH or writable ancestor resolution."""
    need(candidate.is_absolute())
    need(candidate.lstat().st_uid == 0)
    path = candidate.resolve(strict=True)
    for directory in set(candidate.parents) | set(path.parents):
        info = directory.lstat()
        need(directory.resolve(strict=True) == directory and stat.S_ISDIR(info.st_mode))
        need(info.st_uid == 0 and not info.st_mode & 0o022)
    info = path.lstat()
    need(path.resolve(strict=True) == path and stat.S_ISREG(info.st_mode))
    need(info.st_uid == 0 and not info.st_mode & 0o022 and os.access(path, os.X_OK))
    return str(path)


def tool(name):
    need(name in {"curl", "gpg", "python3"})
    return root_owned_tool(Path("/usr/bin", name))


def group_members(pgid):
    """Read Linux proc without treating a PID name as authority to signal it."""
    rows = list(Path("/proc").iterdir())
    need(len(rows) <= 32768)
    members = set()
    for row in rows:
        if not row.name.isdecimal():
            continue
        try:
            data = (row / "stat").read_bytes()
        except (FileNotFoundError, ProcessLookupError):
            continue
        need(len(data) <= 4096 and b") " in data)
        fields = data.rsplit(b") ", 1)[1].split()
        need(len(fields) > 3 and fields[2].isdigit())
        if int(fields[2]) == pgid:
            members.add(int(row.name))
    return members


def run(root, deadline, name, args, *, input_data=None, seconds=20, file_cap=CONTROL_CAP,
        memory_cap=None):
    """Exact fresh direct process group; keep leader unreaped until group retirement."""
    need(re.fullmatch(r"[a-z0-9-]{1,40}", name) is not None)
    need(time.monotonic() < deadline and (input_data is None or len(input_data) <= 8192))
    stdout_path, stderr_path = root / (name + ".out"), root / (name + ".err")
    # Never inherit ambient CA/OpenSSL, curl/GPG config, proxy, JVM,
    # credential, or dynamic-loader variables into the supervised children.
    home, tmp = root / "child-home", root / "child-tmp"
    need(all(stat.S_IMODE(plain(path, directory=True).st_mode) == 0o700 for path in (home, tmp)))
    env = {"PATH": "/usr/bin:/bin", "LC_ALL": "C", "HOME": str(home), "TMPDIR": str(tmp)}
    if name == "archive-worker":
        need(args == [tool("python3"), "-B", "-I", str(Path(__file__).resolve()), "--worker"])
        env["RUNNER_TEMP"] = str(root.parent.parent)
        env["ARADOCKIT_JVM_ROOT"] = str(root.parent)
    def limits():
        resource.setrlimit(resource.RLIMIT_FSIZE, (file_cap, file_cap))
        if memory_cap is not None:
            resource.setrlimit(resource.RLIMIT_AS, (memory_cap, memory_cap))
    end = min(deadline, time.monotonic() + seconds)
    with new_file(stdout_path) as output, new_file(stderr_path) as errors:
        need(time.monotonic() < end)
        p = subprocess.Popen(args, cwd=root, env=env, shell=False, start_new_session=True,
                             stdin=(subprocess.PIPE if input_data is not None
                                    else subprocess.DEVNULL),
                             stdout=output, stderr=errors, preexec_fn=limits)
        timed_out = False
        failed = False
        try:
            need(os.getpgid(p.pid) == p.pid)
            if input_data is not None:
                # One bounded nonblocking write; never wait on an unresponsive child.
                fd = p.stdin.fileno()
                os.set_blocking(fd, False)
                need(os.write(fd, input_data) == len(input_data))
                p.stdin.close()
            while True:
                observed = os.waitid(os.P_PID, p.pid, os.WEXITED | os.WNOHANG | os.WNOWAIT)
                observed_at = time.monotonic()
                if observed_at >= end:
                    # A late observed exit is cleanup-only, even if code is zero.
                    timed_out = True
                    break
                if observed is not None:
                    break
                time.sleep(0.05)
        except Exception:
            failed = True
        finally:
            # Before reaping, the exact process-group leader remains reserved.
            # If any other group member exists or the leader timed out, terminate
            # only this group's members. No group signal after p.wait().
            try:
                if p.stdin and not p.stdin.closed:
                    p.stdin.close()
                need(os.getpgid(p.pid) == p.pid)
                members = group_members(p.pid)
                need(p.pid in members)
                if timed_out or failed or members != {p.pid}:
                    failed = True
                    os.killpg(p.pid, signal.SIGTERM)
                    until = time.monotonic() + 1
                    while time.monotonic() < until:
                        if (os.waitid(os.P_PID, p.pid, os.WEXITED | os.WNOHANG | os.WNOWAIT)
                                is not None and group_members(p.pid) == {p.pid}):
                            break
                        time.sleep(0.05)
                    if (os.waitid(os.P_PID, p.pid, os.WEXITED | os.WNOHANG | os.WNOWAIT)
                            is None or group_members(p.pid) != {p.pid}):
                        os.killpg(p.pid, signal.SIGKILL)
                until = time.monotonic() + 5
                while time.monotonic() < until:
                    if (os.waitid(os.P_PID, p.pid, os.WEXITED | os.WNOHANG | os.WNOWAIT)
                            is not None and group_members(p.pid) == {p.pid}):
                        break
                    time.sleep(0.05)
                need(os.waitid(os.P_PID, p.pid, os.WEXITED | os.WNOHANG | os.WNOWAIT) is not None)
                need(group_members(p.pid) == {p.pid})
                code = p.wait(timeout=1)
                need(not group_members(p.pid))
            except Exception:
                # Unknown retirement: keep the private root and fail before any
                # next stage. Do not reap/signal an unproved replacement group.
                raise RuntimeError("OWNED_PROCESS_RETIREMENT_HOLD") from None
    marker("OWNED_GROUP_RETIRED_" + name.upper().replace("-", "_"))
    need(not timed_out and not failed and code == 0 and time.monotonic() < deadline)
    return read_bounded(stdout_path, CONTROL_CAP), read_bounded(stderr_path, CONTROL_CAP)


def headers(raw, expected):
    need(len(raw) <= CONTROL_CAP and raw.endswith(b"\r\n\r\n"))
    rows = raw[:-4].split(b"\r\n")
    need(1 <= len(rows) <= 128)
    need(re.fullmatch(rb"HTTP/(?:1\.[01]|2|3) " + str(expected).encode()
                      + rb"(?: [\x20-\x7e]{0,80})?", rows[0]))
    result = collections.defaultdict(list)
    for row in rows[1:]:
        need(len(row) <= 8192)
        match = re.fullmatch(rb"([!#$%&'*+.^_\x60|~0-9A-Za-z-]+):[ \t]*([\x20-\x7e]*)", row)
        need(match is not None)
        result[match[1].lower()].append(match[2])
    return result


def redirect(value):
    need(1 <= len(value) <= 8192 and re.fullmatch(rb"[\x21-\x7e]+", value))
    need(not any(ch in value for ch in (b'"', b"'", b"\\", b"#", b"[", b"]", b"{", b"}")))
    text = value.decode("ascii")
    parts = urllib.parse.urlsplit(text)
    need(parts.scheme == "https" and parts.netloc == "release-assets.githubusercontent.com")
    need(re.fullmatch(r"/github-production-release-asset/372925194/"
                      r"[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}",
                      parts.path))
    need(parts.query and not parts.fragment
         and text == "https://" + parts.netloc + parts.path + "?" + parts.query)
    need(re.search(r"%(?![0-9A-Fa-f]{2})|%(?:00|0[aAdD])", parts.query) is None)
    return text


def transfer(root, deadline, name, url, size, sha):
    curl = tool("curl")
    signed = None
    for step, target, expected, cap, seconds in (
        ("redirect", url, 302, CONTROL_CAP, 20),
        ("asset", None, 200, size, 180 if size > CONTROL_CAP else 20),
    ):
        if step == "asset":
            need(isinstance(signed, str))
            target = signed
        body = root / (name + "-" + step + ".body")
        header = root / (name + "-" + step + ".headers")
        with new_file(body), new_file(header):
            pass
        identity = [(x, plain(x).st_dev, plain(x).st_ino) for x in (body, header)]
        args = [curl, "-q", "--silent", "--show-error", "--globoff", "--proto", "=https",
                "--proto-redir", "=https", "--tlsv1.2", "--proxy", "", "--noproxy", "*",
                "--max-redirs", "0", "--connect-timeout", "10", "--max-time", str(seconds),
                "--max-filesize", str(cap), "--dump-header", str(header), "--output", str(body),
                "--write-out", "%{http_code}\n", "--config", "-"]
        out, err = run(root, deadline, name + "-" + step, args,
                       input_data=('url = "' + target + '"\n').encode("ascii"),
                       seconds=seconds + 2, file_cap=max(cap, CONTROL_CAP))
        need(out == str(expected).encode("ascii") + b"\n" and not err)
        need(all(plain(path).st_ino == inode and plain(path).st_dev == device
                 for path, device, inode in identity))
        details = headers(read_bounded(header, CONTROL_CAP), expected)
        if step == "redirect":
            need(len(details[b"location"]) == 1 and plain(body).st_size <= CONTROL_CAP)
            length, encoding = details[b"content-length"], details[b"transfer-encoding"]
            need(details[b"content-encoding"] in ([], [b"identity"]))
            need(length in ([], [str(plain(body).st_size).encode("ascii")])
                 and encoding in ([], [b"chunked"]))
            need(not (length and encoding))
            signed = redirect(details[b"location"][0])
        else:
            need(not details[b"location"])
            need(details[b"content-encoding"] in ([], [b"identity"]))
            length, encoding = details[b"content-length"], details[b"transfer-encoding"]
            need(length in ([], [str(size).encode("ascii")]) and encoding in ([], [b"chunked"]))
            need(not (length and encoding))
            exact_file(body, size, sha)
            return body
    raise RuntimeError("TRANSFER_HOLD")


def key_args(root):
    return [tool("gpg"), "--no-options", "--homedir", str(root / "gnupg"),
            "--batch", "--no-tty", "--no-auto-key-retrieve", "--auto-key-locate", "clear",
            "--no-autostart"]


def prepare_key(root, deadline, key_source):
    key = read_bounded(key_source, 2048)
    need(len(key) == 1794 and hashlib.sha256(key).hexdigest() == PUBLIC_CERTIFICATE_SHA256)
    (root / "gnupg").mkdir(mode=0o700)
    path = root / "adoptium.asc"
    with new_file(path) as target:
        target.write(key)
    run(root, deadline, "gpg-import", key_args(root) + ["--import", str(path)])
    out, _ = run(root, deadline, "gpg-list", key_args(root) +
                 ["--with-colons", "--with-fingerprint",
                      "--with-subkey-fingerprint", "--list-keys"])
    rows = [line.split(":") for line in out.decode("utf-8", "strict").splitlines()]
    need(1 <= len(rows) <= 32 and all(len(row) >= (8 if row[0] == "tru" else 10) for row in rows))
    need(all(row[0] in {"tru", "pub", "fpr", "uid", "sub"} for row in rows))
    keys = [(i, row) for i, row in enumerate(rows) if row[0] in {"pub", "sub"}]
    need([row[0] for _, row in keys] == ["pub", "sub"])
    need(sum(row[0] == "fpr" for row in rows) == 2 and sum(row[0] == "uid" for row in rows) == 1)
    current = int(time.time())
    for index, row in keys:
        need(len(row) >= 12 and row[1] in {"-", "o", "q", "m", "f", "u"})
        need(row[5].isdigit() and int(row[5]) == KEY_CREATED and KEY_CREATED <= current)
        need(row[6] in ("", "0") or (row[6].isdigit() and int(row[6]) > current))
        need(index + 1 < len(rows) and rows[index + 1][0] == "fpr")
        fpr = rows[index + 1][9]
        need(re.fullmatch(r"[0-9A-F]{40}", fpr))
        if row[0] == "pub":
            need(fpr == PRIMARY and "s" in row[11] and "c" in row[11])
            key_time = int(row[5])
        else:
            need(fpr == PUBLIC_ENCRYPTION_FINGERPRINT and "e" in row[11]
                 and "s" not in row[11] and "c" not in row[11])
    marker("PINNED_PRIMARY_KEY_VALID")
    return key_time


def signature(root, deadline, archive, detached, key_time):
    out, _ = run(root, deadline, "gpg-verify", key_args(root) +
                 ["--status-fd", "1", "--verify", str(detached), str(archive)], seconds=60)
    rows = []
    for line in out.decode("utf-8", "strict").splitlines():
        need(line.startswith("[GNUPG:] ") and len(line) <= 4096)
        rows.append(line[9:].split())
    need(1 <= len(rows) <= 32 and all(rows))
    types = collections.Counter(row[0] for row in rows)
    need(set(types) <= {"NEWSIG", "KEY_CONSIDERED", "SIG_ID", "GOODSIG", "VALIDSIG",
                       "TRUST_UNDEFINED", "TRUST_FULLY", "TRUST_ULTIMATE"})
    need(all(types[k] == 1 for k in ("NEWSIG", "GOODSIG", "VALIDSIG", "SIG_ID")))
    need(1 <= types["KEY_CONSIDERED"] <= 4)
    need(sum(types[k] for k in ("TRUST_UNDEFINED", "TRUST_FULLY", "TRUST_ULTIMATE")) <= 1)
    for row in rows:
        if row[0] == "KEY_CONSIDERED":
            need(len(row) == 3 and row[1] == PRIMARY and row[2].isdigit())
        elif row[0] == "GOODSIG":
            need(len(row) >= 3 and row[1] in {PRIMARY, PRIMARY[-16:]})
        elif row[0] == "VALIDSIG":
            need(len(row) in (10, 11) and row[1] == PRIMARY)
            if len(row) == 11:
                need(row[10] == PRIMARY)
            need(re.fullmatch(r"\d{4}-\d{2}-\d{2}", row[2])
                 and row[3].isdigit() and row[4].isdigit())
            now = int(time.time())
            need(key_time <= int(row[3]) <= now and (row[4] == "0" or int(row[4]) > now))
            need(row[5] == "4" and row[6] == "0" and row[7] == "1"
                 and row[8] in {"8", "9", "10"} and row[9] == "00")
    marker("OFFICIAL_ARCHIVE_PRIMARY_SIGNATURE_EXACT")


def decompress(archive, spool):
    decoder = zlib.decompressobj(16 + zlib.MAX_WBITS)
    size = 0
    with archive.open("rb") as source, new_file(spool) as target:
        done = False
        while not done:
            chunk = source.read(1048576)
            need(chunk)
            while chunk:
                data = decoder.decompress(chunk, min(1048576, SPOOL_CAP - size + 1))
                size += len(data)
                need(size <= SPOOL_CAP)
                target.write(data)
                if decoder.eof:
                    need(not decoder.unused_data and not decoder.unconsumed_tail
                         and not source.read(1))
                    done = True
                    break
                chunk = decoder.unconsumed_tail
        need(decoder.eof and 0 < size <= SPOOL_CAP and size % 512 == 0)


def member_name(value):
    need(0 < len(value) <= 240 and value.isascii()
         and not value.startswith("/") and "\\" not in value)
    parts = tuple(value.split("/"))
    need(parts[0] == JDK
         and all(re.fullmatch(r"[A-Za-z0-9._+@-]{1,120}", p) and p not in {".", ".."}
                 for p in parts))
    return parts


def link_tokens(value):
    need(0 < len(value) <= 240 and value.isascii()
         and not value.startswith("/") and "\\" not in value)
    parts = value.split("/")
    need(all(re.fullmatch(r"[A-Za-z0-9._+@-]{1,120}", p) and p != "." for p in parts))
    return parts


def resolve_link(path, inventory):
    """Resolve actual symlink semantics, including '..' following expansion."""
    todo = collections.deque(path[:-1] + tuple(link_tokens(inventory[path]["link"])))
    stack = []
    seen = set()
    steps = 0
    while todo:
        steps += 1
        need(steps <= 512)
        token = todo.popleft()
        if token == "..":
            need(len(stack) > 1)
            stack.pop()
            continue
        candidate = tuple(stack + [token])
        need(candidate in inventory)
        entry = inventory[candidate]
        if entry["type"] == "link":
            need(candidate not in seen)
            seen.add(candidate)
            todo.extendleft(reversed(link_tokens(entry["link"])))
            continue
        stack.append(token)
        if todo:
            need(entry["type"] == "dir")
    target = tuple(stack)
    need(target in inventory and inventory[target]["type"] == "file")
    return target


def inventory_tar(spool, tar):
    inventory = {}
    folded = set()
    total = 0
    members = {}
    for info in tar:
        need(len(inventory) < 16384)
        name = info.name.rstrip("/") if info.isdir() else info.name
        parts = member_name(name)
        key = "/".join(parts).casefold()
        need(parts not in inventory and key not in folded)
        folded.add(key)
        need(info.mode & 0o7000 == 0 and not info.issparse())
        need(set(info.pax_headers) <= {"path", "linkpath", "mtime", "atime", "ctime",
                                       "uid", "gid", "uname", "gname"})
        if info.isdir():
            need(info.size == 0)
            entry = {"type": "dir"}
        elif info.type in {tarfile.REGTYPE, tarfile.AREGTYPE}:
            need(0 <= info.size <= FILE_CAP)
            total += info.size
            need(total <= TOTAL_CAP)
            entry = {"type": "file", "size": info.size, "executable": bool(info.mode & 0o100)}
        elif info.issym():
            need(info.size == 0)
            link_tokens(info.linkname)
            entry = {"type": "link", "link": info.linkname}
        else:
            raise RuntimeError("TAR_TYPE_HOLD")
        inventory[parts] = entry
        members[parts] = info
    need((JDK,) in inventory and inventory[(JDK,)]["type"] == "dir" and len(inventory) > 1)
    need(not tar.pax_headers)
    # tarfile stops at first end marker; verify the full remaining spool.
    with spool.open("rb") as source:
        source.seek(tar.offset)
        tail = 0
        for chunk in iter(lambda: source.read(1048576), b""):
            need(not any(chunk))
            tail += len(chunk)
        need(tail >= 1024 and tail % 512 == 0)
    for parts, entry in inventory.items():
        if len(parts) > 1:
            need(parts[:-1] in inventory and inventory[parts[:-1]]["type"] == "dir")
        if entry["type"] == "link":
            entry["target"] = "/".join(resolve_link(parts, inventory))
    return inventory, members


def mapped_path(destination, parts):
    need(parts and parts[0] == JDK)
    return destination.joinpath(JDK_DIR, *parts[1:])


def materialize(root, spool):
    destination = root / "extracted"
    destination.mkdir(mode=0o700)
    with tarfile.open(spool, "r:") as tar:
        inventory, members = inventory_tar(spool, tar)
        # The data filter is an additional check, never a permission to widen
        # the already validated name/type/graph. Do not call extractall().
        for _parts, info in members.items():
            need(tarfile.data_filter(info, str(destination)) is not None)
        for parts in sorted(inventory, key=lambda p: (len(p), p)):
            if inventory[parts]["type"] == "dir":
                mapped_path(destination, parts).mkdir(mode=0o700)
        for parts, entry in sorted(inventory.items()):
            if entry["type"] != "file":
                continue
            path = mapped_path(destination, parts)
            plain(path.parent, directory=True)
            h = hashlib.sha256()
            count = 0
            with tar.extractfile(members[parts]) as source, new_file(path) as out:
                for chunk in iter(lambda: source.read(1048576), b""):
                    count += len(chunk)
                    need(count <= entry["size"])
                    h.update(chunk)
                    out.write(chunk)
                need(count == entry["size"])
                os.fchmod(out.fileno(), 0o500 if entry["executable"] else 0o400)
            entry["sha256"] = h.hexdigest()
        for parts, entry in sorted(inventory.items()):
            if entry["type"] == "link":
                path = mapped_path(destination, parts)
                plain(path.parent, directory=True)
                os.symlink(entry["link"], path)
    # Make the JDK read-only, not a cache or mutable installation.
    for parts in sorted(inventory, key=lambda p: (-len(p), p)):
        if inventory[parts]["type"] == "dir":
            os.chmod(mapped_path(destination, parts), 0o500)
    entries = [{"path": "/".join(parts), **entry} for parts, entry in sorted(inventory.items())]
    receipt = json.dumps(entries, sort_keys=True, separators=(",", ":"),
                         ensure_ascii=True).encode("ascii")
    need(len(receipt) <= RECEIPT_CAP)
    with new_file(root / "inventory.json") as target:
        target.write(receipt)
    verify_inventory(root, receipt)


def verify_inventory(root, raw):
    destination = root / "extracted"
    plain(destination, directory=True)
    entries = json.loads(raw)
    need(isinstance(entries, list) and 1 < len(entries) <= 16384)
    expected = {row["path"]: row for row in entries}
    need(len(expected) == len(entries))
    actual = set()
    def walk(directory):
        for file in directory.iterdir():
            relative = file.relative_to(destination).parts
            need(relative and relative[0] == JDK_DIR)
            key = "/".join((JDK,) + relative[1:])
            need(key in expected and key not in actual)
            actual.add(key)
            row = expected[key]
            info = file.lstat()
            need(info.st_uid == os.getuid())
            if row["type"] == "link":
                need(stat.S_ISLNK(info.st_mode) and os.readlink(file) == row["link"])
                need(file.resolve(strict=True)
                     == mapped_path(destination, tuple(row["target"].split("/"))))
            elif row["type"] == "dir":
                need(stat.S_ISDIR(info.st_mode) and stat.S_IMODE(info.st_mode) == 0o500)
                plain(file, directory=True)
                walk(file)
            elif row["type"] == "file":
                need(stat.S_ISREG(info.st_mode) and info.st_size == row["size"])
                plain(file)
                need(stat.S_IMODE(info.st_mode) == (0o500 if row["executable"] else 0o400))
                need(digest(file) == row["sha256"])
            else:
                raise RuntimeError("INVENTORY_TYPE_HOLD")
    walk(destination)
    need(actual == set(expected))
    for suffix in ("bin/java", "bin/javac", "lib/server/libjvm.so", "lib/modules",
                   "jmods/java.base.jmod", "release", "legal/java.base/LICENSE"):
        need(JDK + "/" + suffix in expected)
    home = destination / JDK_DIR
    for executable in ("java", "javac"):
        file = home / "bin" / executable
        need(expected[JDK + "/bin/" + executable]["type"] == "file")
        plain(file)
        with file.open("rb") as source:
            elf = source.read(20)
        need(len(elf) == 20 and elf[:6] == b"\x7fELF\x02\x01"
             and elf[18:20] == b"\x3e\x00" and os.access(file, os.X_OK))
    return home


def worker():
    root = stage_root()
    archive = root / "jdk-asset.body"
    exact_file(archive, ARCHIVE_SIZE, ARCHIVE_SHA)
    space(root, 2 * 1024 * 1024 * 1024)
    spool = root / "archive.tar"
    decompress(archive, spool)
    space(root, 1536 * 1024 * 1024)
    materialize(root, spool)


def launch_java(root, deadline, home):
    java = home / "bin/java"
    plain(java)
    out, err = run(root, deadline, "java-properties",
                   [str(java), "-XshowSettings:properties", "-version"], seconds=15)
    rows = (out + err).decode("utf-8", "strict").splitlines()
    need(0 < len(rows) <= 1024 and all(len(row) <= 4096 for row in rows))
    for key, value in (("java.runtime.version", "17.0.21.1+2"), ("java.version", "17.0.21.1"),
                       ("java.vendor", "Eclipse Adoptium"), ("os.arch", "amd64"),
                       ("java.home", str(home))):
        found = [row.strip() for row in rows
                 if re.match(r"^\s*" + re.escape(key) + r"(?=\s|=|$)", row)]
        need(found == [key + " = " + value])
    marker("EXACT_JAVA_PROPERTIES_HOME")


def self_check(root):
    """Tiny synthetic parser/graph cases before any network request."""
    valid = (b"https://release-assets.githubusercontent.com/github-production-release-asset/"
             b"372925194/01234567-89ab-cdef-0123-456789abcdef?x=1")
    need(redirect(valid) == valid.decode("ascii"))
    for bad in (valid.replace(b"release-assets", b"objects"),
                valid.replace(b"/372925194/", b"/42/"),
                valid.replace(b"/01234567", b"/../01234567"), valid + b"%0d",
                valid + b'"', valid.replace(b".com/", b".com:443/")):
        try:
            redirect(bad)
        except Exception:
            pass
        else:
            raise RuntimeError("REDIRECT_SELF_CHECK_HOLD")
    toy = root / "synthetic.tar"
    with new_file(toy) as output, tarfile.open(fileobj=output, mode="w") as tf:
        for name in (JDK, JDK + "/legal", JDK + "/legal/base", JDK + "/legal/other"):
            item = tarfile.TarInfo(name)
            item.type = tarfile.DIRTYPE
            item.mode = 0o700
            tf.addfile(item)
        item = tarfile.TarInfo(JDK + "/legal/base/LICENSE")
        item.size = 1
        item.mode = 0o600
        import io
        tf.addfile(item, io.BytesIO(b"x"))
        item = tarfile.TarInfo(JDK + "/legal/other/LICENSE")
        item.type = tarfile.SYMTYPE
        item.linkname = "../base/LICENSE"
        tf.addfile(item)
    with tarfile.open(toy, "r:") as tf:
        inv, _ = inventory_tar(toy, tf)
    link = (JDK, "legal", "other", "LICENSE")
    need(inv[link]["target"] == JDK + "/legal/base/LICENSE")
    for bad in ("../../../../escape", "LICENSE", "../base/missing", "../base/LICENSE/.."):
        inv[link]["link"] = bad
        try:
            resolve_link(link, inv)
        except Exception:
            pass
        else:
            raise RuntimeError("LINK_SELF_CHECK_HOLD")
    marker("SYNTHETIC_PARSER_PREFLIGHT_PASS")


def main():
    global STAGE
    need(sys.version_info >= (3, 12) and hasattr(tarfile, "data_filter"))
    need(os.getuid() != 0)
    root = stage_root(create=True)
    need(root_owned_tool(Path(sys.executable)) == tool("python3"))
    for directory in (root / "child-home", root / "child-tmp"):
        directory.mkdir(mode=0o700)
    space(root, 4 * 1024 * 1024 * 1024)
    deadline = time.monotonic() + 420
    out, err = run(root, deadline, "curl-version", [tool("curl"), "-q", "--version"])
    need(not err)
    match = re.match(rb"curl ([0-9]+)\.([0-9]+)\.([0-9]+) ", out)
    need(match and tuple(map(int, match.groups())) >= (8, 4, 0))
    STAGE = "SYNTHETIC_PARSER"
    self_check(root)
    STAGE = "KEY"
    key_time = prepare_key(root, deadline,
                           Path(__file__).resolve().with_name("adoptium-release-key.asc"))
    STAGE = "SIGNATURE_FETCH"
    detached = transfer(root, deadline, "signature", URL + ".sig", SIG_SIZE, SIG_SHA)
    STAGE = "ARCHIVE_FETCH"
    space(root, 4 * 1024 * 1024 * 1024)
    archive = transfer(root, deadline, "jdk", URL, ARCHIVE_SIZE, ARCHIVE_SHA)
    marker("OFFICIAL_ARCHIVE_BYTES_EXACT")
    STAGE = "SIGNATURE_VERIFY"
    signature(root, deadline, archive, detached, key_time)
    STAGE = "ARCHIVE_STATIC"
    out, err = run(root, deadline, "archive-worker",
                   [tool("python3"), "-B", "-I", str(Path(__file__).resolve()), "--worker"],
                   seconds=120, file_cap=SPOOL_CAP, memory_cap=1536 * 1024 * 1024)
    need(not out and not err)
    receipt = read_bounded(root / "inventory.json", RECEIPT_CAP)
    home = verify_inventory(root, receipt)
    marker("STATIC_INVENTORY_EXACT")
    STAGE = "JAVA_IDENTITY"
    launch_java(root, deadline, home)
    STAGE = "FINAL_JDK"
    exact_file(archive, ARCHIVE_SIZE, ARCHIVE_SHA)
    need(verify_inventory(root, receipt) == home)
    space(root, 2 * 1024 * 1024 * 1024)
    need(time.monotonic() < deadline)
    with open(os.environ["GITHUB_ENV"], "a", encoding="utf-8") as env:
        env.write("ARADOCKIT_FRESH_JDK_HOME=" + str(home) + "\n")
        env.write("JAVA_HOME=" + str(home) + "\n")
        env.write("ARADOCKIT_FRESH_JDK_RECEIPT=" + hashlib.sha256(receipt).hexdigest() + "\n")
    with open(os.environ["GITHUB_PATH"], "a", encoding="utf-8") as paths:
        paths.write(str(home / "bin") + "\n")
    marker("FRESH_JDK_QUALIFIED_BEFORE_GRADLE")


def final_verify():
    global STAGE
    STAGE = "FINAL_JDK_REPROOF"
    root = stage_root()
    receipt = read_bounded(root / "inventory.json", RECEIPT_CAP)
    need(hashlib.sha256(receipt).hexdigest() == os.environ["ARADOCKIT_FRESH_JDK_RECEIPT"])
    exact_file(root / "jdk-asset.body", ARCHIVE_SIZE, ARCHIVE_SHA)
    need(verify_inventory(root, receipt) == Path(os.environ["ARADOCKIT_FRESH_JDK_HOME"]))
    marker("FINAL_JDK_INVENTORY_UNCHANGED")


if __name__ == "__main__":
    try:
        if sys.argv == [sys.argv[0], "--worker"]:
            worker()
        elif sys.argv == [sys.argv[0], "--verify"]:
            final_verify()
        elif sys.argv == [sys.argv[0]]:
            main()
        else:
            raise RuntimeError("ARGUMENT_HOLD")
    except Exception:
        # Worker is intentionally silent; parent owns/reaps its process and
        # records the static stage. Never print raw paths, signed URLs or errors.
        if sys.argv != [sys.argv[0], "--worker"]:
            marker("HOLD_STAGE_" + STAGE)
        raise SystemExit(1) from None
