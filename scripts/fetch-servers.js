#!/usr/bin/env node
/**
 * NovaVPN — VPN Gate Server Fetcher ($0 Free Backend)
 *
 * Fetches the public VPN Gate CSV feed, decodes OpenVPN metadata,
 * applies optional pin/block rules from data/app_config.json,
 * ranks the best active servers (favoring UDP, speed, score, and low ping),
 * and saves the top 30 servers to data/servers.json.
 *
 * Zero external npm dependencies (uses built-in Node 20+ fetch/fs/path).
 * Note: VPN Gate OpenVPN servers use public credentials: username="vpn", password="vpn".
 */

'use strict';

const dgram = require('dgram');
const fs = require('fs');
const net = require('net');
const path = require('path');

const ROOT_DIR = path.resolve(__dirname, '..');
const DATA_DIR = path.join(ROOT_DIR, 'data');
const OUTPUT_FILE = path.join(DATA_DIR, 'servers.json');
const CONFIG_FILE = path.join(DATA_DIR, 'app_config.json');

const VPNGATE_URLS = [
  'https://www.vpngate.net/api/iphone/',
  'http://www.vpngate.net/api/iphone/'
];
const REQUEST_TIMEOUT_MS = 25000;
const DEFAULT_MAX_SERVERS = 30;
const LEGACY_CIPHERS = new Set(['AES-128-CBC', 'AES-256-CBC', 'BF-CBC', 'DES-CBC']);

function loadConfig() {
  const defaults = {
    pinnedIds: [],
    blockedIds: [],
    maxServers: DEFAULT_MAX_SERVERS,
    preferUdp: true
  };
  try {
    if (!fs.existsSync(CONFIG_FILE)) return defaults;
    const raw = JSON.parse(fs.readFileSync(CONFIG_FILE, 'utf8'));
    const sc = raw && raw.serverControl ? raw.serverControl : {};
    return {
      pinnedIds: Array.isArray(sc.pinnedIds) ? sc.pinnedIds.map(String) : [],
      blockedIds: Array.isArray(sc.blockedIds) ? sc.blockedIds.map(String) : [],
      maxServers: Number.isInteger(sc.maxServers) && sc.maxServers > 0 && sc.maxServers <= 100
        ? sc.maxServers
        : DEFAULT_MAX_SERVERS,
      preferUdp: typeof sc.preferUdp === 'boolean' ? sc.preferUdp : true
    };
  } catch (err) {
    console.warn(`[warn] Failed to read app_config.json, using defaults: ${err.message}`);
    return defaults;
  }
}

async function fetchCsvText() {
  let lastErr;
  for (const url of VPNGATE_URLS) {
    const controller = new AbortController();
    const timer = setTimeout(() => controller.abort(), REQUEST_TIMEOUT_MS);
    try {
      const res = await fetch(url, {
        signal: controller.signal,
        headers: { 'User-Agent': 'NovaVPN-ServerSync/1.0' }
      });
      if (!res.ok) throw new Error(`HTTP ${res.status} from ${url}`);
      const text = await res.text();
      if (text && text.includes('#HostName')) {
        return { text, sourceUrl: url };
      }
      throw new Error(`Unexpected CSV payload from ${url}`);
    } catch (err) {
      lastErr = err;
      console.warn(`[warn] Fetch failed for ${url}: ${err.message}`);
    } finally {
      clearTimeout(timer);
    }
  }
  throw lastErr || new Error('Unable to fetch VPN Gate CSV');
}

function splitCsvLine(line) {
  const cols = [];
  let current = '';
  let inQuotes = false;
  for (let i = 0; i < line.length; i++) {
    const ch = line[i];
    if (ch === '"') {
      if (inQuotes && line[i + 1] === '"') {
        current += '"';
        i++;
      } else {
        inQuotes = !inQuotes;
      }
    } else if (ch === ',' && !inQuotes) {
      cols.push(current);
      current = '';
    } else {
      current += ch;
    }
  }
  cols.push(current);
  return cols;
}

