"""Static metadata receipt only; never load or execute a JVM class."""
import hashlib
import importlib.util
import json
import os
from pathlib import Path, PurePosixPath
import re
import stat
import sys
import time
import zipfile

CAP = 16 * 1024 * 1024
META_CAP = 512 * 1024
BASE_URL = "https://repo.maven.apache.org/maven2/org/jetbrains/kotlin/kotlin-gradle-plugin/2.0.21/"
MODULE = "kotlin-gradle-plugin-2.0.21.module"
JAR = "kotlin-gradle-plugin-2.0.21-gradle85.jar"
COMPILE = "org/jetbrains/kotlin/gradle/tasks/KotlinCompile"
TOOLCHAIN = "org/jetbrains/kotlin/gradle/tasks/DefaultKotlinJavaToolchain"
PROVIDER = b"()Lorg/gradle/api/provider/Provider;"
stage = "PREFLIGHT"


def need(ok):
    if not ok:
        raise RuntimeError("KGP_METADATA_HOLD")


def marker(name):
    print("ARADOCKIT_KGP_METADATA_" + name, flush=True)


def unique(pairs):
    out = {}
    for key, value in pairs:
        need(key not in out)
        out[key] = value
    return out


def bad_constant(_):
    raise ValueError("Non-finite JSON")


def direct_fetch(support, root, deadline, name, filename, cap, expected=None):
    need(filename in {MODULE, JAR})
    body = root / (name + ".body")
    header = root / (name + ".headers")
    with support.new_file(body), support.new_file(header):
        pass
    identity = [(p, support.plain(p).st_dev, support.plain(p).st_ino) for p in (body, header)]
    args = [support.tool("curl"), "-q", "--silent", "--show-error", "--globoff",
            "--proto", "=https", "--proto-redir", "=https", "--tlsv1.2", "--proxy", "",
            "--noproxy", "*", "--max-redirs", "0", "--connect-timeout", "10", "--max-time", "45",
            "--max-filesize", str(cap), "--dump-header", str(header), "--output", str(body),
            "--write-out", "%{http_code}\n", BASE_URL + filename]
    out, err = support.run(root, deadline, name, args, seconds=47, file_cap=max(cap, 65536))
    need(out == b"200\n" and not err)
    need(all(support.plain(p).st_dev == dev and support.plain(p).st_ino == ino for p, dev, ino in identity))
    headers = support.headers(support.read_bounded(header, 65536), 200)
    size = support.plain(body).st_size
    need(0 < size <= cap and (expected is None or size == expected))
    need(not headers[b"location"] and headers[b"content-encoding"] in ([], [b"identity"]))
    length, encoding = headers[b"content-length"], headers[b"transfer-encoding"]
    need(length in ([], [str(size).encode("ascii")]) and encoding in ([], [b"chunked"]))
    need(not (length and encoding))
    return body


def version_tuple(value):
    need(type(value) is str and re.fullmatch(r"(?:0|[1-9][0-9]{0,2})\.(?:0|[1-9][0-9]{0,2})(?:\.(?:0|[1-9][0-9]{0,2}))?", value))
    parts = tuple(map(int, value.split(".")))
    return parts + (0,) * (3 - len(parts))


def select_variant(raw):
    data = json.loads(raw.decode("utf-8", "strict"), object_pairs_hook=unique, parse_constant=bad_constant)
    need(type(data) is dict and data.get("formatVersion") == "1.1")
    component = data.get("component")
    need(type(component) is dict and component.get("group") == "org.jetbrains.kotlin"
         and component.get("module") == "kotlin-gradle-plugin" and component.get("version") == "2.0.21")
    variants = data.get("variants")
    need(type(variants) is list and 1 <= len(variants) <= 128)
    candidates = []
    names = set()
    for variant in variants:
        need(type(variant) is dict and type(variant.get("name")) is str and variant["name"] not in names)
        names.add(variant["name"])
        attrs = variant.get("attributes")
        need(type(attrs) is dict)
        if (attrs.get("org.gradle.category") != "library"
                or attrs.get("org.gradle.usage") != "java-runtime"
                or attrs.get("org.gradle.libraryelements") != "jar"
                or "org.gradle.plugin.api-version" not in attrs):
            continue
        version = version_tuple(attrs["org.gradle.plugin.api-version"])
        if version <= (8, 10, 2):
            candidates.append((version, variant))
    need(candidates)
    highest = max(version for version, _ in candidates)
    selected = [variant for version, variant in candidates if version == highest]
    need(highest == (8, 5, 0) and len(selected) == 1 and selected[0]["name"] == "gradle85RuntimeElements")
    variant = selected[0]
    need(variant["attributes"]["org.gradle.plugin.api-version"] == "8.5")
    files = variant.get("files")
    need(type(files) is list and len(files) == 1 and type(files[0]) is dict)
    file = files[0]
    need(file.get("name") == JAR and file.get("url") == JAR)
    size, sha = file.get("size"), file.get("sha256")
    need(type(size) is int and 0 < size <= CAP and type(sha) is str and re.fullmatch(r"[0-9a-f]{64}", sha))
    return size, sha


