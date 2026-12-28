// Removes what could identify a user or their servers from log text and error messages.
// The apps do the same before sending (shared/.../Scrubber.kt, windows/src/core/Scrubber.cpp);
// the worker repeats it in case an old or modified client didn't. All three are checked
// against scrub-cases.json.

const KEEP_HOSTS = ["github.com", "githubusercontent.com", "gstatic.com", "google.com", "cloudflare.com", "workers.dev"];
const PACKAGES = ["com.limcore", "com.android", "android", "androidx", "java", "javax", "kotlin", "kotlinx", "dalvik", "sun", "libcore", "go", "golang.org"];
const EXTENSIONS = new Set([
  "json", "dat", "kt", "java", "go", "cpp", "h", "hpp", "qml", "js", "ts", "txt", "log", "so", "apk", "exe", "dll",
  "xml", "conf", "yaml", "yml", "toml", "png", "ico", "svg", "db", "sh", "py", "zip", "gz", "tar", "mmdb", "srs",
  "ipk", "deb", "rpm", "ini", "cfg", "pem", "key", "crt", "service", "socket", "sock", "pid", "lock", "tmp", "bak",
  "md", "html", "css", "uc", "lua", "jar", "aar", "dmp", "ps1", "bat", "cmd", "mo", "qm",
]);

const CREDENTIAL = /\b(?:authorization|cookie|set-cookie|password|passwd|token|access_token|(?:private|secret|public|pre[_-]?shared|header[_-]?protection|api)[_-]?key|psk(?:[_-]?key)?|client_priv_key|server_pub_key|last_config)["']?[ \t]*[:=][^\r\n]*/gi;
const URL = /[A-Za-z][A-Za-z0-9+.-]{0,30}:\/\/[^\s"'<>]+/g;
const EMAIL = /[\w.+-]{1,64}@[\w-]+(?:\.[\w-]+){1,10}/g;
const UUID = /[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}/g;
const WIN_USER = /([A-Za-z]:\\Users\\)[^\\/\r\n"']+/g;
const UNIX_USER = /(\/home\/|\/Users\/)[^/\s"']+/g;
const HWID = /(hwid["']?\s*[:=]\s*["']?)[0-9A-Fa-f]{8,64}/gi;
const IPV6 = /(?<![\w:.])(?:[0-9A-Fa-f]{0,4}:){2,7}[0-9A-Fa-f]{0,4}(?![\w:])/g;
const IPV4 = /(?<![\w.])(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})(?!\w|\.\d)/g;
const SECRET = /(?<![\w/+=-])[A-Za-z0-9+/_-]{32,}={0,2}(?![\w/+=-])/g;
const DOMAIN = /(?<![\w.-])(?:[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?\.){1,126}[A-Za-z][A-Za-z0-9-]{1,62}(?![\w(-]|\.\w)/g;

function keepIpv4(a, b) {
  return a === 0 || a === 10 || a === 127 || (a === 169 && b === 254) || (a === 172 && b >= 16 && b <= 31) ||
    (a === 192 && b === 168) || (a === 198 && (b === 18 || b === 19)) || a === 255;
}

function keepDomain(token) {
  if (/[A-Z]/.test(token)) return true; // class names, file names like LimCore.AppImage
  const last = token.slice(token.lastIndexOf(".") + 1);
  if (EXTENSIONS.has(last)) return true;
  if (PACKAGES.some((p) => token === p || token.startsWith(p + "."))) return true;
  return KEEP_HOSTS.some((h) => token === h || token.endsWith("." + h));
}

export function scrub(text) {
  if (!text) return "";
  return text
    .replace(URL, "<url>")
    .replace(CREDENTIAL, "<redacted>")
    .replace(EMAIL, "<email>")
    .replace(UUID, "<uuid>")
    .replace(WIN_USER, "$1<user>")
    .replace(UNIX_USER, "$1<user>")
    .replace(HWID, "$1<hwid>")
    .replace(IPV6, (m) => (m === "::1" || m === "::" || (!m.includes("::") && m.split(":").length < 6) ? m : "<ip6>"))
    .replace(IPV4, (m, a, b, c, d) => {
      const o = [a, b, c, d].map(Number);
      if (o.some((n) => n > 255)) return m;
      return keepIpv4(o[0], o[1]) ? m : "<ip>";
    })
    .replace(SECRET, (m) => (/\d/.test(m) && /[A-Za-z]/.test(m) && !m.startsWith("/") ? "<secret>" : m))
    .replace(DOMAIN, (m) => (keepDomain(m) ? m : "<host>"));
}