function parseOvpnMetadata(base64Config) {
  let ovpnText = '';
  try {
    ovpnText = Buffer.from(base64Config, 'base64').toString('utf8');
  } catch {
    return null;
  }
  if (!ovpnText.includes('remote ')) return null;

  const lines = ovpnText.split(/\r?\n/);
  let proto = 'udp';
  let remoteHost = '';
  let port = 0;
  let cipher = '';

  for (const rawLine of lines) {
    const line = rawLine.trim();
    if (!line || line.startsWith('#') || line.startsWith(';')) continue;

    if (/^proto\s+/i.test(line)) {
      const val = line.split(/\s+/)[1].toLowerCase();
      proto = val.startsWith('tcp') ? 'tcp' : 'udp';
    } else if (/^remote\s+/i.test(line) && !remoteHost) {
      const parts = line.split(/\s+/);
      if (parts.length >= 3) {
        remoteHost = parts[1];
        const parsedPort = parseInt(parts[2], 10);
        if (Number.isInteger(parsedPort) && parsedPort > 0 && parsedPort <= 65535) {
          port = parsedPort;
        }
      }
    } else if (/^cipher\s+/i.test(line) && !cipher) {
      cipher = line.split(/\s+/)[1].toUpperCase();
    }
  }

  if (!remoteHost || port === 0) return null;

  return {
    proto,
    remoteHost,
    port,
    cipher: cipher || 'AES-128-CBC',
    legacyCipher: LEGACY_CIPHERS.has((cipher || 'AES-128-CBC').toUpperCase())
  };
}

function sanitizeId(str) {
  return String(str).toLowerCase().replace(/[^a-z0-9._-]+/g, '-').replace(/^-+|-+$/g, '');
}

function isValidIpv4(ip) {
  const parts = String(ip).split('.');
  if (parts.length !== 4) return false;
  return parts.every((p) => /^\d{1,3}$/.test(p) && Number(p) >= 0 && Number(p) <= 255);
}

