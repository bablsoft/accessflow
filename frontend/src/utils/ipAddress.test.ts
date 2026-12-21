import { describe, expect, it } from 'vitest';
import { coversEveryAddress, isAddressOrCidr, javaTrim, longestPrefixMatch, parseIpAddress } from './ipAddress';

describe('parseIpAddress', () => {
  it('reads dotted-quad IPv4 only', () => {
    expect(parseIpAddress('172.20.0.7')).toEqual([172, 20, 0, 7]);
    expect(parseIpAddress(' 10.0.0.5 ')).toEqual([10, 0, 0, 5]);
    expect(parseIpAddress('010.0.0.1')).toBeNull();
    expect(parseIpAddress('256.1.1.1')).toBeNull();
    expect(parseIpAddress('1.2.3')).toBeNull();
    expect(parseIpAddress('1.2.3.')).toBeNull();
    expect(parseIpAddress('1.2.3.1234')).toBeNull();
    expect(parseIpAddress('١.2.3.4')).toBeNull();
    expect(parseIpAddress('')).toBeNull();
    expect(parseIpAddress('host.example')).toBeNull();
  });

  it('reads RFC 4291 IPv6, with or without an IPv4 tail', () => {
    expect(parseIpAddress('fd00::1')).toHaveLength(16);
    expect(parseIpAddress('::')).toEqual(new Array(16).fill(0));
    expect(parseIpAddress('1:2:3:4:5:6:7:8')).toHaveLength(16);
    expect(parseIpAddress('64:ff9b::192.0.2.1')?.slice(12)).toEqual([192, 0, 2, 1]);
    expect(parseIpAddress('1::2::3')).toBeNull();
    expect(parseIpAddress('1:2:3:4:5:6:7:8:9')).toBeNull();
    expect(parseIpAddress('1:2:3:4:5:6:7::8')).toBeNull();
    expect(parseIpAddress('1:2:3:4:5:6:7')).toBeNull();
    expect(parseIpAddress('fd00::12345')).toBeNull();
    expect(parseIpAddress('fd00::g')).toBeNull();
    expect(parseIpAddress('::1.2.3')).toBeNull();
    expect(parseIpAddress('a::')).toHaveLength(16);
  });

  it('reads an IPv4-mapped address as IPv4', () => {
    expect(parseIpAddress('::ffff:10.0.0.1')).toEqual([10, 0, 0, 1]);
    expect(parseIpAddress('::ffff:a00:1')).toEqual([10, 0, 0, 1]);
  });
});

describe('isAddressOrCidr', () => {
  it('accepts addresses and blocks the server accepts', () => {
    expect(isAddressOrCidr('172.20.0.0/16')).toBe(true);
    expect(isAddressOrCidr(' 10.0.0.5 ')).toBe(true);
    expect(isAddressOrCidr('fd00::/8')).toBe(true);
    expect(isAddressOrCidr('fd00::1')).toBe(true);
    expect(isAddressOrCidr('::ffff:10.0.0.1')).toBe(true);
    expect(isAddressOrCidr('::ffff:10.0.0.0/24')).toBe(true);
    expect(isAddressOrCidr('0.0.0.0/0')).toBe(true);
  });

  it('rejects what the server rejects', () => {
    expect(isAddressOrCidr('172.20.0.1/33')).toBe(false);
    expect(isAddressOrCidr('172.20.0.1/16')).toBe(false);
    expect(isAddressOrCidr('256.1.1.1')).toBe(false);
    expect(isAddressOrCidr('fd00::/129')).toBe(false);
    expect(isAddressOrCidr('10.0.0.0/')).toBe(false);
    expect(isAddressOrCidr('10.0.0.0/0016')).toBe(false);
    expect(isAddressOrCidr('10.0.0.0/08')).toBe(false);
    expect(isAddressOrCidr('10.0.0.0/008')).toBe(false);
    expect(isAddressOrCidr('2001:db8::/032')).toBe(false);
    expect(isAddressOrCidr('0.0.0.0/0')).toBe(true);
    expect(isAddressOrCidr('10.0.0.0/x')).toBe(false);
    expect(isAddressOrCidr('host.example')).toBe(false);
    expect(isAddressOrCidr('host.example/8')).toBe(false);
    expect(isAddressOrCidr('1.2.3.4/8/8')).toBe(false);
    expect(isAddressOrCidr('')).toBe(false);
  });
});

describe('javaTrim', () => {
  it('strips only what Java String.trim strips', () => {
    expect(javaTrim('\t 10.0.0.0/8 \n')).toBe('10.0.0.0/8');
    expect(javaTrim('\u00a010.0.0.0/8')).toBe('\u00a010.0.0.0/8');
    expect(isAddressOrCidr('\u00a010.0.0.0/8')).toBe(false);
    expect(isAddressOrCidr(' 10.0.0.0/8 ')).toBe(true);
  });
});

describe('longestPrefixMatch', () => {
  const zones = [
    { name: 'wide', cidrs: ['172.20.0.0/16'] },
    { name: 'narrow', cidrs: ['not-a-block', '172.20.5.0/24'] },
    { name: 'v6', cidrs: ['2001:db8::/32'] },
  ];

  it('picks the zone with the longest matching prefix', () => {
    expect(longestPrefixMatch('172.20.5.9', zones)?.name).toBe('narrow');
    expect(longestPrefixMatch('172.20.6.9', zones)?.name).toBe('wide');
    expect(longestPrefixMatch('2001:db8::1', zones)?.name).toBe('v6');
    expect(longestPrefixMatch('::ffff:172.20.6.9', zones)?.name).toBe('wide');
  });

  it('matches nothing for an address outside every zone or not an address', () => {
    expect(longestPrefixMatch('198.51.100.7', zones)).toBeNull();
    expect(longestPrefixMatch('nope', zones)).toBeNull();
    expect(longestPrefixMatch('10.0.0.1', [{ cidrs: ['10.0.0.1'] }])).not.toBeNull();
  });
});

describe('coversEveryAddress', () => {
  it('flags a /0 and any split of one family that covers everything', () => {
    expect(coversEveryAddress(['0.0.0.0/0'])).toBe(true);
    expect(coversEveryAddress(['::/0'])).toBe(true);
    expect(coversEveryAddress(['0.0.0.0/1', '128.0.0.0/1'])).toBe(true);
    expect(coversEveryAddress(['::/1', '8000::/1'])).toBe(true);
    expect(coversEveryAddress(['0.0.0.0/1', '128.0.0.0/2', '192.0.0.0/2'])).toBe(true);
  });

  it('counts nested and repeated blocks once', () => {
    expect(coversEveryAddress(['10.0.0.0/8', '0.0.0.0/1', '128.0.0.0/1', '128.0.0.0/1'])).toBe(true);
    expect(coversEveryAddress(['0.0.0.0/1', '0.0.0.0/1', '10.0.0.0/8'])).toBe(false);
  });

  it('accepts sets that leave addresses uncovered, per family', () => {
    expect(coversEveryAddress([])).toBe(false);
    expect(coversEveryAddress(['0.0.0.0/1', '128.0.0.0/2', '192.0.0.0/3'])).toBe(false);
    expect(coversEveryAddress(['0.0.0.0/1', '8000::/1'])).toBe(false);
    expect(coversEveryAddress(['nope', '10.0.0.0/7'])).toBe(false);
  });
});
