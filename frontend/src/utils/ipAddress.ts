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

/** The address bytes of an IPv4 or IPv6 literal, or `null` when it is not one. */
export function parseIpAddress(text: string): number[] | null {
  const trimmed = text.trim();
  if (trimmed === '') return null;
  return trimmed.includes(':') ? parseIpv6(trimmed) : parseIpv4(trimmed);
}

function hasHostBits(address: number[], prefix: number): boolean {
  for (let bit = prefix; bit < address.length * 8; bit++) {
    if (((address[Math.floor(bit / 8)] ?? 0) & (0x80 >>> bit % 8)) !== 0) return true;
  }
  return false;
}

/** An IP literal or a CIDR block, accepted by the network-zone settings (#1423). */
export function isAddressOrCidr(value: string): boolean {
  const trimmed = value.trim();
  const slash = trimmed.indexOf('/');
  const address = parseIpAddress(slash < 0 ? trimmed : trimmed.substring(0, slash));
  if (!address) return false;
  if (slash < 0) return true;
  const prefixText = trimmed.substring(slash + 1);
  if (prefixText.length === 0 || prefixText.length > 3 || !DIGITS.test(prefixText)) return false;
  const prefix = Number(prefixText);
  return prefix <= address.length * 8 && !hasHostBits(address, prefix);
}