function parseServers(csvText, config) {
  const lines = csvText.split(/\r?\n/);
  let headers = null;
  const blocked = new Set(config.blockedIds.map((id) => id.toLowerCase()));
  const pinned = new Set(config.pinnedIds.map((id) => id.toLowerCase()));
  const seenKeys = new Set();
  const servers = [];

  for (const rawLine of lines) {
    const line = rawLine.trim();
    if (!line || line === '*vpn_servers' || line === '*') continue;

    if (line.startsWith('#HostName')) {
      headers = splitCsvLine(line.slice(1)).map((h) => h.trim());
      continue;
    }
    if (!headers || line.startsWith('#')) continue;

    const cols = splitCsvLine(line);
    if (cols.length < headers.length) continue;

    const row = {};
    for (let i = 0; i < headers.length; i++) {
      row[headers[i]] = (cols[i] || '').trim();
    }

    const ip = row.IP;
    const base64Config = row.OpenVPN_ConfigData_Base64;
    if (!isValidIpv4(ip) || !base64Config) continue;

    const meta = parseOvpnMetadata(base64Config);
    if (!meta) continue;

    const dedupKey = `${ip}:${meta.proto}:${meta.port}`;
    if (seenKeys.has(dedupKey)) continue;
    seenKeys.add(dedupKey);

    const countryShort = (row.CountryShort || 'XX').toUpperCase();
    const countryLong = row.CountryLong || 'Unknown';
    const id = sanitizeId(`${countryShort}-${ip}-${meta.proto}-${meta.port}`);
    if (blocked.has(id) || blocked.has(ip.toLowerCase())) continue;

    const score = parseInt(row.Score, 10) || 0;
    const pingRaw = parseInt(row.Ping, 10);
    const pingMs = Number.isFinite(pingRaw) && pingRaw > 0 ? pingRaw : null;
    const speedBps = parseInt(row.Speed, 10) || 0;
    const speedMbps = Math.round((speedBps / 1_000_000) * 100) / 100;
    const sessions = parseInt(row.NumVpnSessions, 10) || 0;
    const uptimeMs = parseInt(row.Uptime, 10) || 0;

    // Performance + reachability ranking score:
    // - Strong weight on speed and VPN Gate score
    // - Bonus for low ping, UDP, and firewall-friendly ports (443 / 995)
    // - Slight penalty for heavily loaded servers
    const speedBonus = Math.min(speedMbps, 500) * 2000;
    const pingBonus = pingMs !== null ? Math.max(0, 200 - pingMs) * 1500 : 0;
    const udpBonus = config.preferUdp && meta.proto === 'udp' ? 350000 : 0;
    const portBonus = meta.port === 443 ? 300000 : (meta.port === 995 ? 200000 : 0);
    const loadPenalty = Math.min(sessions, 200) * 500;
    const rankScore = score + speedBonus + pingBonus + udpBonus + portBonus - loadPenalty;

    servers.push({
      id,
      name: `${countryLong} (${meta.proto.toUpperCase()} ${meta.port})`,
      hostName: row.HostName || ip,
      ip,
      countryLong,
      countryShort,
      protocol: meta.proto,
      port: meta.port,
      cipher: meta.cipher,
      legacyCipher: meta.legacyCipher,
      score,
      pingMs,
      speedMbps,
      sessions,
      uptimeMinutes: Math.round(uptimeMs / 60000),
      operator: row.Operator || 'Community',
      pinned: pinned.has(id) || pinned.has(ip.toLowerCase()),
      rankScore,
      ovpnBase64: base64Config
    });
  }

  servers.sort((a, b) => {
    if (a.pinned !== b.pinned) return a.pinned ? -1 : 1;
    if (b.rankScore !== a.rankScore) return b.rankScore - a.rankScore;
    if (b.speedMbps !== a.speedMbps) return b.speedMbps - a.speedMbps;
    return (a.pingMs ?? 9999) - (b.pingMs ?? 9999);
  });

  // Diverse country selection (round-robin across countries so one country
  // like Japan doesn't crowd out Thailand, Hong Kong, Indonesia, Canada, etc.)
  const maxPerCountry = 6;
  const byCountry = new Map();
  const pinnedList = [];
  for (const s of servers) {
    if (s.pinned) {
      pinnedList.push(s);
      continue;
    }
    const key = s.countryShort || 'XX';
    if (!byCountry.has(key)) byCountry.set(key, []);
    byCountry.get(key).push(s);
  }

  const diverse = [...pinnedList];
  const countryQueues = Array.from(byCountry.values());
  let round = 0;
  while (diverse.length < config.maxServers && round < maxPerCountry) {
    let addedInRound = 0;
    for (const queue of countryQueues) {
      if (diverse.length >= config.maxServers) break;
      if (round < queue.length) {
        diverse.push(queue[round]);
        addedInRound++;
      }
    }
    if (addedInRound === 0) break;
    round++;
  }

  // If still below maxServers (e.g. few countries online), fill with best remaining
  if (diverse.length < config.maxServers) {
    const usedIds = new Set(diverse.map((s) => s.id));
    for (const s of servers) {
      if (diverse.length >= config.maxServers) break;
      if (!usedIds.has(s.id)) {
        diverse.push(s);
        usedIds.add(s.id);
      }
    }
  }

  // Drop internal rankScore field before saving
  const selected = diverse.slice(0, config.maxServers).map(({ rankScore, ...rest }) => rest);

  return {
    totalCandidates: servers.length,
    selected
  };
}

// Real OpenVPN handshake probe (both TCP and UDP):
// sends P_CONTROL_HARD_RESET_CLIENT_V2 and waits for P_CONTROL_HARD_RESET_SERVER_V2 (opcode 8).
function buildOpenVpnResetPayload() {
  const buf = Buffer.alloc(14);
  buf[0] = 0x38;            // opcode 7 (HARD_RESET_CLIENT_V2) << 3 | key_id 0
  for (let i = 1; i < 9; i++) buf[i] = Math.floor(Math.random() * 256); // 8-byte session id
  buf[9] = 0x00;            // ack count = 0
  buf.writeUInt32BE(0, 10); // packet id = 0
  return buf;
}

function buildOpenVpnTcpResetProbe() {
  const payload = buildOpenVpnResetPayload();
  const buf = Buffer.alloc(16);
  buf.writeUInt16BE(payload.length, 0);
  payload.copy(buf, 2);
  return buf;
}