class ClassReader:
    def __init__(self, raw):
        need(10 <= len(raw) <= 2097152)
        self.raw = raw
        self.at = 0

    def take(self, count):
        need(type(count) is int and count >= 0 and self.at + count <= len(self.raw))
        result = self.raw[self.at:self.at + count]
        self.at += count
        return result

    def integer(self, count):
        return int.from_bytes(self.take(count), "big")

    def u1(self):
        return self.integer(1)

    def u2(self):
        return self.integer(2)

    def u4(self):
        return self.integer(4)

    def attrs(self, pool):
        count = self.u2()
        need(count <= 4096)
        for _ in range(count):
            index = self.u2()
            need(0 < index < len(pool) and pool[index][0] == 1)
            self.take(self.u4())


def methods(raw, expected):
    r = ClassReader(raw)
    need(r.u4() == 0xCAFEBABE)
    minor, major = r.u2(), r.u2()
    need(minor != 65535 and 45 <= major <= 65)
    n = r.u2()
    need(1 < n <= 16384)
    pool = [None] * n
    i = 1
    while i < n:
        tag = r.u1()
        if tag == 1:
            pool[i] = (tag, r.take(r.u2()))
        elif tag in {3, 4}:
            pool[i] = (tag, r.take(4))
        elif tag in {5, 6}:
            need(i + 1 < n)
            pool[i] = (tag, r.take(8))
            i += 1
            pool[i] = (0, b"")
        elif tag in {7, 8, 16, 19, 20}:
            pool[i] = (tag, r.u2())
        elif tag in {9, 10, 11, 12, 17, 18}:
            pool[i] = (tag, r.take(4))
        elif tag == 15:
            pool[i] = (tag, r.take(3))
        else:
            raise RuntimeError("Unknown constant-pool tag")
        i += 1

    def utf(index):
        need(0 < index < n and pool[index][0] == 1)
        return pool[index][1]

    def cls(index):
        need(0 < index < n and pool[index][0] == 7)
        return utf(pool[index][1])

    flags, this, super_class = r.u2(), r.u2(), r.u2()
    need(flags & 0x0001 and cls(this) == expected.encode("ascii"))
    need(super_class == 0 or bool(cls(super_class)))
    count = r.u2()
    need(count <= 1024)
    for _ in range(count):
        cls(r.u2())
    field_count = r.u2()
    need(field_count <= 4096)
    for _ in range(field_count):
        r.u2()
        utf(r.u2())
        utf(r.u2())
        r.attrs(pool)
    count = r.u2()
    need(count <= 4096)
    result = []
    identities = set()
    for _ in range(count):
        flags, name, descriptor = r.u2(), utf(r.u2()), utf(r.u2())
        identity = (name, descriptor)
        need(identity not in identities)
        identities.add(identity)
        result.append((flags, name, descriptor))
        r.attrs(pool)
    r.attrs(pool)
    need(r.at == len(raw))
    return result


def public_provider(row):
    flags, _, descriptor = row
    return bool(flags & 0x0001) and not flags & (0x0008 | 0x0400) and descriptor == PROVIDER


