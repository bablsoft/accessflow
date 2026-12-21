// Mirrors the server's network-zone parser (netzone CidrBlock, #1423) so the admin form rejects
// exactly what the server rejects: dotted-quad IPv4 without leading zeros, RFC 4291 IPv6 text with
// an optional IPv4 tail, IPv4-mapped IPv6 read as IPv4, and no host bits below a CIDR prefix.

const IPV4_BYTES = 4;
const IPV6_GROUPS = 8;
const DIGITS = /^[0-9]+$/;
const HEX = /^[0-9a-fA-F]+$/;

function parseIpv4(text: string): number[] | null {
  const parts = text.split('.');
  if (parts.length !== IPV4_BYTES) return null;
  const bytes: number[] = [];
  for (const part of parts) {
    if (part.length === 0 || part.length > 3 || !DIGITS.test(part)) return null;
    if (part.length > 1 && part.startsWith('0')) return null;
    const value = Number(part);
    if (value > 255) return null;
    bytes.push(value);
  }
  return bytes;
}

function fill(text: string, groups: number[], offset: number, expected: number): boolean {
  const parts = text.split(':');
  if (parts.length !== expected) return false;
  for (const [i, part] of parts.entries()) {
    if (part.length === 0 || part.length > 4 || !HEX.test(part)) return false;
    groups[offset + i] = parseInt(part, 16);
  }
  return true;
}

function parseIpv6(text: string): number[] | null {
  let ipv4Tail: number[] | null = null;
  let body = text;
  const lastColon = text.lastIndexOf(':');
  if (text.indexOf('.', lastColon) > lastColon) {
    ipv4Tail = parseIpv4(text.substring(lastColon + 1));
    if (!ipv4Tail) return null;
    body = `${text.substring(0, lastColon + 1)}0:0`;
  }
  const doubleColon = body.indexOf('::');
  if (doubleColon >= 0 && body.indexOf('::', doubleColon + 1) >= 0) return null;
  const groups: number[] = new Array<number>(IPV6_GROUPS).fill(0);
  if (doubleColon < 0) {
    if (!fill(body, groups, 0, IPV6_GROUPS)) return null;
  } else {
    const head = body.substring(0, doubleColon);
    const tail = body.substring(doubleColon + 2);
    const headCount = head === '' ? 0 : head.split(':').length;
    const tailCount = tail === '' ? 0 : tail.split(':').length;
    if (
      headCount + tailCount >= IPV6_GROUPS ||
      (head !== '' && !fill(head, groups, 0, headCount)) ||
      (tail !== '' && !fill(tail, groups, IPV6_GROUPS - tailCount, tailCount))
    ) {
      return null;
    }
  }
  const bytes = groups.flatMap((g) => [g >>> 8, g & 0xff]);
  if (ipv4Tail) bytes.splice(12, IPV4_BYTES, ...ipv4Tail);
  const mapped = bytes.slice(0, 10).every((b) => b === 0) && bytes[10] === 0xff && bytes[11] === 0xff;
  return mapped ? bytes.slice(12) : bytes;
}

/**
 * Java's `String.trim()`: strips code points up to U+0020 only, unlike `String.prototype.trim()`,
 * which also strips Unicode spaces the server would keep and refuse (a pasted no-break space).
 */
export function javaTrim(text: string): string {
  let start = 0;
  let end = text.length;
  while (start < end && text.charCodeAt(start) <= 0x20) start++;
  while (end > start && text.charCodeAt(end - 1) <= 0x20) end--;
  return text.substring(start, end);
}

/** The address bytes of an IPv4 or IPv6 literal, or `null` when it is not one. */
export function parseIpAddress(text: string): number[] | null {
  const trimmed = javaTrim(text);
  if (trimmed === '') return null;
  return trimmed.includes(':') ? parseIpv6(trimmed) : parseIpv4(trimmed);
}

function hasHostBits(address: number[], prefix: number): boolean {
  for (let bit = prefix; bit < address.length * 8; bit++) {
    if (((address[Math.floor(bit / 8)] ?? 0) & (0x80 >>> bit % 8)) !== 0) return true;
  }
  return false;
}

interface Cidr {
  address: number[];
  prefix: number;
}

function parseCidr(value: string): Cidr | null {
  const trimmed = javaTrim(value);
  const slash = trimmed.indexOf('/');
  const address = parseIpAddress(slash < 0 ? trimmed : trimmed.substring(0, slash));
  if (!address) return null;
  if (slash < 0) return { address, prefix: address.length * 8 };
  const prefixText = trimmed.substring(slash + 1);
  if (prefixText.length === 0 || prefixText.length > 3 || !DIGITS.test(prefixText)) return null;
  // No zero padding, as on the server: "/08" is not a prefix length.
  if (prefixText.length > 1 && prefixText.startsWith('0')) return null;
  const prefix = Number(prefixText);
  return prefix <= address.length * 8 && !hasHostBits(address, prefix) ? { address, prefix } : null;
}

/** An IP literal or a CIDR block, accepted by the network-zone settings (#1423). */
export function isAddressOrCidr(value: string): boolean {
  return parseCidr(value) !== null;
}

function contains(cidr: Cidr, address: number[]): boolean {
  if (cidr.address.length !== address.length) return false;
  for (let bit = 0; bit < cidr.prefix; bit++) {
    const mask = 0x80 >>> bit % 8;
    const byte = Math.floor(bit / 8);
    if (((cidr.address[byte] ?? 0) & mask) !== ((address[byte] ?? 0) & mask)) return false;
  }
  return true;
}

/**
 * The entry whose CIDR blocks hold `ip` with the longest prefix, as the server picks a zone; `null`
 * when none does or `ip` is not an address. Invalid blocks are skipped.
 */
export function longestPrefixMatch<T extends { cidrs: string[] }>(ip: string, entries: readonly T[]): T | null {
  const address = parseIpAddress(ip);
  if (!address) return null;
  let best: T | null = null;
  let bestPrefix = -1;
  for (const entry of entries) {
    for (const text of entry.cidrs) {
      const cidr = parseCidr(text);
      if (cidr && cidr.prefix > bestPrefix && contains(cidr, address)) {
        best = entry;
        bestPrefix = cidr.prefix;
      }
    }
  }
  return best;
}

/**
 * Whether the entries of one family together cover every IPv4 or every IPv6 address, the server's
 * `TRUSTED_PROXY_TOO_BROAD` rule (netzone CompiledNetworkZones, #1539). Two CIDR blocks either nest
 * or are disjoint, so after dropping every block another one contains, the rest add up exactly.
 * Invalid entries are skipped (the CIDR rule reports them).
 */
export function coversEveryAddress(values: readonly string[]): boolean {
  const blocks = values.map(parseCidr).filter((cidr): cidr is Cidr => cidr !== null);
  return [IPV4_BYTES, IPV6_GROUPS * 2].some((family) => {
    let covered = 0n;
    blocks.forEach((block, i) => {
      if (block.address.length !== family) return;
      const nested = blocks.some(
        (other, j) =>
          j !== i &&
          other.address.length === family &&
          contains(other, block.address) &&
          (other.prefix < block.prefix || (other.prefix === block.prefix && j < i)),
      );
      if (!nested) covered += 1n << BigInt(family * 8 - block.prefix);
    });
    return covered === 1n << BigInt(family * 8);
  });
}