async function probeOpenVpnUdp(host, port, timeoutMs = 2500) {
  return new Promise((resolve) => {
    const sock = dgram.createSocket('udp4');
    const start = Date.now();
    let settled = false;
    let timer;
    const finish = (latency) => {
      if (settled) return;
      settled = true;
      clearTimeout(timer);
      try { sock.close(); } catch {}
      resolve(latency);
    };
    timer = setTimeout(() => finish(null), timeoutMs);
    sock.once('message', (msg) => {
      if (msg && msg.length >= 1 && (msg[0] >> 3) === 8) {
        finish(Math.max(1, Date.now() - start));
      } else {
        finish(null);
      }
    });
    sock.once('error', () => finish(null));
    const probe = buildOpenVpnResetPayload();
    sock.send(probe, port, host, (err) => {
      if (err) finish(null);
    });
  });
}

async function probeOpenVpnTcp(host, port, timeoutMs = 3000) {
  return new Promise((resolve) => {
    const socket = new net.Socket();
    const start = Date.now();
    let settled = false;
    const finish = (latency) => {
      if (settled) return;
      settled = true;
      socket.destroy();
      resolve(latency);
    };
    socket.setTimeout(timeoutMs);
    socket.once('connect', () => {
      socket.write(buildOpenVpnTcpResetProbe());
    });
    socket.once('data', (chunk) => {
      if (chunk && chunk.length >= 3 && (chunk[2] >> 3) === 8) {
        finish(Math.max(1, Date.now() - start));
      } else {
        finish(null);
      }
    });
    socket.once('timeout', () => finish(null));
    socket.once('error', () => finish(null));
    socket.connect(port, host);
  });
}

async function filterHealthyServers(candidates, concurrency = 12) {
  const results = [];
  for (let i = 0; i < candidates.length; i += concurrency) {
    const batch = candidates.slice(i, i + concurrency);
    const probed = await Promise.all(
      batch.map(async (srv) => {
        const latency = srv.protocol === 'udp'
          ? await probeOpenVpnUdp(srv.ip, srv.port, 2500)
          : await probeOpenVpnTcp(srv.ip, srv.port, 3000);
        if (latency === null) return null;
        return { ...srv, pingMs: latency };
      })
    );
    for (const item of probed) {
      if (item) results.push(item);
    }
  }
  return results;
}

async function main() {
  const config = loadConfig();
  console.log(`[info] Fetching VPN Gate CSV (maxServers=${config.maxServers}, preferUdp=${config.preferUdp})...`);

  const { text, sourceUrl } = await fetchCsvText();
  const { totalCandidates, selected: rawSelected } = parseServers(text, config);

  console.log(`[info] Parsed ${totalCandidates} valid OpenVPN candidates, running real OpenVPN handshake check on ${rawSelected.length} picks...`);
  const healthy = await filterHealthyServers(rawSelected);
  const selected = healthy.length >= Math.min(5, rawSelected.length) ? healthy : rawSelected;
  console.log(`[info] OpenVPN handshake passed: ${healthy.length}/${rawSelected.length}. Keeping ${selected.length}.`);

  if (selected.length === 0) {
    console.warn('[warn] Zero servers parsed. Keeping existing data/servers.json untouched.');
    process.exit(0);
  }

  const udpCount = selected.filter((s) => s.protocol === 'udp').length;
  const tcpCount = selected.filter((s) => s.protocol === 'tcp').length;

  const payload = {
    schemaVersion: 1,
    updatedAt: new Date().toISOString(),
    source: sourceUrl,
    auth: {
      username: 'vpn',
      password: 'vpn',
      note: 'Public VPN Gate OpenVPN credentials'
    },
    totalCandidates,
    count: selected.length,
    summary: { udp: udpCount, tcp: tcpCount },
    servers: selected
  };

  fs.mkdirSync(DATA_DIR, { recursive: true });
  fs.writeFileSync(OUTPUT_FILE, JSON.stringify(payload, null, 2) + '\n', 'utf8');
  console.log(`[ok] Wrote ${OUTPUT_FILE} (${selected.length} servers: ${udpCount} UDP, ${tcpCount} TCP).`);
}

main().catch((err) => {
  console.error(`[error] ${err.message}`);
  if (fs.existsSync(OUTPUT_FILE)) {
    console.warn('[warn] Preserving existing data/servers.json due to fetch error.');
    process.exit(0);
  }
  process.exit(1);
});