def class_receipts(path):
    with zipfile.ZipFile(path) as z:
        infos = z.infolist()
        need(0 < len(infos) <= 32768)
        need(sum(i.file_size for i in infos) <= 256 * 1024 * 1024)
        seen = set()
        for i in infos:
            name = i.filename.rstrip("/") if i.is_dir() else i.filename
            need(0 < len(name) <= 512 and name.isascii() and "\\" not in name)
            parts = PurePosixPath(name).parts
            need(parts and not name.startswith("/") and "/".join(parts) == name and
                 all(part not in {"", ".", ".."} for part in parts) and name not in seen)
            seen.add(name)
            need(not i.flag_bits & 1 and not stat.S_ISLNK(i.external_attr >> 16))
        result = {}
        for name in (COMPILE, TOOLCHAIN):
            info = z.getinfo(name + ".class")
            need(not info.is_dir() and 0 < info.file_size <= 2097152 and 0 < info.compress_size <= 2097152)
            raw = z.read(info)
            need(len(raw) == info.file_size)
            result[name] = methods(raw, name)
    compile_methods = result[COMPILE]
    public = [row for row in compile_methods if row[1] == b"getKotlinJavaToolchainProvider"]
    need(len(public) == 1 and public_provider(public[0]))
    internal = [row for row in compile_methods if row[1].startswith(b"getDefaultKotlinJavaToolchain")]
    need(len(internal) == 1 and public_provider(internal[0]))
    need(re.fullmatch(rb"getDefaultKotlinJavaToolchain\$[A-Za-z0-9_]{1,100}", internal[0][1]))
    build = [row for row in result[TOOLCHAIN] if row[1].startswith(b"getBuildJvm")]
    need(len(build) == 1 and public_provider(build[0]))
    need(re.fullmatch(rb"getBuildJvm\$[A-Za-z0-9_]{1,100}", build[0][1]))
    marker("PUBLIC_PROVIDER_GETTER_EXACT_DESCRIPTOR")
    marker("PRIOR_INTERNAL_GETTER_MANGLED name=" + internal[0][1].decode("ascii"))
    marker("INTERNAL_BUILD_JVM_GETTER_EXACT name=" + build[0][1].decode("ascii"))


def main():
    global stage
    workspace = Path.cwd()
    helper = workspace / ".github/qualification/aradockit_fresh_jdk.py"
    spec = importlib.util.spec_from_file_location("audited_fresh_jdk_support", helper)
    need(spec is not None and spec.loader is not None)
    support = importlib.util.module_from_spec(spec)
    # Exact previously qualified local helper source is pinned by the workflow.
    # Import only its generic static transfer/process primitives; main is not run.
    spec.loader.exec_module(support)
    need(support.root_owned_tool(Path(sys.executable)) == support.tool('python3'))
    root = Path(os.environ["ARADOCKIT_KGP_METADATA_ROOT"])
    support.plain(root, directory=True)
    need(stat.S_IMODE(root.lstat().st_mode) == 0o700 and root.parent == Path(os.environ["RUNNER_TEMP"]).resolve(strict=True))
    for name in ("child-home", "child-tmp"):
        (root / name).mkdir(mode=0o700)
    support.space(root, 128 * 1024 * 1024)
    deadline = time.monotonic() + 120
    out, err = support.run(root, deadline, "curl-version", [support.tool("curl"), "-q", "--version"])
    need(not err)
    match = re.match(rb"curl ([0-9]+)\.([0-9]+)\.([0-9]+) ", out)
    need(match and tuple(map(int, match.groups())) >= (8, 4, 0))
    stage = "MODULE"
    metadata = direct_fetch(support, root, deadline, "module", MODULE, META_CAP)
    raw = support.read_bounded(metadata, META_CAP)
    size, sha = select_variant(raw)
    marker("OFFICIAL_MODULE_SHA256=" + hashlib.sha256(raw).hexdigest())
    marker("UNIQUE_COMPATIBLE_GRADLE85_RUNTIME size=" + str(size) + " sha256=" + sha)
    stage = "JAR"
    jar = direct_fetch(support, root, deadline, "jar", JAR, CAP, size)
    support.exact_file(jar, size, sha)
    marker("OFFICIAL_VARIANT_BYTES_MATCH_METADATA")
    stage = "CLASS_METADATA"
    class_receipts(jar)
    need(time.monotonic() < deadline)
    support.exact_file(jar, size, sha)
    marker("STATIC_ONLY_NO_CLASS_LOAD_NO_GRADLE_NO_JDK_NO_APP_TESTS")


if __name__ == "__main__":
    try:
        main()
    except Exception:
        marker("HOLD_STAGE_" + stage)
        raise SystemExit(1) from None
